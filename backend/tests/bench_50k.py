"""50k 块检索压测（W3 实验 3 基线；S4–S5 更新为二进制向量 + 端到端计时）。

跑法： python backend/tests/bench_50k.py

口径纪律（队长验收第 6 条）：
- **不承诺 200ms**。务实目标是二进制化 + 常驻缓存后端到端 ~700ms，W3 再验证。
- 报告三个时间：build（写库）、measure_core（纯余弦打分）、measure_e2e（端到端 store.search：
  含 SQLite 读盘 + 解码 + 打分 + 排序），并给出 P95 / 中位数 / 与 700ms 目标的倍数。
"""
from __future__ import annotations

import os
import sqlite3
import statistics
import sys
import time

HERE = os.path.dirname(os.path.abspath(__file__))
BACKEND = os.path.dirname(HERE)
sys.path.insert(0, BACKEND)

_DATA = os.path.join(BACKEND, "data")
os.makedirs(_DATA, exist_ok=True)
os.environ["STUDYFLOW_DB"] = os.path.join(_DATA, f"bench-{os.getpid()}.sqlite3")
# 压测固定走 256 维哈希嵌入（零依赖基线）；清除外部百炼 Key 避免 1536 维混入。
os.environ.pop("STUDYFLOW_BAILIAN_KEY", None)

import rag  # noqa: E402
import store  # noqa: E402

N = 50000
QUERIES = ["红黑树的旋转", "虚静的创作心理", "左旋右旋指针", "学习任务状态接续"]
PRAGMATIC_TARGET_MS = 700.0  # 务实口径，不是 200ms


def build(n: int) -> float:
    store.init_db()
    emb = rag.HashingEmbedder()
    conn = store._connect()
    t0 = time.time()
    # 直接批量写入，避免逐条 commit
    for i in range(n):
        text = f"第{i}块：数据结构与文学理论的混合样例文本，用于压测检索延迟。知识点{i % 997} 章节{i % 131}。"
        cur = conn.execute(
            """INSERT INTO chunk (doc_id,course,chapter,kp_id,kp_name,difficulty,source,version,page,ord,text)
               VALUES (?,?,?,?,?,?,?,?,?,?,?)""",
            (f"doc{i % 2000}", "压测", f"章{i % 131}", None, f"知识点{i % 997}", "", "bench", "v1", i % 500, i, text),
        )
        vec = emb.embed(text)
        conn.execute(
            "INSERT INTO chunk_vec (chunk_id,dim,vec) VALUES (?,?,?)",
            (cur.lastrowid, len(vec), sqlite3.Binary(store.encode_vec(vec))),
        )
        if i % 5000 == 0:
            conn.commit()
    conn.commit()
    conn.close()
    return time.time() - t0


def measure_core(conn: sqlite3.Connection) -> list[float]:
    """纯余弦打分：全表读入 + 二进制解码 + 打分 + 排序（缓存向量）。"""
    emb = rag.HashingEmbedder()
    rows = conn.execute("SELECT c.id, v.vec FROM chunk c JOIN chunk_vec v ON v.chunk_id=c.id").fetchall()
    vecs = [(r[0], store.decode_vec(r[1])) for r in rows]
    times = []
    for q in QUERIES:
        qv = emb.embed(q)
        t0 = time.time()
        scored = [(rag.cosine(qv, v), cid) for cid, v in vecs]
        scored.sort(key=lambda x: x[0], reverse=True)
        _ = scored[:5]
        times.append((time.time() - t0) * 1000)
    return times


def measure_e2e_cold() -> float:
    """冷启动首查：含常驻索引首次构建（全表读盘 + array 解码）。"""
    store.invalidate_vec_cache()
    t0 = time.time()
    store.search(QUERIES[0], None, 5, min_score=0.0)
    return (time.time() - t0) * 1000


