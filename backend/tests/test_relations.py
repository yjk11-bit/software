"""R1 知识点关联关系表自测（标准库 unittest，零依赖）。

跑法：  python backend/tests/test_relations.py
    或 python -m unittest discover -s backend/tests

测什么（S5 决议 3 / ADR-001：轻量关系表为事实源、图谱为视图）：
1. knowledge_point_relation 表 + 两索引随 init_db 建立
2. add_relation 幂等（UNIQUE(src,dst,edge_type)）、非法 edge_type/自环/空 id 拒绝
3. CHECK 约束只允许 prerequisite/related/shared
4. 旧 prereq 字段回填为 prerequisite 边（src=前置, dst=当前），仅单课内、幂等
5. 跨课程/不存在的前置不回填（shared 仅预留契约）
6. list_relations 单课过滤（src 属于该课程）
7. 单课种子图（数据结构 prerequisite/related）
8. HTTP：GET/POST /knowledge_point_relations、GET /knowledge_points?course= 加性过滤
"""

from __future__ import annotations

import http.client
import json
import os
import sqlite3
import sys
import threading
import unittest
import uuid
from http.server import ThreadingHTTPServer

HERE = os.path.dirname(os.path.abspath(__file__))
BACKEND = os.path.dirname(HERE)
sys.path.insert(0, BACKEND)

_DATA_DIR = os.path.join(BACKEND, "data")
os.makedirs(_DATA_DIR, exist_ok=True)

import server  # noqa: E402
import store  # noqa: E402


class _IsolatedDB(unittest.TestCase):
    """每个用例独立库，避免污染其它测试的 seed 库。"""

    def setUp(self):
        self._old_db = os.environ.get("STUDYFLOW_DB")
        self.db = os.path.join(_DATA_DIR, f"rel-{os.getpid()}-{uuid.uuid4().hex[:10]}.sqlite3")
        os.environ["STUDYFLOW_DB"] = self.db

    def tearDown(self):
        if self._old_db is None:
            os.environ.pop("STUDYFLOW_DB", None)
        else:
            os.environ["STUDYFLOW_DB"] = self._old_db
        for suffix in ("", "-wal", "-shm"):
            try:
                os.remove(self.db + suffix)
            except OSError:
                pass

    def init(self):
        return store.init_db()

    def _sql(self, sql, args=()):
        conn = store._connect()
        try:
            return conn.execute(sql, args).fetchall()
        finally:
            conn.close()


class TestRelationSchema(_IsolatedDB):
    def test_table_and_indexes_created(self):
        self.init()
        t = self._sql("SELECT name FROM sqlite_master WHERE type='table' AND name='knowledge_point_relation'")
        self.assertTrue(t, "knowledge_point_relation 表未建立")
        idx = {r[0] for r in self._sql("SELECT name FROM sqlite_master WHERE type='index'")}
        self.assertIn("idx_kpr_src", idx)
        self.assertIn("idx_kpr_dst", idx)

    def test_check_constraint_rejects_bad_edge(self):
        self.init()
        store.add_knowledge_point("kp_a", "数据结构", "树", "A")
        store.add_knowledge_point("kp_b", "数据结构", "树", "B")
        conn = store._connect()
        with self.assertRaises(sqlite3.IntegrityError):
            conn.execute(
                "INSERT INTO knowledge_point_relation (src_kp_id,dst_kp_id,edge_type) VALUES ('kp_a','kp_b','bogus')"
            )
        conn.close()


class TestAddRelation(_IsolatedDB):
    def setUp(self):
        super().setUp()
        self.init()
        store.add_knowledge_point("kp_a", "数据结构", "树", "A")
        store.add_knowledge_point("kp_b", "数据结构", "树", "B")

    def test_add_and_idempotent(self):
        self.assertTrue(store.add_relation("kp_a", "kp_b", "prerequisite"))
        self.assertFalse(store.add_relation("kp_a", "kp_b", "prerequisite"), "重复边应被 UNIQUE 忽略")
        rows = self._sql("SELECT * FROM knowledge_point_relation WHERE src_kp_id='kp_a' AND dst_kp_id='kp_b'")
        self.assertEqual(len(rows), 1)

    def test_different_edge_type_same_pair_allowed(self):
        self.assertTrue(store.add_relation("kp_a", "kp_b", "prerequisite"))
        self.assertTrue(store.add_relation("kp_a", "kp_b", "related"))
        self.assertEqual(len(self._sql("SELECT * FROM knowledge_point_relation")), 2)

    def test_invalid_inputs_rejected(self):
        self.assertFalse(store.add_relation("kp_a", "kp_b", "bogus"))
        self.assertFalse(store.add_relation("kp_a", "kp_a", "related"), "自环应拒绝")
        self.assertFalse(store.add_relation("", "kp_b", "related"))
        self.assertFalse(store.add_relation("kp_a", "", "related"))
        self.assertEqual(len(self._sql("SELECT * FROM knowledge_point_relation")), 0)

    def test_weight_and_source_persisted(self):
        store.add_relation("kp_a", "kp_b", "related", weight=0.6, source="seed")
        r = self._sql("SELECT weight, source FROM knowledge_point_relation")[0]
        self.assertAlmostEqual(r[0], 0.6, places=6)
        self.assertEqual(r[1], "seed")


