"""S6 B4 · 可解释日志 + 意愿持久化（scope/撤销）自测（标准库 unittest，零依赖）。

跑法：  python backend/tests/test_review.py
    或 python -m unittest discover -s backend/tests -p "test_*.py"

测什么（S5 决议 9 细则④⑤ / A-W2-4 §10.2 / 开工包 B4·UC8）：
1. 结构化提示 prompt_details（type/kp_id/message）三类型
2. 可解释日志 review_log：每次出题留痕、提示结构化、reason 快照、course 过滤
3. 意愿 review_intent：必出/排除持久化、scope task/cycle、撤销 revoked_at、撤销后再加重新激活
4. active_intents 合并未撤销意愿；saved_intents 注入引擎、排除优先于持久必出
5. HTTP：POST /review/quiz 写日志返 log_id；GET /review/logs；POST/GET /review/intents；revoke
"""

from __future__ import annotations

import http.client
import json
import os
import sys
import threading
import unittest
import uuid
from datetime import datetime
from http.server import ThreadingHTTPServer

HERE = os.path.dirname(os.path.abspath(__file__))
BACKEND = os.path.dirname(HERE)
sys.path.insert(0, BACKEND)

_DATA_DIR = os.path.join(BACKEND, "data")
os.makedirs(_DATA_DIR, exist_ok=True)

import scoring  # noqa: E402
import server  # noqa: E402
import store  # noqa: E402

NOW = datetime(2026, 12, 4, 12, 0, 0)


class _IsolatedDB(unittest.TestCase):
    def setUp(self):
        self._old_db = os.environ.get("STUDYFLOW_DB")
        self.db = os.path.join(_DATA_DIR, f"review-{os.getpid()}-{uuid.uuid4().hex[:10]}.sqlite3")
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

    def seed(self):
        store.add_knowledge_point("kp_pre", "数据结构", "树", "前置点", importance=0.8)
        store.add_knowledge_point("kp_cur", "数据结构", "树", "当前点", importance=0.8)
        store.add_relation("kp_pre", "kp_cur", "prerequisite", source="seed")

    def weak(self, kp_id, n=2):
        for _ in range(n):
            store.add_mastery(kp_id, False, score=0.1, mastery_status="未掌握")


class TestPromptDetails(_IsolatedDB):
    def setUp(self):
        super().setUp()
        self.init()
        self.seed()

    def test_prereq_weak_prompt_structured(self):
        self.weak("kp_pre")
        out = scoring.rank_knowledge_points("数据结构", must_include=["kp_cur"], now=NOW)
        types = {p["type"] for p in out["prompt_details"]}
        self.assertIn("prereq_weak", types)
        pd = next(p for p in out["prompt_details"] if p["type"] == "prereq_weak")
        self.assertEqual(pd["kp_id"], "kp_pre")
        self.assertIn("是否一并加入必出", pd["message"])
        # prompts 与 prompt_details 一一对应
        self.assertEqual(len(out["prompts"]), len(out["prompt_details"]))

    def test_must_low_weight_prompt(self):
        for _ in range(3):
            store.add_mastery("kp_cur", True, score=0.95, mastery_status="已掌握")
        out = scoring.rank_knowledge_points("数据结构", must_include=["kp_cur"], now=NOW)
        self.assertTrue(any(p["type"] == "must_low_weight" for p in out["prompt_details"]))

    def test_exclude_high_freq_prompt(self):
        for _ in range(35):
            store.add_mastery("kp_cur", False, score=0.1, mastery_status="未掌握")
        out = scoring.rank_knowledge_points("数据结构", exclude=["kp_cur"], now=NOW)
        self.assertTrue(any(p["type"] == "exclude_high_freq" for p in out["prompt_details"]))


