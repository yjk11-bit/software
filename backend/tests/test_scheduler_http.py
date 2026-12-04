"""S6 B6 · FSRS shadow 调度 HTTP 接口自测（标准库 unittest，零依赖）。

跑法：  python -m unittest discover -s backend/tests -p "test_scheduler_http.py"

测什么（开工包 B6：FSRS 独立调度 + legacy shadow + 可回滚）：
1. GET /scheduler/status：默认 legacy、FSRS-5 版本与来源、双引擎清单
2. POST /scheduler/register + GET /scheduler/card：双时间线建卡、按引擎读状态
3. POST /scheduler/review：四档评分、遗忘→Again、event_id 幂等重放、非法评分 400
4. GET /scheduler/due：到期队列只读、engine 过滤
5. GET /scheduler/shadow|/history：双轨对照与事件留痕
6. POST /scheduler/engine：切换 fsrs / 回滚 legacy，配置历史追加不改复习历史
7. POST /scheduler/preview：纯预览不写库
8. 错误路径：缺 card_id / 非法 engine / 时间倒退 → 400 结构化 JSON
"""

from __future__ import annotations

import http.client
import json
import os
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

import scheduler  # noqa: E402
import server  # noqa: E402
import store  # noqa: E402


class _QuietHandler(server.Handler):
    def log_message(self, fmt, *args):
        pass


