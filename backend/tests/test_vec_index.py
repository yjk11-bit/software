"""P03 常驻向量索引 + math.sumprod 精确打分 单元测试（零第三方依赖）。

覆盖：array 解码与旧实现一致、sumprod 余弦精度、search 与暴力参考完全一致（100% 召回）、
缓存按库签名失效、corpus 退化标记、阈值语义、混合维度守卫、空 query 浏览。
"""
from __future__ import annotations

import json
import os
import sys
import tempfile
import unittest
from array import array
from unittest import mock

HERE = os.path.dirname(os.path.abspath(__file__))
BACKEND = os.path.dirname(HERE)
sys.path.insert(0, BACKEND)

import rag  # noqa: E402
import store  # noqa: E402


class VecIndexTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.db = os.path.join(self.tmp.name, "t.sqlite3")
        self._old_db = os.environ.get("STUDYFLOW_DB")
        os.environ["STUDYFLOW_DB"] = self.db
        store.invalidate_vec_cache()
        store.init_db()
        self.emb = rag.HashingEmbedder()
        # 强制 256 维哈希嵌入，不受外部百炼 Key 影响（确定性）
        self._patch = mock.patch("rag.get_embedder", return_value=self.emb)
        self._patch.start()

    def tearDown(self):
        self._patch.stop()
        store.invalidate_vec_cache()
        if self._old_db is None:
            os.environ.pop("STUDYFLOW_DB", None)
        else:
            os.environ["STUDYFLOW_DB"] = self._old_db
        self.tmp.cleanup()

    def test_decode_fast_matches_legacy(self):
        v = self.emb.embed("红黑树旋转")
        blob = store.encode_vec(v)
        fast = store.decode_vec_fast(blob)
        self.assertIsInstance(fast, array)
        self.assertEqual(len(fast), len(v))
        for a, b in zip(fast, v):
            self.assertAlmostEqual(a, b, places=6)
        # JSON 兼容路径：array('f') 为 float32，与旧 float64 列表在 float32 精度内一致
        fast_json = store.decode_vec_fast(json.dumps(v))
        legacy_json = store.decode_vec(json.dumps(v))
        self.assertEqual(len(fast_json), len(legacy_json))
        for a, b in zip(fast_json, legacy_json):
            self.assertAlmostEqual(a, b, places=6)

    def test_cosine_sumprod_matches_reference(self):
        a = self.emb.embed("虚静 神思")
        b = self.emb.embed("陶钧文思 贵在虚静")
        ref = sum(x * y for x, y in zip(a, b))
        self.assertAlmostEqual(rag.cosine(a, b), ref, places=9)
        # 不等长保留旧 zip 截断行为（不抛异常）
        self.assertAlmostEqual(rag.cosine([1.0, 2.0], [1.0]), 1.0, places=9)

    def test_search_matches_bruteforce(self):
        docs = {
            "d1": "红黑树插入后旋转修复平衡。左旋右旋指针改接。",
            "d2": "文心雕龙神思篇陶钧文思贵在虚静疏瀹五藏。",
            "d3": "学习任务状态接续与跨设备流转。",
        }
        for did, txt in docs.items():
            store.ingest_document(did, txt, kp_name=did)
        q = "红黑树的旋转"
        got = store.search(q, None, 5, min_score=0.0)
        conn = store._connect()
        rows = conn.execute(
            "SELECT c.id, v.vec FROM chunk c JOIN chunk_vec v ON v.chunk_id=c.id"
        ).fetchall()
        conn.close()
        qv = self.emb.embed(q)
        ref = sorted(
            ((sum(x * y for x, y in zip(qv, store.decode_vec(r[1]))), r[0]) for r in rows),
            reverse=True,
        )[:5]
        self.assertEqual([round(it["score"], 4) for it in got], [round(s, 4) for s, _ in ref])
        self.assertEqual(len(got), len(ref))

    def test_cache_invalidation_on_ingest(self):
        store.ingest_document("d1", "红黑树旋转修复。")
        store.search("红黑树", None, 5, min_score=0.0)  # 建缓存
        store.ingest_document("d2", "文心雕龙虚静神思。")  # 签名变 → 重建
        got = store.search("文心雕龙", None, 5, min_score=0.0)
        self.assertTrue(any(it["_doc_id"] == "d2" for it in got))

    def test_corpus_fallback_marked(self):
        store.ingest_document("d1", "红黑树旋转修复。")
        got = store.search("红黑树", corpus="nonexistent", k=5, min_score=0.0)
        self.assertTrue(got)
        self.assertTrue(all(it.get("_corpus_fallback") for it in got))

    def test_corpus_filter_respected(self):
        store.ingest_document("d1", "红黑树旋转修复。")
        store.ingest_document("d2", "红黑树旋转修复。")
        got = store.search("红黑树", corpus="d1", k=5, min_score=0.0)
        self.assertTrue(got)
        self.assertTrue(all(it["_doc_id"] == "d1" for it in got))
        self.assertFalse(any(it.get("_corpus_fallback") for it in got))

    def test_threshold_semantics(self):
        store.ingest_document("d1", "红黑树旋转。")
        hi = store.search("红黑树旋转", None, 5, min_score=0.99)
        lo = store.search("红黑树旋转", None, 5, min_score=0.0)
        self.assertLessEqual(len(hi), len(lo))
        self.assertTrue(all(it["score"] >= 0.99 for it in hi))

    def test_mixed_dim_guard(self):
        store.ingest_document("d1", "红黑树旋转。")  # 256 维
        conn = store._connect()
        cur = conn.execute(
            "INSERT INTO chunk (doc_id,course,chapter,kp_name,page,ord,text) VALUES ('d2','','','混维',0,0,'高维块')"
        )
        big = [0.0] * 1536
        big[0] = 1.0
        conn.execute(
            "INSERT INTO chunk_vec (chunk_id,dim,vec) VALUES (?,?,?)",
            (cur.lastrowid, 1536, store.encode_vec(big)),
        )
        conn.commit()
        conn.close()
        store.invalidate_vec_cache()
        got = store.search("红黑树", None, 5, min_score=0.0)  # 256 维查询
        self.assertTrue(got)
        self.assertTrue(all(it["_doc_id"] != "d2" for it in got))  # 1536 维块被守卫排除

    def test_empty_query_browse(self):
        store.ingest_document("d1", "# 甲\n红黑树旋转。\n# 乙\n文心雕龙虚静。")
        got = store.search("", None, 2)
        self.assertEqual(len(got), 2)
        self.assertIsNone(got[0]["score"])


if __name__ == "__main__":
    unittest.main()