class TestReviewLog(_IsolatedDB):
    def setUp(self):
        super().setUp()
        self.init()
        self.seed()

    def test_add_and_list_log(self):
        self.weak("kp_pre")
        out = scoring.rank_knowledge_points("数据结构", must_include=["kp_cur"], now=NOW)
        lid = store.add_review_log("数据结构", out["scope"], ["kp_cur"], [],
                                   out["prompt_details"], out["items"], excluded=out["excluded"])
        self.assertTrue(lid)
        logs = store.list_review_logs("数据结构")
        self.assertEqual(len(logs), 1)
        rec = logs[0]
        self.assertEqual(rec["id"], lid)
        self.assertEqual(rec["must_include"], ["kp_cur"])
        self.assertEqual(rec["item_count"], len(out["items"]))
        self.assertTrue(any(p["type"] == "prereq_weak" for p in rec["prompt_details"]))
        # payload 快照含 reason 四字段
        item0 = rec["payload"]["items"][0]
        for f in ("base_score_breakdown", "adjustment_reason", "user_override_reason", "cold_start_flags"):
            self.assertIn(f, item0)

    def test_log_course_filter(self):
        store.add_review_log("数据结构", "task", [], [], [], [])
        store.add_review_log("中国古代文学", "task", [], [], [], [])
        self.assertEqual(len(store.list_review_logs("数据结构")), 1)
        self.assertEqual(len(store.list_review_logs()), 2)


class TestIntents(_IsolatedDB):
    def setUp(self):
        super().setUp()
        self.init()
        self.seed()

    def test_add_list_intent(self):
        iid = store.add_intent("kp_cur", "must_include", scope="cycle", context_id="cycle-1", course="数据结构", reason="期末必考")
        self.assertTrue(iid)
        rows = store.list_intents("数据结构")
        self.assertEqual(len(rows), 1)
        self.assertEqual(rows[0]["kind"], "must_include")
        self.assertEqual(rows[0]["scope"], "cycle")
        self.assertIsNone(rows[0]["revoked_at"])

    def test_invalid_intent_rejected(self):
        self.assertEqual(store.add_intent("", "must_include"), "")
        self.assertEqual(store.add_intent("kp_cur", "bogus"), "")
        self.assertEqual(store.add_intent("kp_cur", "exclude", scope="weekly"), "")

    def test_revoke_soft_delete(self):
        iid = store.add_intent("kp_cur", "exclude", scope="task", context_id="task-1")
        self.assertTrue(store.revoke_intent(iid))
        self.assertEqual(store.list_intents(), [])           # 默认不含撤销
        self.assertEqual(len(store.list_intents(include_revoked=True)), 1)
        self.assertIsNotNone(store.list_intents(include_revoked=True)[0]["revoked_at"])
        self.assertFalse(store.revoke_intent(iid))            # 再撤销无效
        self.assertFalse(store.revoke_intent("nonexistent"))

    def test_reactivate_after_revoke(self):
        iid = store.add_intent("kp_cur", "must_include", scope="cycle", context_id="cycle-1")
        store.revoke_intent(iid)
        iid2 = store.add_intent("kp_cur", "must_include", scope="cycle", context_id="cycle-1", reason="重新必出")
        rows = store.list_intents()
        self.assertEqual(len(rows), 1)                        # 唯一约束：重新激活而非新增
        self.assertIsNone(rows[0]["revoked_at"])
        self.assertEqual(rows[0]["reason"], "重新必出")

    def test_active_intents_merge(self):
        store.add_intent("kp_cur", "must_include", scope="cycle", context_id="cycle-1", course="数据结构")
        store.add_intent("kp_pre", "exclude", scope="task", context_id="task-1", course="数据结构")
        store.add_intent("kp_cur", "exclude", scope="task", context_id="task-1", course="数据结构")   # 同 kp 不同 kind 可共存
        self.assertEqual(store.active_intents("数据结构"), {"must_include": [], "exclude": []})
        act = store.active_intents("数据结构", task_id="task-1", cycle_id="cycle-1")
        self.assertIn("kp_cur", act["must_include"])
        self.assertIn("kp_pre", act["exclude"])
        other = store.active_intents("数据结构", task_id="task-2", cycle_id="cycle-2")
        self.assertEqual(other, {"must_include": [], "exclude": []})

    def test_task_consumed_once_and_cycle_not_inherited(self):
        store.add_intent("kp_cur", "must_include", scope="task", context_id="task-1", course="数据结构")
        store.add_intent("kp_pre", "exclude", scope="cycle", context_id="cycle-1", course="数据结构")
        self.assertEqual(store.consume_task_intents("数据结构", "task-1"), 1)
        self.assertEqual(store.consume_task_intents("数据结构", "task-1"), 0)
        self.assertEqual(store.active_intents("数据结构", task_id="task-1"),
                         {"must_include": [], "exclude": []})
        self.assertEqual(store.active_intents("数据结构", cycle_id="cycle-1")["exclude"], ["kp_pre"])
        self.assertEqual(store.active_intents("数据结构", cycle_id="cycle-2"),
                         {"must_include": [], "exclude": []})
        consumed = store.list_intents(scope="task", include_revoked=True)[0]
        self.assertIsNotNone(consumed["consumed_at"])
        self.assertIsNotNone(consumed["revoked_at"])

    def test_saved_intents_exclude_precedence(self):
        # 持久必出 kp_cur，但本次排除 kp_cur → 排除优先
        saved = {"must_include": ["kp_cur"], "exclude": []}
        out = scoring.rank_knowledge_points("数据结构", exclude=["kp_cur"],
                                            now=NOW, saved_intents=saved)
        self.assertNotIn("kp_cur", {it["kp_id"] for it in out["items"]})

    def test_saved_intents_must_applied(self):
        saved = {"must_include": ["kp_cur"], "exclude": []}
        out = scoring.rank_knowledge_points("数据结构", now=NOW, saved_intents=saved)
        self.assertEqual(out["items"][0]["kp_id"], "kp_cur")
        self.assertTrue(out["items"][0]["must_include"])


