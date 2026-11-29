"""S4–S5 后端回归 + HTTP 层契约测试（标准库 unittest，零第三方依赖）。

跑法： python -m unittest discover -s backend/tests

覆盖断点清单：
- B02 add_knowledge_point UPSERT 不删行 → chunk.kp_id 关联保留
- B03 _parse_min_score 非法→0.15、夹 [0,1]，HTTP 200 不 500
- B04 schema FK ON DELETE SET NULL + 旧库补列迁移
- B07 search 返回 confidence；P02 二进制向量兼容读
- E01–E05 http.client 打临时端口：kp_id 回 ingest 保留、min_score、HOST 绑定、
  /health、/structure 降级、三对象 CRUD 与 auto_capture 可撤销
"""
from __future__ import annotations

import contextlib
import http.client
import io
import json
import os
import sqlite3
import sys
import threading
import unittest
import uuid
from http.server import ThreadingHTTPServer
from unittest import mock

HERE = os.path.dirname(os.path.abspath(__file__))
BACKEND = os.path.dirname(HERE)
sys.path.insert(0, BACKEND)

_DATA_DIR = os.path.join(BACKEND, "data")
os.makedirs(_DATA_DIR, exist_ok=True)

import server  # noqa: E402
import store  # noqa: E402


class _IsolatedDB(unittest.TestCase):
    """每个用例独立库，避免污染 test_contract 的 seed 库。"""

    def setUp(self):
        self._old_db = os.environ.get("STUDYFLOW_DB")
        self.db = os.path.join(_DATA_DIR, f"s4s5-{os.getpid()}-{uuid.uuid4().hex[:10]}.sqlite3")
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


# ---- B02 / B03 / B04 / B07 / P02 ------------------------------------------

