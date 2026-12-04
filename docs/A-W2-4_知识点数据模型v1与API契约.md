# 知识点数据模型 v1 与 API 契约（W2 v1.1）

> A · W2 交付物 ③（手册 3.3）｜ 2026-11-22
> 权威来源：《产品功能规格_赛题1.md》**§1.2 六标签 / §1.3 三对象 / §3.3 错题八字段**
> 本文与 `backend/schema.sql` **逐字段一致**（代码是契约的实现，不是另一份东西）。

---

## 一、三条铁律（先立规矩，再谈字段）

1. **底层用「知识点关联」，不用文件夹分组**（手册 3.3 ③ 要求）。
   课程 → 章节 → 知识点 是**层级归属**，知识点之间的 `prereq` / `related_courses` 是**关联**。
   同一份资料可以挂多个知识点，**不做物理目录移动**。
2. **每个 AI 产出的结论必须能点回原始位置**：`chunk.page`（课件页码）+ `doc_id`（哪份资料）+ `ord`（块序号）。
   没有溯源字段的结论**不允许入库**。
3. **低置信度一律可检查可修正**：`confidence < 0.8` 标黄（沿用 demo 既有范式），人工改后的文本才进 `chunk.text`。

---

## 二、六标签（每份资料块必打）

> 规格 §1.2 原文：`课程 / 章节 / 知识点 / 难度 / 来源 / 版本`

| 标签 | 字段名 | 类型 | 必填 | 取值 | 说明 |
|---|---|---|---|---|---|
| 课程 | `course` | string | ✅ | 如「数据结构」「中国古代文学」 | |
| 章节 | `chapter` | string | ✅ | 如「平衡树」「文心雕龙」 | |
| 知识点 | `kp_id` + `kp_name` | string | ⭕ | `kp_id` 关联 `knowledge_point.id`；`kp_name` 供显示 | `kp_id` 可为空（未挂知识点的块允许存在） |
| 难度 | `difficulty` | string | ⭕ | `易` / `中` / `难` | 空表示未标 |
| 来源 | `source` | string | ⭕ | `课件` / `教材` / `手写笔记` / `录音` / `代码截图` | |
| 版本 | `version` | string | ⭕ | 默认 `v1` | 资料修订时递增 |

---

## 三、三核心数据对象

### 3.1 知识点 `knowledge_point`

> 规格 §1.3①：课程-章节归属、前置关系、**关联课程**、资料溯源

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `id` | string (PK) | ✅ | 如 `kp_rbt_rotate` |
| `course` | string | ✅ | 课程 |
| `chapter` | string | ✅ | 章节 |
| `name` | string | ✅ | 知识点名，如「红黑树旋转」 |
| `prereq` | string | ⭕ | 前置知识点 id，逗号分隔（如 `kp_bst,kp_rotation`） |
| **`related_courses`** | string | ⭕ | **⚠️ deprecated（S5 决议 3）**：降为派生缓存字段，事实源迁至 `knowledge_point_relation` 关系表（`shared` 边）；跨课程复用 >50 条且查询复杂时触发图存储评估（ADR-001） |
| `difficulty` | string | ⭕ | 难度 |
| `importance` | real | ⭕ | 章节重要度 [0,1]，默认 0.5；B3 原五因子「章节重要度×0.2」输入（2026-12-04 加） |
| `source` | string | ⭕ | 来源 |
| `version` | string | ⭕ | 默认 `v1` |
| `created_at` | string | 自动 | 本地时间 |

**资料溯源不在本表**：知识点级的溯源由 `chunk.kp_id` 反查（一个知识点对应哪些块、每块在第几页），避免在知识点上复制一堆页码。

### 3.2 题目 `question`

> 规格 §1.3②：对应知识点、难度、题型、来源

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `id` | string (PK) | ✅ | |
| `kp_id` | string | ✅ | 对应知识点 |
| `stem` | string | ✅ | 题干 |
| `qtype` | string | ⭕ | `选择` / `填空` / `简答` / `证明` |
| `difficulty` | string | ⭕ | |
| `source` | string | ⭕ | 自编 / 教材 / AI 生成 |
| `version` | string | ⭕ | |
| `created_at` | string | 自动 | |

