"""S6 B3 · 期末复习出题三层权重引擎（可解释混合机制）。

队长 S5 拍板（m00056/m00063）/ ADR-003 / 规格 §4：
    优先级 = 用户意愿 > 表现修正/门控 > 原五因子基础分

- 第三层·基础分：原五因子 **v1 冻结基线**（数值勿改；变更须队长显式批准并回写，禁隐式调参）。
- 第二层·表现修正/门控：单点表现做**有界乘性修正**（不写成新独立权重）；串通表现走
  knowledge_point_relation 的 prerequisite/related 边做**一跳门控/联动**（不做图算法）。
- 第一层·用户意愿：必出白名单强制放入、排除黑名单移除；意愿为准、提示不阻拦；
  必出查前置薄弱→提示「是否一并加入必出」由用户确认不自动补；排除不连带前置。

每题必带 reason 四字段：base_score_breakdown / adjustment_reason /
user_override_reason / cold_start_flags（规格 §4.4）。

粒度：v1 只做知识点级，引擎只认知识点 ID 集合（整章必出由前端展开为集合提交）。
本模块不实现 FSRS 调度（B6 另行，只管「何时复习」，不干预本权重公式）。
"""
from __future__ import annotations

from datetime import datetime

import store

# ---- 原五因子 v1 冻结基线（S5 决议 10 / ADR-003，数值勿改）--------------------
# 出题优先级 = 错题权重×0.4 + 章节重要度×0.2 + 群体匿名难点热度×0.2 + 遗忘曲线×0.15 + 学生自评薄弱×0.05
FACTOR_WEIGHTS = {
    "wrong": 0.4,        # 错题权重
    "importance": 0.2,   # 章节重要度
    "heat": 0.2,         # 群体匿名难点热度
    "forget": 0.15,      # 遗忘曲线
    "self_weak": 0.05,   # 学生自评薄弱
}
FACTOR_LABELS = {
    "wrong": "错题权重", "importance": "章节重要度", "heat": "群体匿名难点热度",
    "forget": "遗忘曲线", "self_weak": "学生自评薄弱",
}
HEAT_MIN_ANSWERS = 30    # 群体热度冷启动阈值（规格 §4.1：按知识点维度 ≥30 条有效作答再启用）

# ---- v1 归一化/映射常量（实现细节，非冻结公式权重；透明可解释、变更留痕）--------
WRONG_CAP = 3                 # 错题次数归一化上限：≥3 次记满 1.0
FORGET_CAP_DAYS = 14.0        # 遗忘曲线线性上限天数（v1 手写系数参照，非 FSRS）
IMPORTANCE_DEFAULT = 0.5      # 章节重要度缺省中性值
SELF_WEAK_MAP = {"未掌握": 1.0, "模糊": 0.6, "已掌握": 0.1}
SELF_WEAK_DEFAULT = 0.5       # 无作答记录时自评薄弱中性值
STATUS_PERF_MAP = {"未掌握": 0.0, "模糊": 0.5, "已掌握": 1.0}
PERF_BOUND = 0.5              # 单点表现有界乘性修正幅度：mult ∈ [0.5, 1.5]
WEAK_THRESHOLD = 0.5          # 表现掌握度 < 此值判「薄弱」（触发串通门控/联动）
GATE_FACTOR = 0.7             # 前置薄弱门控乘子（降低直接出题概率，不判死）
PREREQ_BOOST = 1.3            # 前置节点被后置依赖且薄弱时的优先级提升乘子
RELATED_BOOST = 1.15          # 关联节点未一并掌握时的提升乘子
LOW_WEIGHT_THRESHOLD = 0.3    # 必出但权重低于此值→提示「权重较低，确认必出？」（不阻拦）
HIGH_FREQ_THRESHOLD = 0.6     # 排除但基础分高于此值→提示「可能影响串通表现」（不阻拦）


def _clamp(v: float, lo: float = 0.0, hi: float = 1.0) -> float:
    return max(lo, min(hi, v))


def _days_since(ref: str | None, now: datetime) -> float:
    if not ref:
        return FORGET_CAP_DAYS  # 无时间参照→按上限（久未活动）
    try:
        t = datetime.strptime(ref, "%Y-%m-%d %H:%M:%S")
    except (ValueError, TypeError):
        try:
            t = datetime.fromisoformat(ref)
        except (ValueError, TypeError):
            return FORGET_CAP_DAYS
    return max(0.0, (now - t).total_seconds() / 86400.0)


# ---- 第三层·五因子（各归一化到 [0,1]）----------------------------------------

def _wrong_factor(stats: dict | None) -> float:
    if not stats:
        return 0.0
    return _clamp(stats["wrong"] / WRONG_CAP)


def _importance_factor(kp: dict) -> float:
    v = kp.get("importance")
    try:
        return _clamp(float(v) if v is not None else IMPORTANCE_DEFAULT)
    except (TypeError, ValueError):
        return IMPORTANCE_DEFAULT


