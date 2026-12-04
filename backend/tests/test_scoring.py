"""S6 B3 · 三层权重引擎自测（标准库 unittest，零依赖）。

跑法：  python backend/tests/test_scoring.py
    或 python -m unittest discover -s backend/tests -p "test_*.py"

测什么（S5 决议 9/10 / ADR-003 / 规格 §4：用户意愿 > 表现修正/门控 > 原五因子）：
1. 原五因子 v1 冻结基线常量精确、和为 1（数值勿改）
2. 五因子归一化：错题上限/章节重要度缺省/遗忘曲线/自评映射
3. 群体热度冷启动：<30 条有效作答取 0 + heat_cold_start；≥30 启用
4. base_score_breakdown 各贡献 = value×weight，总和 = base_score
5. 单点表现有界乘性修正 mult ∈ [0.5,1.5]（掌握高降权不归零）
6. 串通一跳门控/联动：前置薄弱→门控本点 + 提升前置；关联薄弱→提升关联（走关系表，不做图算法）
7. 用户意愿：必出强制排前 + override reason；排除移除且不连带前置
8. 提示不阻拦：必出低权重/排除高频/前置薄弱→prompts（不拦截）
9. 每题 reason 四字段齐全
10. HTTP：POST /review/quiz、GET /review/ranking、course 过滤、scope
"""

from __future__ import annotations

import http.client
import json
import os
import sys
import threading
import unittest
import uuid
from datetime import datetime, timedelta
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


def _ts(days_ago: float) -> str:
    return (NOW - timedelta(days=days_ago)).strftime("%Y-%m-%d %H:%M:%S")


class _IsolatedDB(unittest.TestCase):
    def setUp(self):
        self._old_db = os.environ.get("STUDYFLOW_DB")
        self.db = os.path.join(_DATA_DIR, f"score-{os.getpid()}-{uuid.uuid4().hex[:10]}.sqlite3")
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


class TestFrozenWeights(unittest.TestCase):
    def test_weights_exact_and_sum_one(self):
        self.assertEqual(scoring.FACTOR_WEIGHTS, {
            "wrong": 0.4, "importance": 0.2, "heat": 0.2, "forget": 0.15, "self_weak": 0.05})
        self.assertAlmostEqual(sum(scoring.FACTOR_WEIGHTS.values()), 1.0, places=9)

    def test_heat_min_answers_is_30(self):
        self.assertEqual(scoring.HEAT_MIN_ANSWERS, 30)


class TestFactors(unittest.TestCase):
    def test_wrong_cap(self):
        self.assertEqual(scoring._wrong_factor(None), 0.0)
        self.assertAlmostEqual(scoring._wrong_factor({"wrong": 1}), 1 / 3)
        self.assertEqual(scoring._wrong_factor({"wrong": 3}), 1.0)
        self.assertEqual(scoring._wrong_factor({"wrong": 9}), 1.0)  # 上限夹住

    def test_importance_default_and_clamp(self):
        self.assertEqual(scoring._importance_factor({}), 0.5)
        self.assertEqual(scoring._importance_factor({"importance": None}), 0.5)
        self.assertEqual(scoring._importance_factor({"importance": 0.9}), 0.9)
        self.assertEqual(scoring._importance_factor({"importance": 5}), 1.0)
        self.assertEqual(scoring._importance_factor({"importance": -1}), 0.0)
        self.assertEqual(scoring._importance_factor({"importance": "bad"}), 0.5)

    def test_heat_cold_start(self):
        v, cold = scoring._heat_factor(None)
        self.assertEqual(v, 0.0)
        self.assertTrue(cold)
        v, cold = scoring._heat_factor({"total": 29, "wrong": 20})
        self.assertEqual(v, 0.0)
        self.assertTrue(cold)  # <30 不启用
        v, cold = scoring._heat_factor({"total": 30, "wrong": 15})
        self.assertAlmostEqual(v, 0.5)
        self.assertFalse(cold)  # ≥30 启用

    def test_forget_linear_cap(self):
        kp = {"created_at": _ts(0)}
        self.assertAlmostEqual(scoring._forget_factor(None, kp, NOW), 0.0)
        kp7 = {"created_at": _ts(7)}
        self.assertAlmostEqual(scoring._forget_factor(None, kp7, NOW), 0.5)
        kp99 = {"created_at": _ts(99)}
        self.assertEqual(scoring._forget_factor(None, kp99, NOW), 1.0)  # 上限
        # 有作答记录用最近活动时间
        st = {"last_created": _ts(3)}
        self.assertAlmostEqual(scoring._forget_factor(st, {"created_at": _ts(99)}, NOW), 3 / 14)

    def test_self_weak_map(self):
        self.assertEqual(scoring._self_weak_factor(None), 0.5)
        self.assertEqual(scoring._self_weak_factor({"latest_status": "未掌握"}), 1.0)
        self.assertEqual(scoring._self_weak_factor({"latest_status": "模糊"}), 0.6)
        self.assertEqual(scoring._self_weak_factor({"latest_status": "已掌握"}), 0.1)

    def test_base_breakdown_sums(self):
        kp = {"importance": 0.8, "created_at": _ts(7)}
        st = {"total": 40, "wrong": 2, "latest_status": "模糊", "last_created": _ts(7)}
        base, bd, cold = scoring._base_score(kp, st, NOW)
        self.assertFalse(cold)
        for k, item in bd.items():
            self.assertAlmostEqual(item["contribution"], round(item["value"] * item["weight"], 6))
        self.assertAlmostEqual(base, round(sum(i["contribution"] for i in bd.values()), 6))
        self.assertEqual(set(bd), set(scoring.FACTOR_WEIGHTS))

    def test_perf_multiplier_bounds(self):
        self.assertEqual(scoring._perf_multiplier(0.0), 1.5)   # 极薄弱→提升上限
        self.assertEqual(scoring._perf_multiplier(1.0), 0.5)   # 已掌握→降权不归零
        self.assertEqual(scoring._perf_multiplier(0.5), 1.0)   # 中性
        self.assertTrue(0.5 <= scoring._perf_multiplier(0.2) <= 1.5)