class _QuietHandler(server.Handler):
    def log_message(self, fmt, *args):
        pass


class TestHTTPReview(_IsolatedDB):
    def setUp(self):
        super().setUp()
        self.init()
        self.seed()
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
        return status, (json.loads(raw.decode("utf-8")) if raw else None)

    def test_quiz_writes_log(self):
        status, body = self.req("POST", "/review/quiz",
                                {"course": "数据结构", "must_include": ["kp_cur"]})
        self.assertEqual(status, 200)
        self.assertIn("log_id", body)
        self.assertIn("prompt_details", body)
        s2, logs = self.req("GET", "/review/logs?course=%E6%95%B0%E6%8D%AE%E7%BB%93%E6%9E%84")
        self.assertEqual(s2, 200)
        self.assertEqual(logs["count"], 1)
        self.assertEqual(logs["logs"][0]["id"], body["log_id"])

    def test_intent_crud_http(self):
        s, b = self.req("POST", "/review/intents",
                        {"kp_id": "kp_cur", "kind": "must_include", "scope": "cycle",
                         "context_id": "cycle-1", "course": "数据结构"})
        self.assertEqual(s, 201)
        iid = b["id"]
        s2, lst = self.req("GET", "/review/intents?scope=cycle")
        self.assertEqual(s2, 200)
        self.assertEqual(lst["count"], 1)
        s3, rv = self.req("POST", "/review/intents/revoke", {"id": iid})
        self.assertEqual(s3, 200)
        self.assertTrue(rv["revoked"])
        s4, lst2 = self.req("GET", "/review/intents")
        self.assertEqual(lst2["count"], 0)

    def test_intent_bad_request(self):
        s, _ = self.req("POST", "/review/intents", {"kp_id": "kp_cur", "kind": "bogus"})
        self.assertEqual(s, 400)
        s1, _ = self.req("POST", "/review/intents",
                         {"kp_id": "kp_cur", "kind": "must_include", "scope": "task"})
        self.assertEqual(s1, 400)  # 缺任务边界，不允许隐式持久化
        s2, _ = self.req("POST", "/review/intents/revoke", {"id": "nope"})
        self.assertEqual(s2, 404)

    def test_quiz_use_saved_intents(self):
        self.req("POST", "/review/intents",
                 {"kp_id": "kp_cur", "kind": "must_include", "scope": "cycle",
                  "context_id": "cycle-1", "course": "数据结构"})
        missing, _ = self.req("POST", "/review/quiz", {"course": "数据结构", "use_saved_intents": True})
        self.assertEqual(missing, 400)
        payload = {"course": "数据结构", "use_saved_intents": True, "cycle_id": "cycle-1"}
        s, body = self.req("POST", "/review/quiz", payload)
        self.assertEqual(s, 200)
        self.assertEqual(body["items"][0]["kp_id"], "kp_cur")
        self.assertTrue(body["items"][0]["must_include"])
        s2, again = self.req("POST", "/review/quiz", payload)
        self.assertEqual(s2, 200)
        self.assertTrue(again["items"][0]["must_include"])  # 同周期内可复用
        s3, next_cycle = self.req("POST", "/review/quiz", {**payload, "cycle_id": "cycle-2"})
        self.assertEqual(s3, 200)
        self.assertFalse(any(it["kp_id"] == "kp_cur" and it["must_include"] for it in next_cycle["items"]))

    def test_task_intent_consumed_after_first_quiz(self):
        s, created = self.req("POST", "/review/intents",
                              {"kp_id": "kp_cur", "kind": "must_include", "scope": "task",
                               "task_id": "task-http-1", "course": "数据结构"})
        self.assertEqual(s, 201)
        self.assertEqual(created["context_id"], "task-http-1")
        payload = {"course": "数据结构", "use_saved_intents": True, "task_id": "task-http-1"}
        s1, first = self.req("POST", "/review/quiz", payload)
        self.assertEqual(s1, 200)
        self.assertEqual(first["consumed_task_intents"], 1)
        self.assertTrue(first["items"][0]["must_include"])
        s2, second = self.req("POST", "/review/quiz", payload)
        self.assertEqual(s2, 200)
        self.assertEqual(second["consumed_task_intents"], 0)
        self.assertFalse(any(it["must_include"] for it in second["items"]))
        _, history = self.req("GET", "/review/intents?include_revoked=1")
        self.assertIsNotNone(history["intents"][0]["consumed_at"])

    def test_quiz_defers_unconfirmed_prerequisite(self):
        self.weak("kp_pre")
        s, body = self.req("POST", "/review/quiz",
                           {"course": "数据结构", "must_include": ["kp_cur"]})
        self.assertEqual(s, 200)
        self.assertNotIn("kp_pre", {it["kp_id"] for it in body["items"]})
        self.assertIn("kp_pre", {it["kp_id"] for it in body["deferred"]})
        self.assertTrue(any(p["type"] == "prereq_weak" for p in body["prompt_details"]))

    def test_reason_fields_nonempty_by_default(self):
        s, body = self.req("POST", "/review/quiz", {"course": "数据结构"})
        self.assertEqual(s, 200)
        for item in body["items"]:
            self.assertTrue(item["base_score_breakdown"])
            self.assertTrue(item["adjustment_reason"])
            self.assertTrue(item["user_override_reason"])
            self.assertIn("heat_cold_start", item["cold_start_flags"])

    def test_quiz_does_not_leak_other_course_must_include(self):
        store.add_knowledge_point("kp_other", "中国古代文学", "诗经", "赋比兴")
        s, body = self.req("POST", "/review/quiz",
                           {"course": "数据结构", "must_include": ["kp_other"]})
        self.assertEqual(s, 200)
        self.assertNotIn("kp_other", {it["kp_id"] for it in body["items"]})
        self.assertEqual(body["ignored_must_include"], ["kp_other"])

    def test_graph_view_and_json_export_are_read_only(self):
        before = store.stats()
        s, view = self.req("GET", "/knowledge_graph?course=%E6%95%B0%E6%8D%AE%E7%BB%93%E6%9E%84")
        self.assertEqual(s, 200)
        self.assertTrue(view["read_only"])
        self.assertEqual(view["node_count"], 2)
        self.assertEqual(view["counts_by_type"], {"prerequisite": 1, "related": 0})
        s2, exported = self.req("GET", "/knowledge_graph/export?course=%E6%95%B0%E6%8D%AE%E7%BB%93%E6%9E%84")
        self.assertEqual(s2, 200)
        self.assertEqual(json.loads(exported["content"])["edges"], view["edges"])
        self.assertEqual(store.stats(), before)
        s3, _ = self.req("GET", "/knowledge_graph")
        self.assertEqual(s3, 400)


if __name__ == "__main__":
    unittest.main(verbosity=2)