def _heat_factor(stats: dict | None) -> tuple[float, bool]:
    """群体匿名难点热度 + 冷启动标记。不足 30 条有效作答→取 0 且 heat_cold_start=True。"""
    if not stats or stats["total"] < HEAT_MIN_ANSWERS:
        return 0.0, True
    return _clamp(stats["wrong"] / stats["total"]), False


def _forget_factor(stats: dict | None, kp: dict, now: datetime) -> float:
    ref = (stats or {}).get("last_created") or kp.get("created_at")
    return _clamp(_days_since(ref, now) / FORGET_CAP_DAYS)


def _self_weak_factor(stats: dict | None) -> float:
    if not stats:
        return SELF_WEAK_DEFAULT
    return SELF_WEAK_MAP.get(stats["latest_status"], SELF_WEAK_DEFAULT)


def _base_score(kp: dict, stats: dict | None, now: datetime) -> tuple[float, dict, bool]:
    heat, cold = _heat_factor(stats)
    values = {
        "wrong": _wrong_factor(stats),
        "importance": _importance_factor(kp),
        "heat": heat,
        "forget": _forget_factor(stats, kp, now),
        "self_weak": _self_weak_factor(stats),
    }
    breakdown = {}
    total = 0.0
    for k, v in values.items():
        w = FACTOR_WEIGHTS[k]
        contrib = round(v * w, 6)
        breakdown[k] = {
            "label": FACTOR_LABELS[k], "value": round(v, 6),
            "weight": w, "contribution": contrib,
        }
        total += contrib
    if cold:
        breakdown["heat"]["note"] = "群体数据不足，热度因子未启用"
    return round(total, 6), breakdown, cold


# ---- 第二层·单点表现有界乘性修正 ----------------------------------------------

def _perf(stats: dict | None) -> float:
    """掌握度信号 0..1：状态映射与正确率各半，避免 score 缺省 0 误判。"""
    if not stats or stats["total"] == 0:
        return 0.5  # 未知中性
    status_perf = STATUS_PERF_MAP.get(stats["latest_status"], 0.5)
    correct_ratio = (stats["total"] - stats["wrong"]) / stats["total"]
    return _clamp(0.5 * status_perf + 0.5 * correct_ratio)


def _perf_multiplier(perf: float) -> float:
    # 掌握度低→提升(→1.5)，掌握度高→降权但不归零(→0.5)；perf∈[0,1] 线性映射到 [1+BOUND, 1-BOUND]
    return _clamp(1.0 + PERF_BOUND * (1.0 - 2.0 * perf), 1.0 - PERF_BOUND, 1.0 + PERF_BOUND)


# ---- 主引擎 ----------------------------------------------------------------