### 3.3 错题·掌握度记录 `mastery_record` —— **严格对齐 §3.3 八字段**

> 规格 §3.3 原文：`题目 / 错误答案 / 错误类型 / 对应知识点 / 难度 / 首次错因 / 复习次数 / 掌握状态`

| # | 规格字段 | 字段名 | 类型 | 必填 | 取值 / 说明 |
|---|---|---|---|---|---|
| ① | 题目 | `qid` | string | ⭕ | 指向 `question.id`；手工录入时可为空 |
| ② | 错误答案 | `wrong_answer` | string | ⭕ | 学生实际写下的答案 |
| ③ | 错误类型 | `error_type` | string | ⭕ | `概念错` / `计算错` / `审题错` / `漏步` / `表达不清` |
| ④ | 对应知识点 | `kp_id` | string | ✅ | |
| ⑤ | 难度 | `difficulty` | string | ⭕ | 与题目难度一致 |
| ⑥ | 首次错因 | `first_cause` | string | ⭕ | 人可读的一句话，如「把左旋右旋记反了」 |
| ⑦ | 复习次数 | `review_count` | int | ⭕ | 默认 0 |
| ⑧ | 掌握状态 | `mastery_status` | string | ⭕ | `未掌握` / `模糊` / `已掌握`，默认 `未掌握` |
| — | *（派生）* | `correct` | int | ⭕ | 本次判定 1 对 / 0 错 |
| — | *（派生）* | `score` | real | ⭕ | 掌握度数值快照 0–1 |
| — | *（过程侧）* | `stuck_sec` | int | ⭕ | **卡住时长（秒）**——比「对/错」更能反映掌握情况 |
| — | *（过程侧）* | `note` | string | ⭕ | 备注 |
| — | *（自动）* | `id` / `created_at` | — | — | |

> **为什么多留 5 个派生/过程字段**：八字段是**快照**，诊断要的是**趋势**。`stuck_sec` 是「过程侧」差异化的最小抓手（竞品都没有）。

### 3.4 资料块 `chunk`（RAG 检索单元，六标签的载体）

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `id` | int (PK 自增) | 自动 | |
| `doc_id` | string | ✅ | 哪份资料 |
| `course` / `chapter` / `difficulty` / `source` / `version` | string | ⭕ | 六标签中的 5 个 |
| `kp_id` | string (FK→`knowledge_point.id`) | ⭕ | **空则存 NULL，不能存 `''`**（非 NULL 会触发外键失败，踩过这个坑） |
| `kp_name` | string | ⭕ | 显示与检索权重用 |
| `page` | int | ⭕ | **课件页码**（溯源关键） |
| `ord` | int | ⭕ | 块序号（溯源关键） |
| `text` | string | ✅ | 块正文 |

### 3.5 向量 `chunk_vec`（与块 1:1）

| 字段 | 类型 | 说明 |
|---|---|---|
| `chunk_id` | int (PK, FK→`chunk.id` ON DELETE CASCADE) | |
| `dim` | int | 当前 256 |
| `vec` | text | JSON 数组（float），L2 已归一化 |

---

## 四、关系图（知识点关联，不是文件夹）

```
                    ┌─────────────┐
                    │   course    │  「数据结构」
                    └──────┬──────┘
                           │ 层级归属
                    ┌──────┴──────┐
                    │   chapter   │  「平衡树」
                    └──────┬──────┘
                           │ 层级归属
              ┌────────────┴────────────┐
              │     knowledge_point     │  kp_rbt_rotate
              │  id / name / difficulty │
              └───┬─────────┬───────┬───┘
        prereq   │         │       │  related_courses
        （前置）  │         │       │  （关联课程，跨课程复用）
                 ▼         │       ▼
        kp_bst, kp_rotation│     「算法设计」
                           │
              ┌────────────┴────────────┐
              │  chunk (资料块)          │  ← 六标签挂这里
              │  page / ord / text      │  ← 溯源在这里
              └────────────┬────────────┘
                           │ 1:1
                    ┌──────┴──────┐
                    │  chunk_vec  │
                    └─────────────┘

   其他两对象：
   question ──kp_id──► knowledge_point
   mastery_record ──kp_id──► knowledge_point
                  ──qid───► question
```

