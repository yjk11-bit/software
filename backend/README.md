# backend —— 最小知识库 + S4–S5 合规开发接口

A 的后端交付：**后端骨架 + 最小 RAG 知识库 + S4–S5 新增接口**，整条链路可跑、可测、零第三方依赖。

## 一句话

导入资料 → 切块 → 算向量 → 存 sqlite → 按语义检索；新增结构化笔记、OCR 兜底、拍照联想、静态学习计划、三核心对象 CRUD 与错题可解释可撤销可修正。**鉴权/凭据由队长决策，本服务不内置任何账号密码。**

## 怎么跑

```bash
python backend/server.py
# 默认 HOST=0.0.0.0 PORT=8000 → http://0.0.0.0:8000
# 可用环境变量覆盖：
#   HOST=127.0.0.1  仅本机（调试）
#   PORT=8123       改端口
```

首次启动会把 `seed/` 下两份样例（CS 红黑树 / 中文文心雕龙）自动导入，并先建好对应知识点。

### Android 真机 / 局域网访问

后端默认绑定 `0.0.0.0`，局域网内其他设备可访问：

1. 在电脑上运行 `python backend/server.py`，记下控制台输出的端口（默认 8000）。
2. 查电脑局域网 IP：Windows `ipconfig` 看「无线局域网适配器 WLAN」的 IPv4 地址，如 `192.168.1.23`。
3. Android 与电脑连**同一 Wi-Fi**，浏览器或 App 内请求 `http://192.168.1.23:8000/health`。
4. 若连不上，检查 Windows 防火墙是否放行 Python/8000 端口；不要用 `localhost`（那指向手机自身）。
5. 前端 H5 新版：`?mock=0` 走真实后端（自动注入 `adapters.real.js`），默认 `?mock=1` 仍走 mock。
   `adapters.real.js` 可用 `?api=http://192.168.1.23:8000` 覆盖后端基址（默认同源）。

只依赖 Python 3.9+ 标准库（`sqlite3` / `http.server` / `hashlib` / `json` / `struct` / `threading`），**不需要 pip install**（这台机器 pip 连不上 PyPI，实测约束）。

## 怎么测

```bash
python -m unittest discover -s backend/tests
# 46 个用例（33 原有契约 + 13 S4–S5 回归/HTTP），覆盖：
#   契约形状 / corpus 容错 / 空查询 / 检索质量 / 溯源 / 幂等 / 数据对象 / 分块 / embedder / 阈值
#   B02 UPSERT 不丢 chunk.kp_id / B03 min_score 非法→0.15 / B04 FK 迁移与 ON DELETE SET NULL
#   B07 confidence 返回 / P02 二进制向量兼容读 / E01–E05 HTTP 层契约（临时端口）
```

当前状态：**46 passed**（2026-11-29 复核）。测试库写在 `backend/data/test-*.sqlite3` / `s4s5-*.sqlite3`，跑完自动删除。

## 接口清单

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/health` | 健康检查 + embedder + 各类统计 |
| GET | `/stats` | 各类计数 |
| GET | `/search?q=虚静&k=3&corpus=…&min_score=0.15` | **检索**（min_score 非法→0.15，夹 [0,1]） |
| POST | `/search` | body: `{"query","corpus","k","min_score"}` |
| POST | `/ingest` | body: `{"doc_id","text","course","chapter","kp_name","kp_id","difficulty","source","version"}`；meta 白名单只收这些键 |
| GET / POST | `/structure` | MockLLM.structure 对端；body `{segments, note}` 或 `{segments, noteTemplate}`；src 由后端从本地块拼；失败 `degraded:true, reason:"PARSE"` |
| POST | `/ocr` | 云端 OCR 兜底 stub：有 `text`/`fallback_text` 原样返回并标置信度；无则空文本 + `degraded:true, reason:"NO_OCR_BACKEND"`。**不联网、不伪造识别、无 ASR** |
| POST | `/photo_associate` | body `{"text"}` → `{candidates, needs_confirm:true, source, degraded}`；仅本地知识点字符串匹配，**零网络、零外部数据** |
| GET | `/plan_template` | 确定性静态计划 `{goal, weeks[].days[], source:"local-static-template"}`；纯本地、无 AI/网络 |
| GET / POST | `/knowledge_points` | 知识点列表 / 新建（POST 即 B02 UPSERT，重复写不清空已有 `chunk.kp_id`） |
| PUT / PATCH / DELETE | `/knowledge_points/<id>` | 更新 / 删除 |
| GET / POST | `/questions` | 题目列表 / 新建（可带 `kp_id`） |
| PUT / PATCH / DELETE | `/questions/<id>` | 更新 / 删除 |
| GET / POST | `/mastery_records` | 错题/掌握度列表（默认隐藏 `revoked=1`）/ 新建 |
| PUT / PATCH / DELETE | `/mastery_records/<id>` | 更新（PATCH `{"revoked":true}` 即撤销）/ 删除 |
| POST | `/mastery_records/auto_capture` | body 必须含 `kp_id` + `reason` → `{id, reason, revoked:false, ...}`；**可解释、可撤销、可修正** |

错误响应统一 `{error, message, degraded:true, reason}`，不把栈丢给前端。`204/304` 响应不带 body（Content-Length: 0）。

`/search?q=虚静` 返回（数值为本机样例，非性能承诺）：

```json
[{"title":"神思与虚静","meta":"教材 · 第 3 页 · 相似度 0.501",
  "hit":"「陶钧文思，贵在虚静」……","tag":"神思与虚静",
  "score":0.5013,"match":"「陶钧文思，贵在虚静」……",
  "_score":0.5013,"_doc_id":"zh_文心雕龙","_page":3,"_ord":2,"confidence":1.0}]