class _QuietHandler(server.Handler):
    def log_message(self, fmt, *args):
        pass


class TestEngine(_IsolatedDB):
    def setUp(self):
        super().setUp()
        self.init()
        # 单课三点：pre（前置）→ cur（当前），rel 关联 cur
        store.add_knowledge_point("kp_pre", "数据结构", "树", "前置点", importance=0.8)
        store.add_knowledge_point("kp_cur", "数据结构", "树", "当前点", importance=0.8)
        store.add_knowledge_point("kp_rel", "数据结构", "树", "关联点", importance=0.8)
        store.add_relation("kp_pre", "kp_cur", "prerequisite", source="seed")
        store.add_relation("kp_rel", "kp_cur", "related", source="seed")

    def _weak(self, kp_id, n=2):
        for _ in range(n):
            store.add_mastery(kp_id, False, score=0.1, mastery_status="未掌握")

    def _mastered(self, kp_id, n=2):
        for _ in range(n):
            store.add_mastery(kp_id, True, score=0.95, mastery_status="已掌握")

    def test_reason_four_fields_present(self):
        out = scoring.rank_knowledge_points("数据结构", now=NOW)
        self.assertEqual(out["count"], 3)
        for it in out["items"]:
            self.assertIn("base_score_breakdown", it)
            self.assertIn("adjustment_reason", it)
            self.assertIn("user_override_reason", it)
            self.assertIn("cold_start_flags", it)
            self.assertIn("heat_cold_start", it["cold_start_flags"])

    def test_cold_start_flag_no_answers(self):
        out = scoring.rank_knowledge_points("数据结构", now=NOW)
        self.assertTrue(all(it["cold_start_flags"]["heat_cold_start"] for it in out["items"]))
        self.assertTrue(all(it["base_score_breakdown"]["heat"]["contribution"] == 0.0
                            for it in out["items"]))

    def test_prereq_gate_and_boost(self):
        self._weak("kp_pre")          # 前置薄弱
        out = scoring.rank_knowledge_points("数据结构", now=NOW)
        by = {it["kp_id"]: it for it in out["items"]}
        # 当前点被门控（gate<1），前置点被提升（boost>1）
        self.assertLess(by["kp_cur"]["adjustment_factors"]["gate"], 1.0)
        self.assertGreater(by["kp_pre"]["adjustment_factors"]["boost"], 1.0)
        self.assertTrue(any("前置" in r for r in by["kp_cur"]["adjustment_reason"]))
        self.assertTrue(any("提升优先级" in r for r in by["kp_pre"]["adjustment_reason"]))

    def test_must_include_forced_first(self):
        self._mastered("kp_cur")      # 当前点已掌握→权重低
        out = scoring.rank_knowledge_points("数据结构", must_include=["kp_cur"], now=NOW)
        self.assertEqual(out["items"][0]["kp_id"], "kp_cur")
        self.assertTrue(out["items"][0]["must_include"])
        self.assertEqual(out["items"][0]["user_override_reason"], "因你指定必出而出现")

    def test_exclude_removes_not_prereq(self):
        out = scoring.rank_knowledge_points("数据结构", exclude=["kp_cur"], now=NOW)
        ids = {it["kp_id"] for it in out["items"]}
        self.assertNotIn("kp_cur", ids)
        self.assertIn("kp_pre", ids)   # 排除不连带前置
        self.assertIn("kp_rel", ids)
        self.assertEqual(out["excluded"][0]["kp_id"], "kp_cur")
        self.assertIn("你指定", out["excluded"][0]["user_override_reason"])

    def test_prompt_low_weight_must_not_blocked(self):
        self._mastered("kp_cur")
        out = scoring.rank_knowledge_points("数据结构", must_include=["kp_cur"], now=NOW)
        # 必出仍出现（不阻拦），且有低权重提示
        self.assertIn("kp_cur", {it["kp_id"] for it in out["items"]})
        self.assertTrue(any("权重较低" in p for p in out["prompts"]))

    def test_prompt_prereq_weak_not_auto_added(self):
        self._weak("kp_pre")
        out = scoring.rank_knowledge_points("数据结构", must_include=["kp_cur"], now=NOW)
        self.assertTrue(any("是否一并加入必出" in p for p in out["prompts"]))
        # 前置不自动进必出
        by = {it["kp_id"]: it for it in out["items"]}
        self.assertFalse(by["kp_pre"]["must_include"])

    def test_prompt_exclude_high_freq(self):
        # 高频难点：错题多 + 重要度高 + ≥30 作答启用热度
        for _ in range(35):
            store.add_mastery("kp_cur", False, score=0.1, mastery_status="未掌握")
        out = scoring.rank_knowledge_points("数据结构", exclude=["kp_cur"], now=NOW)
        self.assertTrue(any("可能影响串通表现" in p for p in out["prompts"]))

    def test_heat_enabled_at_30(self):
        for i in range(30):
            store.add_mastery("kp_cur", i % 2 == 0, score=0.5, mastery_status="模糊")
        out = scoring.rank_knowledge_points("数据结构", now=NOW)
        by = {it["kp_id"]: it for it in out["items"]}
        self.assertFalse(by["kp_cur"]["cold_start_flags"]["heat_cold_start"])
        self.assertGreater(by["kp_cur"]["base_score_breakdown"]["heat"]["contribution"], 0.0)

    def test_course_filter(self):
        store.add_knowledge_point("kp_zh", "中国古代文学", "文心", "ZH")
        out = scoring.rank_knowledge_points("数据结构", now=NOW)
        self.assertEqual(out["count"], 3)
        self.assertTrue(all(it["course"] == "数据结构" for it in out["items"]))

    def test_scope_echo(self):
        self.assertEqual(scoring.rank_knowledge_points("数据结构", scope="cycle", now=NOW)["scope"], "cycle")
        self.assertEqual(scoring.rank_knowledge_points("数据结构", scope="bogus", now=NOW)["scope"], "task")

    def test_mastery_stats_aggregation(self):
        self._weak("kp_pre", 3)
        store.add_mastery("kp_pre", True, score=0.9, mastery_status="已掌握")
        st = store.mastery_stats()["kp_pre"]
        self.assertEqual(st["total"], 4)
        self.assertEqual(st["wrong"], 3)
        self.assertEqual(st["latest_status"], "已掌握")  # 最新快照

    def test_revoked_excluded_from_stats(self):
        store.add_mastery("kp_pre", False, mastery_status="未掌握", revoked=1)
        self.assertNotIn("kp_pre", store.mastery_stats())