class TestBackfill(_IsolatedDB):
    def test_prereq_backfilled_as_prerequisite_edge(self):
        self.init()
        store.add_knowledge_point("kp_pre", "数据结构", "线性结构", "线性表")
        store.add_knowledge_point("kp_cur", "数据结构", "树形结构", "树", prereq="kp_pre")
        applied = store.init_db()          # 再跑一次触发回填
        self.assertTrue(any("backfill" in a for a in applied), f"未回填: {applied}")
        rows = self._sql("SELECT src_kp_id,dst_kp_id,edge_type,source FROM knowledge_point_relation")
        self.assertEqual(len(rows), 1)
        self.assertEqual((rows[0][0], rows[0][1], rows[0][2]), ("kp_pre", "kp_cur", "prerequisite"))
        self.assertEqual(rows[0][3], "backfill")

    def test_backfill_idempotent(self):
        self.init()
        store.add_knowledge_point("kp_pre", "数据结构", "线性结构", "线性表")
        store.add_knowledge_point("kp_cur", "数据结构", "树形结构", "树", prereq="kp_pre")
        store.init_db()
        store.init_db()
        self.assertEqual(len(self._sql("SELECT * FROM knowledge_point_relation")), 1)

    def test_cross_course_and_missing_prereq_skipped(self):
        self.init()
        store.add_knowledge_point("kp_other", "中国古代文学", "文心雕龙", "神思")
        store.add_knowledge_point("kp_cur", "数据结构", "树", "树", prereq="kp_other,kp_ghost")
        store.init_db()
        # kp_other 跨课程、kp_ghost 不存在 → 都不回填
        self.assertEqual(len(self._sql("SELECT * FROM knowledge_point_relation")), 0)

    def test_multi_prereq_comma_split(self):
        self.init()
        store.add_knowledge_point("kp_p1", "数据结构", "线性结构", "P1")
        store.add_knowledge_point("kp_p2", "数据结构", "线性结构", "P2")
        store.add_knowledge_point("kp_cur", "数据结构", "树", "树", prereq="kp_p1, kp_p2")
        store.init_db()
        self.assertEqual(len(self._sql("SELECT * FROM knowledge_point_relation")), 2)


class TestListRelations(_IsolatedDB):
    def test_course_filter_only_src_in_course(self):
        self.init()
        store.add_knowledge_point("kp_ds", "数据结构", "树", "DS")
        store.add_knowledge_point("kp_ds2", "数据结构", "树", "DS2")
        store.add_knowledge_point("kp_zh", "中国古代文学", "文心雕龙", "ZH")
        store.add_relation("kp_ds", "kp_ds2", "related")
        store.add_relation("kp_zh", "kp_ds", "shared", course_id="数据结构")
        ds = store.list_relations("数据结构")
        self.assertEqual(len(ds), 1, "单课视图只含 src 属于该课程的边")
        self.assertEqual(ds[0]["src_kp_id"], "kp_ds")
        self.assertEqual(len(store.list_relations()), 2)
        self.assertEqual(len(store.relations_for_course("中国古代文学")), 1)


class TestSingleCourseSeed(_IsolatedDB):
    def test_seed_graph_edges(self):
        self.init()
        store.add_knowledge_point("kp_rbt_rotate", "数据结构", "平衡树", "红黑树旋转")
        n = server._seed_single_course_graph()
        self.assertGreater(n, 0)
        rels = store.list_relations("数据结构")
        edges = {(r["src_kp_id"], r["dst_kp_id"], r["edge_type"]) for r in rels}
        self.assertIn(("kp_ds_linear", "kp_ds_tree", "prerequisite"), edges)
        self.assertIn(("kp_ds_tree", "kp_rbt_rotate", "prerequisite"), edges)
        self.assertIn(("kp_ds_avl", "kp_rbt_rotate", "related"), edges)
        # 跨课程 shared 边不在单课种子（决议 5：第二步仅预留）
        self.assertFalse(any(r["edge_type"] == "shared" for r in rels))
        # 幂等：再种一次不新增
        n2 = server._seed_single_course_graph()
        self.assertEqual(n2, 0)