```

前四个字段与 `demo/js/adapters.js` 的 `MockRAG.search` 返回形状一致（`_` 开头是调试字段），渲染代码不用改；`score/match/confidence` 为 v2 新增。

### 契约容错（踩过的坑，别再踩）

| 情况 | 行为 |
|---|---|
| `corpus` 传 `null` / 省略 | 全库检索 |
| `corpus` 传 doc_id 字符串 | 按该 doc 过滤 |
| `corpus` 传前端 kb 对象数组 `[{doc_id/…}]` | 提取 `doc_id`/`id`/`title` 过滤；提取不到时退化全库并加 `_corpus_fallback: true`（不静默返回空） |
| 空 query（`q=`） | 返回 200 + 前 k 块（对应 mock「空查询返回全量」），不是 400 |
| `k` 非数字或越界 | 夹到 1..50，不报 500 |
| `min_score` 非法（`abc`/`nan`/`inf`） | 用默认 0.15，夹 [0,1]，HTTP 200 不 500 |
| 内部异常 / 未知路由 | `{error, message, degraded:true, reason}`，HTTP 4xx/5xx |

## 文件

| 文件 | 作用 |
|---|---|
| `server.py` | HTTP 服务（stdlib）：参数校验、新接口、统一异常出口、HOST/PORT 环境化 |
| `rag.py` | 切块 + 哈希向量 + 余弦（零依赖） |
| `store.py` | sqlite 存取 + 检索 + 轻量迁移 + 三对象 CRUD；写操作 `threading.RLock`；向量 float32 二进制存取（兼容旧 JSON 读） |
| `schema.sql` | 三核心对象 + 六标签 + 块与向量；`question.kp_id` / `mastery_record.kp_id,qid` 均 `ON DELETE SET NULL`；`chunk.confidence` |
| `tests/test_contract.py` | 33 个原有契约与检索用例 |
| `tests/test_s4s5_regression.py` | 13 个 S4–S5 回归 + HTTP 契约用例 |
| `tests/bench_50k.py` | 50k 块压测：写入 / 纯打分 / 端到端，务实目标 ~700ms |
| `seed/` | 两份样例资料（理工 + 人文，跨专业场景） |

## 数据模型要点

- `chunk` 同时存 `kp_id`（外键 → `knowledge_point.id`，`ON DELETE SET NULL`）和 `kp_name`（显示用）。**只有 name 没有 id 会断掉「按知识点聚合掌握度」这条路**，所以两个都留。
- `mastery_record.stuck_sec` 是过程侧预留：卡住时长比答对/答错更能反映掌握情况。
- `reason`/`revoked` 支撑错题「可解释可撤销可修正」：`auto_capture` 必须写 reason；`PATCH {"revoked":true}` 软撤销（仍可追溯），`PUT/PATCH` 改字段即修正。
- `init_db()` 会自动迁移旧库（补齐新增列），**先补列再建索引**——否则 `CREATE INDEX ON chunk(kp_id)` 会在旧库上报 `no such column`。

## 检索实测样例（本机跑过，非性能数据）

```
导入：2 份资料 → 10 个块（每份 5 块）
  「红黑树 不能有连续两个红结点」→ cs_红黑树   第 2 页  0.393 ✅
  「叔叔结点是红色怎么办」        → cs_红黑树   第 4 页  0.337 ✅
  「旋转」                      → cs_红黑树   第 3 页  0.259 ✅
  「虚静」                      → zh_文心雕龙 第 3 页  0.501 ✅
  「虚静 是什么意思」             → zh_文心雕龙 第 4 页  0.302 ✅
  「左旋 右旋 指针」              → cs_红黑树   第 3 页  0.197 ✅ 不串到文学