**三条链路都读同一批对象**（规格 §1.3 的决策理由）：

| 链路 | 读什么 | 产出 |
|---|---|---|
| 诊断（苏格拉底） | `mastery_record`（按 `kp_id` 聚合） | 薄弱知识点清单 |
| 出题（复习） | `question` + `mastery_record` | 按权重排序的题目 |
| 复习（错题本） | `mastery_record` + `chunk`（回原页） | 可点回页码的错题卡 |

---

## 五、API 契约

### 5.1 已实现（`backend/server.py`，W2 可跑）

| 方法 | 路径 | 入参 | 返回 |
|---|---|---|---|
| GET | `/health` | — | `{ok, embedder, stats}` |
| GET | `/stats` | — | `{chunks, docs, knowledge_point, question, mastery_record, db}` |
| GET | `/search` | `q`, `k`(1–50，默认 5), `corpus`(可选), `min_score`(默认 0.15) | 见 5.2 |
| POST | `/search` | `{query, corpus, k, min_score}` | 同上 |
| POST | `/ingest` | `{doc_id, text, course, chapter, kp_id, kp_name, difficulty, source, version}` | `{doc_id, chunks, embedder}` |
| GET | `/knowledge_points` | `course`（可选，单课过滤） | `[knowledge_point…]`（**加性**：不传 course 返回全量、形状不变） |
| GET | `/knowledge_point_relations` | `course`（可选，只返回 src 属该课的边） | `{relations:[{src_kp_id,dst_kp_id,edge_type,course_id,weight,source}], count}` |
| POST | `/knowledge_point_relations` | `{src_kp_id, dst_kp_id, edge_type, weight?, source?, course_id?}` | `{src_kp_id,dst_kp_id,edge_type,created,ok}`（201 新建／200 重复忽略；非法 edge_type/缺字段 400） |
| GET | `/review/ranking` | `course`（可选）, `must_include`/`exclude`（逗号或重复参数） | B3 三层权重排序：`{items,excluded,prompts,scope,factor_weights,count}`，每项含 reason 四字段 |
| POST | `/review/quiz` | `{course?, must_include?, exclude?, scope?, context_id?, task_id?, cycle_id?, use_saved_intents?}`（scope=task/cycle；`context_id` 可直传，按 scope 推导 task_id/cycle_id；`use_saved_intents=true` 时必须有 context，否则 400 `missing_context`） | 同上 + `log_id` + `task_id`/`cycle_id`/`consumed_task_intents` + `degraded:false`；用户意愿 > 表现修正/门控 > 原五因子；每次写可解释日志；task 意愿出题后消费（2026-12-04 B3/B4 加，同日补 context_id 生命周期） |
| GET | `/review/logs` | `course`（可选）, `limit`（默认 50） | `{logs:[{id,course,scope,must_include,exclude,prompt_details,item_count,payload,created_at}], count}`（B4 可解释日志） |
| POST | `/review/intents` | `{kp_id, kind(must_include/exclude，兼容别名 must), scope(task/cycle), context_id(或 task_id/cycle_id，必填), course?, reason?}` | `{id,kp_id,kind,scope,ok}`（201；缺字段/非法 400；未知 kp 404；course 与 kp 不符 400 `course_mismatch`；撤销后再加重新激活） |
| GET | `/review/intents` | `course?`, `scope?`, `include_revoked?`, `context_id?` | `{intents:[…], count}`（默认不含已撤销；context_id 过滤生命周期） |
| POST | `/review/intents/revoke` | `{id}` | `{id,revoked:true,ok}`（200；无此活跃意愿 404） |
| GET | `/knowledge_graph/export` | `course`（必填，单课） | UC6 只读图谱 JSON：节点/边来自 `knowledge_point_relation`；**无写接口、不做图算法、不跨课程**（2026-12-04 `backend/graph.py`） |
| GET | `/scheduler/status` | — | `{active_engine, config, version:"FSRS-5", formula_source, parameter_source, engines:["legacy","fsrs"], degraded:false}`（B6；默认 legacy） |
| GET | `/scheduler/due` | `engine?`(legacy/fsrs，缺省=active), `limit?`(默认 100) | `{cards:[…], active_engine, count}` 到期队列**只读** |
| GET | `/scheduler/card` | `card_id`(必填), `engine?` | 单卡状态 `{card_id, algorithm, state, due_at, …}`；缺 card_id 400 |
| GET | `/scheduler/shadow` ／ `/scheduler/history` ／ `/scheduler/config_history` | `card_id?`, `limit?` | 双轨对照日志／复习事件留痕／引擎配置变更历史（`{logs|events|configs, count}`） |
| POST | `/scheduler/register` | `{card_id, due_at?}` | 201 `{ok, …}`；**双时间线建卡**（legacy+fsrs 各一张） |
| POST | `/scheduler/review` | `{card_id, rating(Again/Hard/Good/Easy=1/2/3/4，「遗忘/忘记」→Again), reviewed_at?, event_id?}` | `{legacy, fsrs, selected, event_id, duplicate}`；event_id 幂等：同载荷重放 `duplicate:true`，异载荷/时间倒退 400 |
| POST | `/scheduler/preview` | `{card?, rating, reviewed_at?}` | 双引擎预览 `{legacy, fsrs, read_only:true}`，**不写库** |
| POST | `/scheduler/engine` | `{engine(legacy/fsrs), reason?}` | `{active_engine, changed}`；只追加配置历史，**不改复习历史**，可一键回滚 legacy；非法 engine 400 |

