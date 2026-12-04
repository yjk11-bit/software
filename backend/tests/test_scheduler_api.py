"""B6 FSRS 调度器 HTTP 集成自测（标准库 unittest，零依赖）。

跑法：  python backend/tests/test_scheduler_api.py
    或 python -m unittest discover -s backend/tests -p "test_*.py"

测什么（S5 决议 4 / ADR-002：FSRS 默认参数 + legacy 回退 + shadow 切换 + 遗忘→Again）：
本文件只测 server.py 新增的 /review/{register,rate,due,card,mode,config,shadow,history}
路由集成（scheduler.py 引擎纯函数已由 test_scheduler.py 覆盖），不依赖图谱/意愿 context。
1. 注册卡 → 双引擎 new 卡；默认 active=legacy（安全 shadow 起步）
2. 评分 → shadow 同时算 legacy+fsrs，selected=active 引擎结果，带 due_delta_seconds
3. 遗忘/忘记 → Again（API 接受中文评分词）
4. event_id 幂等：重放 duplicate=True 不改历史；异 payload 复用 400
5. 切换 fsrs → selected 变 fsrs；回滚 legacy；config_history 留痕
6. 到期队列 list_due_cards（now/engine 过滤，不改状态）
7. 非法 engine/缺字段 400；未知卡 404；时间倒退 400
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


class _SchedulerAPI(unittest.TestCase):
    """每用例独立库 + 独立 HTTP 服务（端口 0），只测调度路由。"""

    def setUp(self):
        self._old_db = os.environ.get("STUDYFLOW_DB")
        self.db = os.path.join(_DATA_DIR, f"sched-{os.getpid()}-{uuid.uuid4().hex[:10]}.sqlite3")
        os.environ["STUDYFLOW_DB"] = self.db
        store.init_db()
        self.httpd = ThreadingHTTPServer(("127.0.0.1", 0), server.Handler)
        self.port = self.httpd.server_address[1]
        self.thread = threading.Thread(target=self.httpd.serve_forever, daemon=True)
        self.thread.start()

    def tearDown(self):
        self.httpd.shutdown()
        self.httpd.server_close()
        self.thread.join(timeout=5)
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
        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=10)
        payload = json.dumps(body) if body is not None else None
        headers = {"Content-Type": "application/json"} if payload else {}
        conn.request(method, path, body=payload, headers=headers)
        resp = conn.getresponse()
        raw = resp.read().decode("utf-8")
        conn.close()
        try:
            data = json.loads(raw) if raw else {}
        except json.JSONDecodeError:
            data = {"_raw": raw}
        return resp.status, data

    def register(self, card_id, due_at=None):
        body = {"card_id": card_id}
        if due_at is not None:
            body["due_at"] = due_at
        return self.req("POST", "/review/register", body)

    def rate(self, card_id, rating, **kw):
        return self.req("POST", "/review/rate", {"card_id": card_id, "rating": rating, **kw})


class TestRegisterAndConfig(_SchedulerAPI):
    def test_default_engine_legacy(self):
        code, cfg = self.req("GET", "/review/config")
        self.assertEqual(code, 200)
        self.assertEqual(cfg["active_engine"], "legacy")

    def test_register_creates_dual_new_cards(self):
        code, state = self.register("kp_rbt_rotate")
        self.assertEqual(code, 201)
        self.assertEqual(state["card_id"], "kp_rbt_rotate")
        self.assertEqual(state["state"], "new")
        # 双引擎都建卡：legacy 与 fsrs 各取一次状态
        for eng in ("legacy", "fsrs"):
            c, s = self.req("GET", f"/review/card?card_id=kp_rbt_rotate&engine={eng}")
            self.assertEqual(c, 200)
            self.assertEqual(s["algorithm"], eng)

    def test_register_missing_card_400(self):
        code, _ = self.req("POST", "/review/register", {})
        self.assertEqual(code, 400)

    def test_card_unknown_returns_default_new(self):
        # 引擎 _load_card 对未注册卡返回 new_card 预览（只读默认态，非错误）
        code, state = self.req("GET", "/review/card?card_id=does_not_exist")
        self.assertEqual(code, 200)
        self.assertEqual(state["state"], "new")
        self.assertEqual(state["algorithm"], "legacy")

    def test_card_bad_engine_400(self):
        self.register("ce")
        code, _ = self.req("GET", "/review/card?card_id=ce&engine=bogus")
        self.assertEqual(code, 400)

    def test_card_missing_id_400(self):
        code, _ = self.req("GET", "/review/card")
        self.assertEqual(code, 400)


class TestRateShadow(_SchedulerAPI):
    def test_rate_produces_dual_shadow_selected_legacy(self):
        self.register("c1")
        code, sh = self.rate("c1", "Good", event_id="e1")
        self.assertEqual(code, 200)
        self.assertEqual(sh["active_engine"], "legacy")
        self.assertIn("legacy", sh)
        self.assertIn("fsrs", sh)
        self.assertEqual(sh["selected"], sh["legacy"])  # active=legacy → selected=legacy
        self.assertIn("due_delta_seconds", sh)
        self.assertFalse(sh["duplicate"])
        self.assertEqual(sh["seq"], 1)

    def test_forget_word_accepted_maps_again(self):
        # ADR-002：遗忘必须映射 Again（引擎层 normalize_rating 已测，这里验 API 接受中文词）
        self.assertEqual(scheduler.normalize_rating("遗忘"), scheduler.Rating.AGAIN)
        self.assertEqual(scheduler.normalize_rating("忘记"), scheduler.Rating.AGAIN)
        self.register("c2")
        code, sh = self.rate("c2", "遗忘", event_id="e2")
        self.assertEqual(code, 200)
        self.assertEqual(sh["seq"], 1)

    def test_numeric_and_name_ratings(self):
        self.register("c3")
        for r in (4, "Easy", "Again", 1, "Hard", 2):
            code, _ = self.rate("c3", r)
            self.assertEqual(code, 200, f"rating {r!r} 应被接受")

    def test_event_id_idempotent_replay(self):
        self.register("c4")
        c1, s1 = self.rate("c4", "Good", event_id="dup", reviewed_at="2026-12-04T10:00:00Z")
        c2, s2 = self.rate("c4", "Good", event_id="dup", reviewed_at="2026-12-04T10:00:00Z")
        self.assertEqual(c1, 200)
        self.assertEqual(c2, 200)
        self.assertFalse(s1["duplicate"])
        self.assertTrue(s2["duplicate"])
        self.assertEqual(s1["seq"], s2["seq"])  # 重放不推进历史

    def test_event_id_conflict_400(self):
        self.register("c5")
        self.rate("c5", "Good", event_id="x", reviewed_at="2026-12-04T10:00:00Z")
        code, _ = self.rate("c5", "Again", event_id="x", reviewed_at="2026-12-04T10:00:00Z")
        self.assertEqual(code, 400)  # 同 event_id 异 payload

    def test_out_of_order_400(self):
        self.register("c6")
        self.rate("c6", "Good", reviewed_at="2026-12-04T12:00:00Z")
        code, _ = self.rate("c6", "Good", reviewed_at="2026-12-04T11:00:00Z")
        self.assertEqual(code, 400)  # 时间倒退

    def test_rate_missing_fields_400(self):
        code, _ = self.req("POST", "/review/rate", {"card_id": "c7"})
        self.assertEqual(code, 400)
        code, _ = self.req("POST", "/review/rate", {"rating": "Good"})
        self.assertEqual(code, 400)

    def test_shadow_and_history_listed(self):
        self.register("c8")
        self.rate("c8", "Good", event_id="h1")
        code, sh = self.req("GET", "/review/shadow?card_id=c8")
        self.assertEqual(code, 200)
        self.assertGreaterEqual(sh["count"], 1)
        code, hist = self.req("GET", "/review/history?card_id=c8")
        self.assertEqual(code, 200)
        self.assertGreaterEqual(hist["count"], 1)


class TestModeSwitch(_SchedulerAPI):
    def test_switch_fsrs_then_rollback_legacy(self):
        self.register("m1")
        code, res = self.req("POST", "/review/mode", {"engine": "fsrs", "reason": "shadow 验证"})
        self.assertEqual(code, 200)
        self.assertEqual(res["active_engine"], "fsrs")
        self.assertTrue(res["changed"])
        # active=fsrs → selected=fsrs
        c, sh = self.rate("m1", "Good", event_id="m1e")
        self.assertEqual(c, 200)
        self.assertEqual(sh["active_engine"], "fsrs")
        self.assertEqual(sh["selected"], sh["fsrs"])
        # 回滚 legacy
        code, res2 = self.req("POST", "/review/mode", {"engine": "legacy", "reason": "回滚"})
        self.assertEqual(code, 200)
        self.assertEqual(res2["active_engine"], "legacy")
        # 切换审计留痕（fsrs + legacy 两次）
        code, hist = self.req("GET", "/review/config/history")
        self.assertEqual(code, 200)
        self.assertGreaterEqual(hist["count"], 2)

    def test_bad_engine_400(self):
        code, _ = self.req("POST", "/review/mode", {"engine": "bogus"})
        self.assertEqual(code, 400)

    def test_missing_engine_400(self):
        code, _ = self.req("POST", "/review/mode", {})
        self.assertEqual(code, 400)

    def test_same_engine_no_change(self):
        code, res = self.req("POST", "/review/mode", {"engine": "legacy"})
        self.assertEqual(code, 200)
        self.assertFalse(res["changed"])  # 已是 legacy，不写审计


class TestDueCards(_SchedulerAPI):
    def test_due_includes_past_excludes_future(self):
        self.register("past", due_at="2026-12-01T00:00:00Z")
        self.register("future", due_at="2027-01-01T00:00:00Z")
        code, due = self.req("GET", "/review/due?now=2026-12-04T00:00:00Z")
        self.assertEqual(code, 200)
        ids = {c["card_id"] for c in due["cards"]}
        self.assertIn("past", ids)
        self.assertNotIn("future", ids)
        self.assertEqual(due["active_engine"], "legacy")

    def test_due_engine_filter(self):
        self.register("d1", due_at="2026-12-01T00:00:00Z")
        code, due = self.req("GET", "/review/due?now=2026-12-04T00:00:00Z&engine=fsrs")
        self.assertEqual(code, 200)
        self.assertTrue(all(c["algorithm"] == "fsrs" for c in due["cards"]))

    def test_due_bad_engine_400(self):
        code, _ = self.req("GET", "/review/due?engine=bogus")
        self.assertEqual(code, 400)


if __name__ == "__main__":
    unittest.main(verbosity=2)