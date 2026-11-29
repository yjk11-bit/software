package cn.csu.studyflow.bridge

/**
 * 能力桥接层 · 数据形状（与 demo/js/adapters.js 的五个 Mock 严格对齐）
 *
 * 约束：
 * - 置信度统一为 0..1 的 Float，非有限/非数值归 0.5（落标黄区），UI 可直接判断 <0.8f。
 * - LLM 结构化结果的每个 section 必须保留 src（溯源铁律②：AI 结论可回溯到 chunk）。
 * - 检索无命中时返回空数组，不伪造结果；网络/解析失败标记 degraded 而不是静默空。
 * - 权重公式（错题 0.4 等）是「待商量草案·数值勿改」，本层不实现任何权重计算。
 */

/** 分段：来自语音/拍照/手写/文字的单一输入片段 */
data class RecognizedSegment(
    val text: String,
    val confidence: Float,
    val source: String,
    val kind: String = "text", // text / photo / handwriting / audio
    val degraded: Boolean = false,
)

/** 结构化笔记模板：title + 若干 section 定义 */
data class NoteTemplate(
    val title: String,
    val sections: List<StructureSection>,
)

/** 结构化章节：src 保留原文引用，供「溯源」交互使用 */
data class StructureSection(
    val h: String,
    val points: List<String>,
    val src: String? = null,
)

data class StructureResult(
    val title: String,
    val sections: List<StructureSection>,
    val segmentCount: Int,
    val engine: String,
    val degraded: Boolean = false,
)

/**
 * 检索命中：兼容契约的 title/meta/hit/tag/_score/_doc_id/_page/_ord
 * 与后端实际返回的 score/doc_id/page/ord 两种拼写（解析时都读）。
 */
data class SearchHit(
    val title: String,
    val meta: String,
    val hit: String,
    val tag: String,
    val score: Float = 0f,
    val docId: String? = null,
    val page: Int? = null,
    val ord: Int? = null,
    val confidence: Float = 0.5f,
    val degraded: Boolean = false,
)

/** 跨设备接续结果：必须由用户显式确认触发，不自动同步 */
data class HandoffResult(
    val ok: Boolean,
    val via: String,
    val task: String,
    val timestamp: Long,
    val degraded: Boolean = false,
)

/** 置信度归一化：非有限值 → 0.5（标黄），与 MockRAG/normalizeConf 一致 */
fun normalizeConfidence(value: Float): Float =
    if (value.isFinite()) value.coerceIn(0f, 1f) else 0.5f

/** 置信度是否落在低置信（标黄可修正）区 */
fun isLowConfidence(confidence: Float): Boolean = normalizeConfidence(confidence) < 0.8f