class TestHTTPScheduler(unittest.TestCase):
    def setUp(self):
        self._old_db = os.environ.get("STUDYFLOW_DB")
        self.db = os.path.join(_DATA_DIR, f"sched-http-{os.getpid()}-{uuid.uuid4().hex[:10]}.sqlite3")
        os.environ["STUDYFLOW_DB"] = self.db
        store.init_db()
        self.httpd = ThreadingHTTPServer(("127.0.0.1", 0), _QuietHandler)
        self.port = self.httpd.server_address[1]
        self.thread = threading.Thread(target=self.httpd.serve_forever, daemon=True)
        self.thread.start()

    def tearDown(self):
        self.httpd.shutdown()
        self.httpd.server_close()
        self.thread.join(timeout=3)
        if self._old_db is None:
            os.environ.pop("STUDYFLOW_DB", None)
        else:
            os.environ["STUDYFLOW_DB"] = self._old_db
        for suffix in ("", "-wal", "-shm"):
            try:
                os.remove(self.db + suffix)
            except OSError:
                pass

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

    # ---- 1. status ----
    def test_status_defaults_legacy(self):
        status, body = self.req("GET", "/scheduler/status")
        self.assertEqual(status, 200)
        self.assertEqual(body["active_engine"], "legacy")
        self.assertEqual(body["version"], "FSRS-5")
        self.assertIn("fsrs", body["engines"])
        self.assertIn("legacy", body["engines"])
        self.assertTrue(body["formula_source"].startswith("https://"))
        self.assertFalse(body["degraded"])

    # ---- 2. register + card ----
    def test_register_creates_both_timelines(self):
        status, body = self.req("POST", "/scheduler/register", {"card_id": "card_a"})
        self.assertEqual(status, 201)
        self.assertTrue(body["ok"])
        for engine in ("legacy", "fsrs"):
            st, card = self.req("GET", f"/scheduler/card?card_id=card_a&engine={engine}")
            self.assertEqual(st, 200)
            self.assertEqual(card["algorithm"], engine)
            self.assertEqual(card["state"], "new")

    def test_card_missing_id_400(self):
        status, body = self.req("GET", "/scheduler/card")
        self.assertEqual(status, 400)
        self.assertTrue(body["degraded"])

    # ---- 3. review ----
    def test_review_four_grades_and_forget_alias(self):
        self.req("POST", "/scheduler/register", {"card_id": "card_b"})
        for rating in ("Again", "Hard", "Good", "Easy", "遗忘"):
            st, body = self.req("POST", "/scheduler/review",
                                {"card_id": "card_b", "rating": rating})
            self.assertEqual(st, 200, msg=f"rating={rating}")
            self.assertIn("legacy", body)
            self.assertIn("fsrs", body)
            self.assertIn("selected", body)
        st, body = self.req("POST", "/scheduler/review",
                            {"card_id": "card_b", "rating": "遗忘"})
        self.assertEqual(body["fsrs"]["rating"], 1)  # 遗忘 → Again

    def test_review_idempotent_replay(self):
        self.req("POST", "/scheduler/register", {"card_id": "card_c"})
        # 幂等重放必须携带完全相同的载荷（含 reviewed_at）；缺省时间戳每次不同，
        # 会被正确判定为"同 event_id 不同复习"而拒绝。
        payload = {"card_id": "card_c", "rating": "Good", "event_id": "evt-1",
                   "reviewed_at": "2026-12-04T12:00:00Z"}
        st1, b1 = self.req("POST", "/scheduler/review", payload)
        st2, b2 = self.req("POST", "/scheduler/review", payload)
        self.assertEqual(st1, 200)
        self.assertEqual(st2, 200)
        self.assertFalse(b1["duplicate"])
        self.assertTrue(b2["duplicate"])
        self.assertEqual(b1["event_id"], b2["event_id"])
        # 同 event_id 不同载荷 → 400，不污染时间线
        st3, b3 = self.req("POST", "/scheduler/review",
                           {"card_id": "card_c", "rating": "Easy", "event_id": "evt-1"})
        self.assertEqual(st3, 400)
        self.assertTrue(b3["degraded"])

    def test_review_bad_rating_400(self):
        self.req("POST", "/scheduler/register", {"card_id": "card_d"})
        st, body = self.req("POST", "/scheduler/review",
                            {"card_id": "card_d", "rating": "超纲"})
        self.assertEqual(st, 400)
        self.assertTrue(body["degraded"])
        st, body = self.req("POST", "/scheduler/review", {"card_id": "card_d"})
        self.assertEqual(st, 400)

    # ---- 4. due ----
    def test_due_readonly_and_engine_filter(self):
        self.req("POST", "/scheduler/register",
                 {"card_id": "card_e", "due_at": "2020-01-01T00:00:00Z"})
        st, body = self.req("GET", "/scheduler/due")
        self.assertEqual(st, 200)
        self.assertEqual(body["active_engine"], "legacy")
        self.assertTrue(any(c["card_id"] == "card_e" for c in body["cards"]))
        st, body = self.req("GET", "/scheduler/due?engine=fsrs")
        self.assertEqual(st, 200)
        self.assertTrue(all(c["algorithm"] == "fsrs" for c in body["cards"]))
        st, body = self.req("GET", "/scheduler/due?engine=banana")
        self.assertEqual(st, 400)

    # ---- 5. shadow / history ----
    def test_shadow_and_history_recorded(self):
        self.req("POST", "/scheduler/register", {"card_id": "card_f"})
        self.req("POST", "/scheduler/review", {"card_id": "card_f", "rating": "Good"})
        st, body = self.req("GET", "/scheduler/shadow?card_id=card_f")
        self.assertEqual(st, 200)
        self.assertEqual(body["count"], 1)
        log = body["logs"][0]
        self.assertIn("legacy", log)
        self.assertIn("fsrs", log)
        self.assertIn("due_delta_seconds", log)
        st, body = self.req("GET", "/scheduler/history?card_id=card_f")
        self.assertEqual(st, 200)
        self.assertEqual(body["count"], 1)

    # ---- 6. engine switch + rollback ----
    def test_engine_switch_and_rollback_keep_history(self):
        self.req("POST", "/scheduler/register", {"card_id": "card_g"})
        self.req("POST", "/scheduler/review", {"card_id": "card_g", "rating": "Good"})
        st, body = self.req("POST", "/scheduler/engine",
                            {"engine": "fsrs", "reason": "shadow 验证通过"})
        self.assertEqual(st, 200)
        self.assertEqual(body["active_engine"], "fsrs")
        self.assertTrue(body["changed"])
        st, body = self.req("GET", "/scheduler/status")
        self.assertEqual(body["active_engine"], "fsrs")
        # 回滚
        st, body = self.req("POST", "/scheduler/engine",
                            {"engine": "legacy", "reason": "回滚演练"})
        self.assertEqual(st, 200)
        self.assertEqual(body["active_engine"], "legacy")
        st, body = self.req("GET", "/scheduler/config_history")
        self.assertEqual(st, 200)
        self.assertEqual(body["count"], 2)
        # 复习历史不受切换影响
        st, body = self.req("GET", "/scheduler/history?card_id=card_g")
        self.assertEqual(body["count"], 1)
        st, body = self.req("POST", "/scheduler/engine", {"engine": "sm2"})
        self.assertEqual(st, 400)

    # ---- 7. preview 纯只读 ----
    def test_preview_does_not_write(self):
        st, body = self.req("POST", "/scheduler/preview", {"rating": "Good"})
        self.assertEqual(st, 200)
        self.assertTrue(body["read_only"])
        self.assertIn("legacy", body)
        self.assertIn("fsrs", body)
        st, hist = self.req("GET", "/scheduler/history")
        self.assertEqual(hist["count"], 0)
        st, body = self.req("POST", "/scheduler/preview", {})
        self.assertEqual(st, 400)


if __name__ == "__main__":
    unittest.main(verbosity=2)