class _QuietHandler(server.Handler):
    def log_message(self, fmt, *args):
        pass


class _HTTPCase(_IsolatedDB):
    def setUp(self):
        super().setUp()
        self.init()
        store.add_knowledge_point("kp_a", "数据结构", "树", "A")
        store.add_knowledge_point("kp_b", "数据结构", "树", "B")
        store.add_knowledge_point("kp_zh", "中国古代文学", "文心雕龙", "ZH")
        self.httpd = ThreadingHTTPServer(("127.0.0.1", 0), _QuietHandler)
        self.port = self.httpd.server_address[1]
        self.thread = threading.Thread(target=self.httpd.serve_forever, daemon=True)
        self.thread.start()

    def tearDown(self):
        self.httpd.shutdown()
        self.httpd.server_close()
        self.thread.join(timeout=3)
        super().tearDown()

    def req(self, method, path, body=None):
        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=6)
        headers = {"Content-Type": "application/json"} if body is not None else {}
        payload = json.dumps(body).encode("utf-8") if body is not None else None
        conn.request(method, path, body=payload, headers=headers)
        resp = conn.getresponse()
        raw = resp.read()
        status = resp.status
        conn.close()
        data = json.loads(raw.decode("utf-8")) if raw else None
        return status, data


class TestHTTPRelations(_HTTPCase):
    def test_post_then_get(self):
        status, body = self.req("POST", "/knowledge_point_relations",
                                {"src_kp_id": "kp_a", "dst_kp_id": "kp_b", "edge_type": "prerequisite"})
        self.assertEqual(status, 201)
        self.assertTrue(body["created"])
        status, body = self.req("GET", "/knowledge_point_relations")
        self.assertEqual(status, 200)
        self.assertEqual(body["count"], 1)
        self.assertEqual(body["relations"][0]["edge_type"], "prerequisite")

    def test_post_duplicate_returns_200_not_created(self):
        self.req("POST", "/knowledge_point_relations",
                 {"src_kp_id": "kp_a", "dst_kp_id": "kp_b", "edge_type": "related"})
        status, body = self.req("POST", "/knowledge_point_relations",
                                {"src_kp_id": "kp_a", "dst_kp_id": "kp_b", "edge_type": "related"})
        self.assertEqual(status, 200)
        self.assertFalse(body["created"])

    def test_post_bad_request(self):
        status, _ = self.req("POST", "/knowledge_point_relations",
                             {"src_kp_id": "kp_a", "dst_kp_id": "kp_b", "edge_type": "bogus"})
        self.assertEqual(status, 400)
        status, _ = self.req("POST", "/knowledge_point_relations", {"src_kp_id": "kp_a"})
        self.assertEqual(status, 400)

    def test_get_relations_course_filter(self):
        self.req("POST", "/knowledge_point_relations",
                 {"src_kp_id": "kp_a", "dst_kp_id": "kp_b", "edge_type": "related"})
        self.req("POST", "/knowledge_point_relations",
                 {"src_kp_id": "kp_zh", "dst_kp_id": "kp_a", "edge_type": "shared", "course_id": "数据结构"})
        status, body = self.req("GET", "/knowledge_point_relations?course=%E6%95%B0%E6%8D%AE%E7%BB%93%E6%9E%84")
        self.assertEqual(status, 200)
        self.assertEqual(body["count"], 1)
        self.assertEqual(body["relations"][0]["src_kp_id"], "kp_a")

    def test_get_knowledge_points_course_filter_additive(self):
        status, items = self.req("GET", "/knowledge_points")
        self.assertEqual(status, 200)
        self.assertEqual(len(items), 3)
        status, items = self.req("GET", "/knowledge_points?course=%E6%95%B0%E6%8D%AE%E7%BB%93%E6%9E%84")
        self.assertEqual(status, 200)
        self.assertEqual(len(items), 2)
        self.assertTrue(all(it["course"] == "数据结构" for it in items))


if __name__ == "__main__":
    unittest.main(verbosity=2)