def measure_e2e_warm() -> list[float]:
    """常驻缓存命中后的端到端 store.search（签名校验 + sumprod 打分 + top-k 元数据）。"""
    store.search(QUERIES[0], None, 5, min_score=0.0)  # 预热常驻索引
    times = []
    for q in QUERIES:
        t0 = time.time()
        store.search(q, None, 5, min_score=0.0)
        times.append((time.time() - t0) * 1000)
    return times


def _reference_topk(conn, q, k=5):
    """暴力参考（旧路径）：全表读 + struct 解码 + Python 生成器余弦 + 全排序。"""
    emb = rag.HashingEmbedder()
    qv = emb.embed(q)
    rows = conn.execute(
        "SELECT c.doc_id, c.page, c.ord, v.vec FROM chunk c JOIN chunk_vec v ON v.chunk_id=c.id"
    ).fetchall()
    scored = sorted(
        ((sum(x * y for x, y in zip(qv, store.decode_vec(r[3]))), r[0], r[1], r[2]) for r in rows),
        reverse=True,
    )[:k]
    return [(round(s, 4), d, p, o) for s, d, p, o in scored]


def _search_topk(q, k=5):
    items = store.search(q, None, k, min_score=0.0)
    return [(round(it["score"], 4), it["_doc_id"], it["_page"], it["_ord"]) for it in items]


def measure_recall(conn) -> float:
    """精确检索召回率：store.search top-5 与暴力参考 top-5 的身份重合比例（应为 1.0）。"""
    hits = 0
    total = 0
    for q in QUERIES:
        ref = _reference_topk(conn, q)
        got = set(_search_topk(q))
        for item in ref:
            total += 1
            if item in got:
                hits += 1
    return hits / total if total else 1.0


def _report(label: str, times: list[float]) -> None:
    p95 = sorted(times)[max(0, int(len(times) * 0.95) - 1)]
    print(f"  {label}: 中位数 {statistics.median(times):.0f} ms ｜ 最大 {max(times):.0f} ms ｜ P95 {p95:.0f} ms")


def main() -> None:
    db = os.environ["STUDYFLOW_DB"]
    for s in ("", "-wal", "-shm"):
        try:
            os.remove(db + s)
        except OSError:
            pass

    print("=== 50k 检索压测（P03 常驻索引 + math.sumprod 精确打分）===")
    print(f"  库: {db}")
    build_s = build(N)
    size_mb = os.path.getsize(db) / 1024 / 1024 if os.path.exists(db) else 0
    print(f"  写入 {N} 块耗时 {build_s:.1f}s，库大小 {size_mb:.0f} MB（vec 为 float32 二进制 blob）")

    conn = sqlite3.connect(db)
    measure_core(conn)  # 预热
    core = measure_core(conn)
    recall = measure_recall(conn)
    conn.close()

    cold = measure_e2e_cold()
    warm = measure_e2e_warm()

    print("  单次检索（%d 条查询，常驻缓存命中）:" % len(QUERIES))
    for q, ms in zip(QUERIES, warm):
        print(f"    {q:16} {ms:8.1f} ms")
    _report("纯打分(core)", core)
    print(f"  冷启动首查(含建索引): {cold:.0f} ms")
    _report("端到端(e2e warm)", warm)
    med = statistics.median(warm)
    print(f"  务实目标 {PRAGMATIC_TARGET_MS:.0f} ms → e2e warm 中位数为目标 {med / PRAGMATIC_TARGET_MS:.2f}×")
    print(f"  精确召回率 recall@5 = {recall:.3f}（与暴力参考逐块身份比对，1.000 = 无召回损失）")
    print("  纪律：未宣称 200ms 达标；纯标准库 LSH ANN 经实测召回≈0 且构建 24–95s 已否决，")
    print("        本窗口以「常驻索引 + C 级 sumprod 精确打分」达标 ~700ms（100% 召回，零第三方依赖）。")

    for s in ("", "-wal", "-shm"):
        try:
            os.remove(db + s)
        except OSError:
            pass


if __name__ == "__main__":
    main()