> **调度路由兼容别名（2026-12-04）**：B6 并行开发产生两套等价入口，均调用同一 `scheduler.py`、均有集成测试（`test_scheduler_api.py` 21 用例 + `test_scheduler_http.py` 10 用例）。**规范命名空间＝`/scheduler/*`**（含 status 版本/来源信息与 preview 纯预览）；兼容别名＝`/review/{register,rate,due,card,mode,config,shadow,history,config/history}`（register↔register、rate↔review、mode↔engine、config↔status 的 config 部分；别名响应形状略异，见各自测试）。新接入一律用 `/scheduler/*`；别名保留不删（additive 约定），后续如需收敛须队长批准并同步改测试。

### 5.2 检索返回形状（v1 已实现 / v2 待加两字段）

```json
[
  {
    "title": "红黑树旋转",
    "meta": "课件 · 第 2 页 · 相似度 0.393",
    "hit": "第 5 条性质保证了最长路径不超过最短路径的两倍……",
    "tag": "红黑树旋转",
    "_score": 0.3933,
    "_doc_id": "cs_红黑树",
    "_page": 2,
    "_ord": 3
  }
]
```

| 字段 | 类型 | 必填 | 说明 | 谁用 |
|---|---|---|---|---|
| `title` | string | ✅ | 知识点名 / 章节名 / doc_id（按优先级取） | B 渲染 |
| `meta` | string | ✅ | `来源 · 第 N 页 · 相似度 x` —— **溯源就在这一句里** | B 渲染 |
| `hit` | string | ✅ | 命中片段（≤180 字） | B 渲染 |
| `tag` | string | ✅ | 知识点或章节 | B 渲染 |
| `_score` | number | ⭕ | 相似度 0–1 | 调试 |
| `_doc_id` / `_page` / `_ord` | — | ⭕ | 溯源三元组 | 调试 |
| `_corpus_fallback` | bool | ⭕ | 只在「corpus 过滤后为空、已退化全库」时出现 | 调试 |

### 5.3 v2 新增（答复 B 的 F3，W4 落地）

| 新字段 | 类型 | 说明 |
|---|---|---|
| **`score`** | number 0–1 | `_score` 正式化（去掉下划线前缀） |
| **`match`** | string | 命中依据：命中的 chunk 片段（可与 `hit` 相同，语义上是「为什么匹配」） |

> **对 B 的承诺**：两个都是**新增字段**，`title/meta/hit/tag` 不动 → **B 的渲染代码不受影响**（与 B 的 F3 判断一致）。

### 5.4 入参形状 v2（答复 B 的 F1，W3 落地）

**v2 形状（W3 起）**

```json
{ "ref": "file:///.../rec1.m4a", "mime": "audio/mp4", "meta": { "dur": 421 } }
```