class TestStoreRegression(_IsolatedDB):
    def test_b02_upsert_preserves_chunk_kp_link(self):
        """INSERT OR REPLACE 会因外键 ON DELETE SET NULL 清空 chunk.kp_id；UPSERT 不会。"""
        self.init()
        kp = "kp_upsert"
        store.add_knowledge_point(kp, "数据结构", "平衡树", "原名")
        store.ingest_document("doc-upsert", "红黑树旋转 左旋右旋", kp_id=kp, kp_name="原名")
        before = self._sql("SELECT kp_id FROM chunk WHERE doc_id=?", ("doc-upsert",))
        self.assertTrue(before)
        self.assertTrue(all(r[0] == kp for r in before))

        store.add_knowledge_point(kp, "数据结构", "平衡树", "新名")
        after = self._sql("SELECT kp_id FROM chunk WHERE doc_id=?", ("doc-upsert",))
        self.assertTrue(after)
        self.assertTrue(all(r[0] == kp for r in after), "UPSERT 后 chunk.kp_id 被清空")
        self.assertEqual(store.get_knowledge_point(kp)["name"], "新名")

    def test_b03_parse_min_score(self):
        self.assertEqual(server._parse_min_score("abc"), 0.15)
        self.assertEqual(server._parse_min_score(None), 0.15)
        self.assertEqual(server._parse_min_score(""), 0.15)
        self.assertEqual(server._parse_min_score("nan"), 0.15)
        self.assertEqual(server._parse_min_score("inf"), 0.15)
        self.assertEqual(server._parse_min_score("-1"), 0.0)
        self.assertEqual(server._parse_min_score("2"), 1.0)
        self.assertEqual(server._parse_min_score("0.4"), 0.4)

    def test_b04_new_schema_has_on_delete_set_null(self):
        self.init()
        for table, ref in (("question", "knowledge_point"), ("mastery_record", "knowledge_point"),
                           ("mastery_record", "question")):
            fks = self._sql(f"PRAGMA foreign_key_list({table})")
            self.assertTrue(
                any(r[2] == ref and r[6] == "SET NULL" for r in fks),
                f"{table} → {ref} 缺少 ON DELETE SET NULL",
            )

    def test_b04_delete_kp_sets_null(self):
        self.init()
        store.add_knowledge_point("kp_del", "数据结构", "树", "待删")
        store.add_question("q_del", "kp_del", "题面")
        store.add_mastery("kp_del", False, qid="q_del", reason="测试")
        self.assertEqual(self._sql("SELECT kp_id FROM question WHERE id='q_del'")[0][0], "kp_del")
        store.delete_knowledge_point("kp_del")
        self.assertIsNone(self._sql("SELECT kp_id FROM question WHERE id='q_del'")[0][0])
        self.assertIsNone(self._sql("SELECT kp_id FROM mastery_record WHERE id IN "
                                    "(SELECT id FROM mastery_record WHERE qid='q_del')")[0][0])
        # 删除 question 后 mastery_record.qid 也应 SET NULL
        store.delete_question("q_del")
        rows = self._sql("SELECT kp_id, qid FROM mastery_record WHERE reason='测试'")
        self.assertTrue(rows)
        self.assertIsNone(rows[0][0])
        self.assertIsNone(rows[0][1])

    def test_b04_legacy_db_migration_adds_columns(self):
        conn = sqlite3.connect(self.db)
        conn.executescript(
            """
            CREATE TABLE knowledge_point (id TEXT PRIMARY KEY, course TEXT, chapter TEXT, name TEXT);
            CREATE TABLE question (id TEXT PRIMARY KEY, stem TEXT);
            CREATE TABLE mastery_record (id TEXT PRIMARY KEY, correct INTEGER);
            CREATE TABLE chunk (id INTEGER PRIMARY KEY AUTOINCREMENT, doc_id TEXT, text TEXT);
            CREATE TABLE chunk_vec (chunk_id INTEGER PRIMARY KEY, dim INTEGER, vec TEXT);
            """
        )
        conn.commit()
        conn.close()
        applied = self.init()
        for col in ("question.kp_id", "mastery_record.kp_id", "mastery_record.qid",
                    "mastery_record.reason", "mastery_record.revoked", "chunk.confidence"):
            self.assertIn(col, applied, f"旧库迁移未补列 {col}")
        cols = {r[1] for r in self._sql("PRAGMA table_info(mastery_record)")}
        self.assertTrue({"reason", "revoked", "kp_id", "qid"}.issubset(cols))

    def test_b07_search_returns_confidence(self):
        self.init()
        store.ingest_document("doc-conf", "虚静与神思", confidence=0.42)
        items = store.search("虚静", None, 3, min_score=0.0)
        self.assertTrue(items)
        self.assertAlmostEqual(items[0]["confidence"], 0.42, places=5)
        self.assertIn("score", items[0])
        self.assertIn("match", items[0])

    def test_p02_vec_binary_roundtrip_and_legacy_json(self):
        vec = [0.1, 0.25, -0.5, 1.0]
        raw = store.encode_vec(vec)
        self.assertIsInstance(raw, bytes)
        self.assertEqual(len(raw), 4 * len(vec))
        got = store.decode_vec(raw)
        self.assertEqual(len(got), len(vec))
        for a, b in zip(got, vec):
            self.assertAlmostEqual(a, b, places=6)
        self.assertEqual(store.decode_vec(json.dumps(vec)), vec)


# ---- E01–E05 HTTP 层 -----------------------------------------------------

class _QuietHandler(server.Handler):
    def log_message(self, fmt, *args):
        pass


class _HTTPCase(_IsolatedDB):
    def setUp(self):
        super().setUp()
        self.init()
        store.add_knowledge_point("kp_http", "数据结构", "平衡树", "红黑树旋转")
        store.ingest_document(
            "http-doc", "红黑树旋转 左旋右旋 虚静 神思",
            course="数据结构", chapter="平衡树", kp_name="红黑树旋转",
            kp_id="kp_http", confidence=0.77,
        )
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
        return status, data, raw