def rank_knowledge_points(course: str | None = None, must_include=(), exclude=(),
                          scope: str = "task", now: datetime | None = None,
                          saved_intents: dict | None = None) -> dict:
    """三层混合出题排序。返回 {items, excluded, prompts, prompt_details, scope, factor_weights, count}。

    items 每项含 kp 基本信息 + base_score + adjusted_score + reason 四字段 + 修正数值明细。
    必出项强制排前（即便低权重），其余按 adjusted_score 降序。提示只提示不阻拦。
    saved_intents（B4/UC8）：持久化意愿 {must_include,exclude}，与本次请求合并；
    冲突时本次排除优先于持久必出（意愿为准、最近显式操作优先）。
    """
    now = now or datetime.now()
    must = {x for x in (must_include or ()) if x}
    excl = {x for x in (exclude or ()) if x}
    if saved_intents:
        must |= {x for x in saved_intents.get("must_include", ()) if x}
        excl |= {x for x in saved_intents.get("exclude", ()) if x}
        must -= excl  # 排除优先：本次/持久排除胜过持久必出

    kps = store.list_knowledge_points(course)
    by_id = {kp["id"]: kp for kp in kps}
    # 指定 course 时绝不把其他课程的 ID 偷渡进结果；未指定 course 才允许全局 ID 集合。
    ignored_must: list[str] = []
    for kid in sorted(must):
        if kid not in by_id:
            kp = store.get_knowledge_point(kid)
            if kp and (not course or kp.get("course") == course):
                by_id[kid] = kp
            elif kp:
                ignored_must.append(kid)
    stats = store.mastery_stats()
    rels = store.list_relations(course)

    # 一跳邻接：prerequisite 边 src=前置 dst=当前；related 无向
    prereq_of: dict[str, list[str]] = {}
    related_of: dict[str, list[str]] = {}
    for e in rels:
        s, d, t = e["src_kp_id"], e["dst_kp_id"], e["edge_type"]
        if t == "prerequisite":
            prereq_of.setdefault(d, []).append(s)
        elif t == "related":
            related_of.setdefault(s, []).append(d)
            related_of.setdefault(d, []).append(s)

    def name(kid: str) -> str:
        kp = by_id.get(kid)
        return (kp or {}).get("name") or kid

    # 逐点算基础分 + 单点表现
    info: dict[str, dict] = {}
    for kid, kp in by_id.items():
        st = stats.get(kid)
        base, breakdown, cold = _base_score(kp, st, now)
        perf = _perf(st)
        info[kid] = {
            "kp": kp, "base": base, "breakdown": breakdown, "cold": cold,
            "perf": perf, "perf_mult": _perf_multiplier(perf),
            "weak": perf < WEAK_THRESHOLD, "gate": 1.0, "boost": 1.0,
            "adj_reasons": [],
        }

    # 串通门控/联动（一跳，尊重排除集合，不做图算法）
    for kid, d in info.items():
        for pre in prereq_of.get(kid, []):
            pd = info.get(pre)
            if pd and pd["weak"]:
                d["gate"] *= GATE_FACTOR
                d["adj_reasons"].append(
                    f"前置「{name(pre)}」未掌握，门控降低本点直接出题概率（不判死）")
                if pre not in excl:
                    pd["boost"] *= PREREQ_BOOST
                    pd["adj_reasons"].append(
                        f"因后置「{name(kid)}」依赖且本点薄弱，提升优先级")
        for other in related_of.get(kid, []):
            od = info.get(other)
            if od and od["weak"] and other not in excl:
                od["boost"] *= RELATED_BOOST
                od["adj_reasons"].append(
                    f"关联「{name(kid)}」未一并掌握，提升本点优先级")

    for d in info.values():
        d["adjusted"] = round(d["base"] * d["perf_mult"] * d["gate"] * d["boost"], 6)

    # 第一层·用户意愿覆盖
    items, excluded, prompts = [], [], []
    prompt_details: list[dict] = []  # B4：结构化提示，进可解释日志

    def add_prompt(ptype: str, kp_id: str, msg: str) -> None:
        prompts.append(msg)
        prompt_details.append({"type": ptype, "kp_id": kp_id, "message": msg})

    for kid, d in info.items():
        kp = d["kp"]
        if kid in excl:
            excluded.append({
                "kp_id": kid, "name": kp.get("name", kid),
                "user_override_reason": "本次已排除（你指定）；其前置仍按权重参与，不连带排除",
            })
            if d["base"] >= HIGH_FREQ_THRESHOLD:
                add_prompt("exclude_high_freq", kid,
                           f"排除高频难点「{name(kid)}」可能影响串通表现（提示不阻拦）")
            continue  # 排除不连带前置：前置仍按权重参与
        override = ""
        is_must = kid in must
        if is_must:
            override = "因你指定必出而出现"
            if d["adjusted"] < LOW_WEIGHT_THRESHOLD:
                add_prompt("must_low_weight", kid,
                           f"「{name(kid)}」权重较低，确认必出？（提示不阻拦）")
            for pre in prereq_of.get(kid, []):
                pd = info.get(pre)
                if pd and pd["weak"] and pre not in excl and pre not in must:
                    add_prompt("prereq_weak", pre,
                               f"前置「{name(pre)}」较弱，是否一并加入必出？（由你确认，不自动强制）")
        items.append({
            "kp_id": kid, "name": kp.get("name", kid),
            "course": kp.get("course", ""), "chapter": kp.get("chapter", ""),
            "must_include": is_must,
            "base_score": d["base"], "adjusted_score": d["adjusted"],
            "base_score_breakdown": d["breakdown"],
            "adjustment_reason": d["adj_reasons"] or ["无额外表现修正，按基础分与有界表现系数排序"],
            "user_override_reason": override or "无用户覆盖，按权重排序",
            "cold_start_flags": {"heat_cold_start": d["cold"]},
            "adjustment_factors": {
                "perf": round(d["perf"], 6), "perf_mult": round(d["perf_mult"], 6),
                "gate": round(d["gate"], 6), "boost": round(d["boost"], 6),
            },
        })

    # 必出强制排前，其余按修正分降序（同分按 id 稳定）
    items.sort(key=lambda x: (not x["must_include"], -x["adjusted_score"], x["kp_id"]))
    return {
        "items": items, "excluded": excluded, "prompts": prompts,
        "prompt_details": prompt_details,
        "scope": scope if scope in ("task", "cycle") else "task",
        "ignored_must_include": ignored_must,
        "factor_weights": dict(FACTOR_WEIGHTS), "count": len(items),
    }


def select_quiz_items(ranked: dict) -> dict:
    """UC3：组卷层留用户确认；未确认的薄弱前置只进提示，不进 items。

    `/review/ranking` 仍返回完整排序供诊断；本函数只服务 `/review/quiz`，
    不改基础分、修正系数或前置提示本身。
    """
    pending = {p.get("kp_id") for p in ranked.get("prompt_details", [])
               if p.get("type") == "prereq_weak"}
    items, deferred = [], []
    for item in ranked.get("items", []):
        if item.get("kp_id") in pending and not item.get("must_include"):
            deferred.append(item)
        else:
            items.append(item)
    out = dict(ranked)
    out["items"] = items
    out["deferred"] = deferred
    out["count"] = len(items)
    return out