**v1 形状（现版本，传字符串）—— v2 必须继续接受，内部转成下面这样**

```json
{ "ref": "录音A", "mime": "", "meta": { "legacy": true } }
```

---
## 六、与 `demo/js/adapters.js` 五个 Mock 的兼容性（手册 3.3 ④ / 验收第 4 项）

| # | Mock | 入参（不变） | 返回（不变） | v1 契约新增 | 是否破坏 B 的渲染 |
|---|---|---|---|---|---|
| 1 | `MockASR.transcribe` | `(audioRef, fallbackText, fallbackConf)` | `{text, confidence, source, engine, latencyMs}` | 入参 v2 对象（**字符串仍接受**）；加 `degraded` / `reason` | ❌ 不破坏（新增字段） |
| 2 | `MockOCR.recognize` | `(imageRef, fallbackText, fallbackConf)` | 同上 | 同上 | ❌ |
| 3 | `MockLLM.structure` | `(segments, noteTemplate)` | `{title, sections[{h, points[], src}], segmentCount, engine}` | **`sections[].src` 必须保留**（溯源）；`src` 由编排层从 `chunk.doc_id + page` 拼装，**不让模型生成** | ❌ |
| 4 | `MockRAG.search` | `(query, corpus)` | `[{title, meta, hit, tag}]` | 加 `score` / `match`；无命中**返回空数组**（阈值 0.15） | ❌ |
| 5 | `MockCrossDevice.handoff` | `(taskState)` | `{ok, via, task, timestamp}` | **`ok` 必须被读**；W9 再升级 `taskState` | ⚠️ **要改 1 行**：`doHandoff()` 加 `if(!res.ok)` |

> **与 `A-W1-1` 的口径一致**：5 个调用点签名不改；但**降级渲染要加约 10 行**（每处读 `degraded` / `ok` 1–2 行）。
> 「界面代码一行不改」宜理解为**调用点不改**（不是否定 B，是把口径精确化）。

---

## 七、低置信度处理（写进契约，不是口头约定）

| 环节 | 阈值 | 行为 |
|---|---|---|
| ASR / OCR 识别 | `confidence < 0.8` | UI 标黄 + 提示人工核对；**改后文本才进 `chunk.text`** |
| 段级置信度 | 该段**所有行置信度的最小值** | 取 min，宁可多标（不用平均值，避免一行烂全段绿） |
| 检索 | `score < 0.15` | 视为未命中，**返回空数组**（让前端「没找到就回退」真正触发） |
| 结构化输出 | JSON 解析失败 | 走 `degraded: true, reason: 'PARSE'`，不抛异常 |

---

## 八、待定夺（不属本文档，但要标出来）

| 项 | 谁定 | 何时 / 状态 |
|---|---|---|
| 出题权重公式的数值（0.4/0.2/0.2/0.15/0.05） | 队长 | **✅ S5 定案：v1 冻结基线**（数值勿改＝基线冻结+变更留痕；两新因子做修正/门控层，ADR-003） |
| `related_courses` 是否要单独建表 | A | **✅ S5 定案：建 `knowledge_point_relation` 关系表**（prerequisite/related/shared），`related_courses` 降派生缓存标 deprecated（ADR-001，见 §十） |
| 是否引入 FSRS 做复习调度 | 队长 | **✅ S5 定案：FSRS**（默认参数/shadow/遗忘映射 Again，只管何时复习，ADR-002） |

---

## 九、一句话

**三对象 + 六标签 + 知识点关联 + 溯源三元组（doc_id/page/ord）+ 低置信标黄，就是 v1 契约的全部。**
**代码已在 `backend/schema.sql` 落地，字段与本文逐字一致；5 个 Mock 的入参/返回形状不变，B 的界面只需要加约 10 行降级渲染。**

---

## 十、S5 拍板增补（2026-12-03）：`knowledge_point_relation` 关系表（A+ 轻量图谱）