空查询 q= → 200 + 前 k 块 ✅
k=xx     → 200，夹到合法值 ✅
旧库无 kp_id / 新列 → 自动 ALTER 补列，导入检索正常 ✅
```

## 性能口径纪律（S4–S5 验收第 6 条）

- **不宣称 200ms 达标。** 务实目标是二进制向量 + 常驻缓存后端到端 **~700ms**，W3 再验证 ANN。
- `python backend/tests/bench_50k.py` 输出写入耗时、纯打分中位数/P95、端到端（读盘 + 解码 + 打分 + 排序）中位数/P95，以及与 700ms 目标的倍数。
- 跑出真实数据前**不得对外宣称任何达标数字**；报告照抄实测值。ANN（sqlite-vec 预编译）为 W3 可选项，本窗口不承诺。

**本机实测（2026-11-29，Windows / Python 3.12.14，5 万块 / 256 维）**——目标**未达成**，如实记录：

```
写入 50000 块耗时 22.9 s，库大小 76 MB（vec 为 float32 二进制 blob）
单次检索：红黑树 2677 ms ｜ 虚静 2564 ms ｜ 左旋右旋 2735 ms ｜ 任务接续 2636 ms
纯打分(core)：中位数 1501 ms ｜ P95 1524 ms ｜ 最大 1688 ms
端到端(e2e)：中位数 2656 ms ｜ P95 2677 ms ｜ 最大 2735 ms
务实目标 700 ms → e2e 中位数为目标 3.79×（未达标）
```

结论：当前「全表读盘 + 解码 + 线性打分」在 5 万块量级端到端约 2.6 s，**未达到 ~700ms 务实目标，更未达到 200ms**。二进制化把向量体积压到约 2.5× 小于旧 JSON，但瓶颈在全表扫描；需 W3 引入 ANN（sqlite-vec / HNSW）或预加载常驻索引后再测。本窗口不宣称任何性能达标。

## 关键取舍：为什么用哈希向量而不是真 embedding

本机 **pip 连不上 PyPI**，装不了 embedding 模型。所以 W2 起用「字符 n-gram 哈希」：中文不需要分词器、不依赖模型文件、256 维可复现（测试保证）、术语/人名/公式召回足够验证链路。

**W3 换真 embedding 时只改一处**：把 `rag.HashingEmbedder` 换成调百炼 `text-embedding` 的类，`store.py` 与 `server.py` 的接口不动——这正是 `A-W1-1` 讲的"边界"思路。

## 合规边界（不可放宽）

- 出题权重原式 `错题权重×0.4 + 章节重要度×0.2 + 群体匿名难点热度×0.2 + 遗忘曲线×0.15 + 学生自评薄弱×0.05` = **待商量草案·数值勿改**，本后端**不实现**该引擎。
- 语音 ASR / 视频 / 关联课程后置；`/ocr` 仅云端兜底 stub，无真实 ASR。
- 课程模块分两步；知识结构用**知识点关联**非文件夹；内核落移动端壳，不退化成 PC 网页 LMS。
- 外部资料标「外部公开资料·待核实」；不编造实测结果。

## 还没做（后续窗口 / 队长决策）

- 真 embedding / 真 LLM 推理（`/structure` 是本地拼装对端，不调模型）。
- 鉴权、限流（凭据/账号体系由队长定，本服务不发明）。
- 真 OCR 通道（当前只接受前端 OCR 文本 fallback）、真跨设备接力（前端 adapter 标 `NO_CROSS_DEVICE`）。
- ANN 检索（sqlite-vec）为 W3 可选项。