class TestHTTPContract(_HTTPCase):
    def test_e01_ingest_kp_id_survives_reingest(self):
        status, items, _ = self.req("GET", "/search?q=%E7%BA%A2%E9%BB%91%E6%A0%91&k=5")
        self.assertEqual(status, 200)
        self.assertTrue(items)
        self.assertTrue(any(it["tag"] == "红黑树旋转" for it in items))
        self.assertTrue(any(abs(it["confidence"] - 0.77) < 1e-6 for it in items))

        rows = self._sql("SELECT kp_id FROM chunk WHERE doc_id='http-doc'")
        self.assertTrue(rows)
        self.assertTrue(all(r[0] == "kp_http" for r in rows))

        body = {"doc_id": "http-doc", "text": "红黑树旋转 左旋右旋 虚静 神思",
                "course": "数据结构", "chapter": "平衡树", "kp_name": "红黑树旋转", "kp_id": "kp_http"}
        self.assertEqual(self.req("POST", "/ingest", body)[0], 200)
        rows = self._sql("SELECT kp_id FROM chunk WHERE doc_id='http-doc'")
        self.assertTrue(rows)
        self.assertTrue(all(r[0] == "kp_http" for r in rows), "重复 ingest 后 kp_id 丢失")

        # B02 经 HTTP：同名知识点更新不删行
        self.assertEqual(self.req("POST", "/knowledge_points", {
            "id": "kp_http", "course": "数据结构", "chapter": "平衡树", "name": "改名后",
        })[0], 201)
        rows = self._sql("SELECT kp_id FROM chunk WHERE doc_id='http-doc'")
        self.assertTrue(all(r[0] == "kp_http" for r in rows))

    def test_e02_invalid_min_score_is_200(self):
        status, items, _ = self.req("GET", "/search?q=%E8%99%9A%E9%9D%99&min_score=abc")
        self.assertEqual(status, 200)
        self.assertIsInstance(items, list)
        status, items, _ = self.req("POST", "/search", {"query": "虚静", "min_score": "abc"})
        self.assertEqual(status, 200)
        self.assertIsInstance(items, list)
        status, items, _ = self.req("GET", "/search?q=%E8%99%9A%E9%9D%99&min_score=2")
        self.assertEqual(status, 200)

    def test_e03_host_port_from_env(self):
        captured = {}

        class FakeServer:
            def __init__(self, addr, handler):
                captured["addr"] = addr

            def serve_forever(self):
                pass

        with mock.patch.dict(os.environ), mock.patch.object(server, "ThreadingHTTPServer", FakeServer), \
                mock.patch.object(server, "ensure_seeded", lambda: []), \
                contextlib.redirect_stdout(io.StringIO()):
            os.environ["HOST"] = "0.0.0.0"
            os.environ["PORT"] = "8123"
            server.main()
            self.assertEqual(captured["addr"], ("0.0.0.0", 8123))

            os.environ.pop("HOST", None)
            os.environ.pop("PORT", None)
            server.main()
            self.assertEqual(captured["addr"], ("0.0.0.0", 8000))

    def test_e04_health_and_structure_degraded(self):
        status, data, _ = self.req("GET", "/health")
        self.assertEqual(status, 200)
        self.assertTrue(data["ok"])
        self.assertIn("embedder", data)
        self.assertIn("stats", data)

        status, data, _ = self.req("GET", "/plan_template")
        self.assertEqual(status, 200)
        self.assertEqual(data["source"], "local-static-template")
        self.assertEqual(len(data["weeks"]), 4)
        self.assertEqual(data["weeks"][0]["days"][0]["minAction"]["minutes"], 25)

        payload = {"segments": [{"text": "片段"}],
                   "note": {"title": "T", "sections": [{"h": "H", "points": [{"text": "p"}]}]}}
        status, data, _ = self.req("POST", "/structure", payload)
        self.assertEqual(status, 200)
        self.assertFalse(data["degraded"])
        self.assertIn("P.", data["sections"][0]["points"][0]["src"])

        with mock.patch.object(server.store, "stored_chunks", side_effect=RuntimeError("db down")):
            status, data, _ = self.req("POST", "/structure", payload)
        self.assertEqual(status, 200)
        self.assertTrue(data["degraded"])
        self.assertEqual(data["reason"], "PARSE")

    def test_e05_three_object_crud_and_auto_capture(self):
        # knowledge_points
        self.assertEqual(self.req("POST", "/knowledge_points", {
            "id": "kp_crud", "course": "数据结构", "chapter": "树", "name": "新建",
        })[0], 201)
        _, items, _ = self.req("GET", "/knowledge_points")
        self.assertTrue(any(i["id"] == "kp_crud" for i in items))
        self.assertEqual(self.req("PATCH", "/knowledge_points/kp_crud", {"name": "已改名"})[0], 200)
        _, items, _ = self.req("GET", "/knowledge_points")
        self.assertEqual([i["name"] for i in items if i["id"] == "kp_crud"], ["已改名"])
        self.assertEqual(self.req("DELETE", "/knowledge_points/kp_crud")[0], 200)
        _, items, _ = self.req("GET", "/knowledge_points")
        self.assertFalse(any(i["id"] == "kp_crud" for i in items))

        # questions
        self.assertEqual(self.req("POST", "/questions", {
            "id": "q_crud", "kp_id": "kp_http", "stem": "题面",
        })[0], 201)
        _, items, _ = self.req("GET", "/questions")
        self.assertTrue(any(i["id"] == "q_crud" for i in items))
        self.assertEqual(self.req("PUT", "/questions/q_crud", {"stem": "改题面"})[0], 200)
        _, items, _ = self.req("GET", "/questions")
        self.assertEqual([i["stem"] for i in items if i["id"] == "q_crud"], ["改题面"])
        self.assertEqual(self.req("DELETE", "/questions/q_crud")[0], 200)

        # mastery_records：auto_capture（可解释）+ PATCH 撤销（可撤销）
        status, rec, _ = self.req("POST", "/mastery_records/auto_capture", {
            "kp_id": "kp_http", "reason": "错因：混淆左旋右旋", "qid": "", "wrong_answer": "B",
        })
        self.assertEqual(status, 201)
        self.assertEqual(rec["reason"], "错因：混淆左旋右旋")
        self.assertIs(rec["revoked"], False)
        rid = rec["id"]
        self.assertEqual(self.req("PATCH", f"/mastery_records/{rid}", {"revoked": True})[0], 200)
        self.assertEqual(store.get_mastery_record(rid)["revoked"], 1)
        self.assertEqual(self.req("PATCH", f"/mastery_records/{rid}", {"mastery_status": "已掌握"})[0], 200)

        # 默认 GET 隐藏已撤销记录；store 仍可显式取回（软删除可追溯）
        _, items, _ = self.req("GET", "/mastery_records")
        self.assertFalse(any(i["id"] == rid for i in items))
        self.assertFalse(any(i["id"] == rid for i in store.list_mastery_records(include_revoked=False)))
        self.assertTrue(any(i["id"] == rid for i in store.list_mastery_records(include_revoked=True)))
        self.assertEqual(self.req("DELETE", f"/mastery_records/{rid}")[0], 200)

        status, data, _ = self.req("POST", "/mastery_records/auto_capture", {"kp_id": "kp_http"})
        self.assertEqual(status, 400)
        self.assertTrue(data["degraded"])
        self.assertEqual(data["reason"], "REQUEST")

    def test_error_and_no_body_contract(self):
        status, data, raw = self.req("OPTIONS", "/search")
        self.assertEqual(status, 204)
        self.assertEqual(raw, b"")
        status, data, _ = self.req("GET", "/no-such-route")
        self.assertEqual(status, 404)
        self.assertTrue(data["degraded"])
        self.assertEqual(data["reason"], "ROUTE")


if __name__ == "__main__":
    unittest.main()