class TestHTTPScoring(_IsolatedDB):
    def setUp(self):
        super().setUp()
        self.init()
        store.add_knowledge_point("kp_a", "数据结构", "树", "A", importance=0.8)
        store.add_knowledge_point("kp_b", "数据结构", "树", "B", importance=0.6)
        store.add_relation("kp_a", "kp_b", "prerequisite", source="seed")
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

    def test_post_review_quiz(self):
        status, body = self.req("POST", "/review/quiz",
                                {"course": "数据结构", "must_include": ["kp_b"], "exclude": []})
        self.assertEqual(status, 200)
        self.assertFalse(body["degraded"])
        self.assertEqual(body["items"][0]["kp_id"], "kp_b")
        self.assertEqual(body["factor_weights"]["wrong"], 0.4)

    def test_get_review_ranking(self):
        status, body = self.req("GET", "/review/ranking?course=%E6%95%B0%E6%8D%AE%E7%BB%93%E6%9E%84")
        self.assertEqual(status, 200)
        self.assertEqual(body["count"], 2)

    def test_get_ranking_must_exclude_query(self):
        status, body = self.req("GET", "/review/ranking?must_include=kp_b&exclude=kp_a")
        self.assertEqual(status, 200)
        ids = {it["kp_id"] for it in body["items"]}
        self.assertIn("kp_b", ids)
        self.assertNotIn("kp_a", ids)


if __name__ == "__main__":
    unittest.main(verbosity=2)