> 决议 3 / ADR-001：知识点关联采用「**轻量关系表为事实源、图谱为视图**」。v1 不建图数据库；`related_courses` 降派生缓存标 deprecated。以下为**草案 DDL 与契约要点**，完整字段/API 由 A 本周定稿并同步 `backend/schema.sql`（代码是契约的实现）。
>
> **✅ 已实现（2026-12-04，R1 落库）**：`backend/schema.sql` 建 `knowledge_point_relation` 表 + `idx_kpr_src/dst`；`store.py` 加 `_backfill_relations`（旧 `prereq` 幂等迁 prerequisite 边，仅单课内）/`add_relation`/`list_relations(course)`/`relations_for_course`；`server.py` 加 GET/POST `/knowledge_point_relations` + `/knowledge_points?course=` 加性过滤 + 数据结构单课种子（prerequisite/related，shared 仅预留）；`backend/tests/test_relations.py` 17 用例，全套 82 单测绿。

### 10.1 关系表草案 DDL

```sql
CREATE TABLE IF NOT EXISTS knowledge_point_relation (
  id          INTEGER PRIMARY KEY AUTOINCREMENT,
  src_kp_id   TEXT NOT NULL,              -- 起点知识点 → knowledge_point.id
  dst_kp_id   TEXT NOT NULL,              -- 终点知识点
  edge_type   TEXT NOT NULL CHECK (edge_type IN ('prerequisite','related','shared')),
  course_id   TEXT,                       -- shared 边跨课程时标注目标课程；其余可空
  weight      REAL DEFAULT 1.0,           -- 边强度（可选，供串通修正用）
  created_at  TEXT DEFAULT (datetime('now','localtime')),
  UNIQUE (src_kp_id, dst_kp_id, edge_type)
);
CREATE INDEX IF NOT EXISTS idx_kpr_src ON knowledge_point_relation(src_kp_id, edge_type);
CREATE INDEX IF NOT EXISTS idx_kpr_dst ON knowledge_point_relation(dst_kp_id, edge_type);
```

- **三类语义边**：`prerequisite`（前置，src 是 dst 的前置）/ `related`（关联）/ `shared`（跨课程共享/复用）。
- **先修校验**（课程第二步）：查 `prerequisite` 边判断前置掌握度。
- **串通因子**（ADR-003 修正层）：沿 `prerequisite`/`related` 边做**规则计算**，不做多跳图算法。
- **公共图谱（v0.7）**：由关系表生成**只读视图/导出**，不单独建图存储。
- **迁移**：`knowledge_point.prereq`（逗号分隔）与 `related_courses` 逐步迁为关系表行；旧字段保留为派生缓存（deprecated），读路径优先关系表。

### 10.2 出题意愿字段（决议 9 / ADR-003 意愿层）

出题任务意愿覆盖结构（✅**已实现 2026-12-04 B4**：`backend/schema.sql` `review_intent` 表 + `store.py` `add_intent`/`list_intents`/`revoke_intent`/`active_intents`；`review_log` 表留痕每次出题决策）：

| 字段 | 类型 | 说明 |
|---|---|---|
| `must_include` | JSON array of kp_id | 必出白名单（知识点级） |
| `exclude` | JSON array of kp_id | 排除黑名单（知识点级） |
| `scope` | string | `task`（本次一次性，默认）/ `cycle`（复习周期偏好） |
| `revoked_at` | string/null | 撤销时间戳；非空即失效（软删除可追溯；撤销后再加重新激活） |

> 持久化唯一约束 `UNIQUE(kp_id, kind, scope)`；`active_intents(course)` 合并未撤销 task+cycle 意愿注入引擎，冲突时**排除优先于持久必出**。可解释日志 `review_log.prompt_details`＝`[{type,kp_id,message}]`，type∈`prereq_weak`/`must_low_weight`/`exclude_high_freq`；`payload` 存 items reason 四字段快照。

### 10.3 出题 reason 输出结构（每题四字段）

`base_score_breakdown`（五因子各贡献）/ `adjustment_reason`（修正原因）/ `user_override_reason`（用户指定/排除）/ `cold_start_flags`（如 `heat_cold_start`）。详见规格 §4.4 与 ADR-003。

### 10.4 升级触发条件（写入 ADR-001，出现任一即重评图存储）

① 跨课程复用关系 >50 条且查询复杂；② 公共图谱需多跳路径/中心度/社区发现；③ 串通因子需实时多跳且关系表性能不达标；④ 可视化需在线交互式图查询而非离线投影。
