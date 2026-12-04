package cn.csu.studyflow.bridge

/**
 * 能力桥接层 · 五个接口（形状严格对齐 demo/js/adapters.js 的五个 Mock）
 *
 * W4（本轮 S4–S5）：只定义接口 + Mock/局域网壳实现，UI 通过 [StudyFlowBridge] 聚合口调用。
 * W3/W9 技术 Spike 后逐个把 Mock 换成真实实现（端侧/云端 ASR、OCR 专用模型、
 * 大模型 API、向量库、OPPO 互联），UI 层不变。
 *
 * 真约束：
 * - ASR 真实通道后置：本轮 [asr] 只提供 stub 实现（返回 fallback，engine 标 mock/stub）。
 * - 视频、关联课程、权重引擎均不在本层范围。
 * - 内核（采集/结构化理解/知识关联/错题验证/跨设备接续）通过本桥在移动端壳内可达。
 */
interface StudyFlowBridge {
    val asr: AsrAdapter
    val ocr: OcrAdapter
    val llm: LlmAdapter
    val rag: RagAdapter
    val crossDevice: CrossDeviceAdapter

    /** B7 独立扩展点：默认不可用，既有实现无需新增成员或伪装支持复习。 */
    fun reviewBridge(): ReviewBridge = UnavailableReviewBridge
}

/** 原生期末复习适配器；网络、HTTP、JSON 错误不以 Mock 数据顶替。 */
interface ReviewBridge {
    val mode: ReviewBridgeMode get() = ReviewBridgeMode.REAL
    suspend fun knowledgePoints(course: String): ReviewResult<List<ReviewKnowledgePoint>>
    suspend fun quiz(request: ReviewQuizRequest): ReviewResult<ReviewQuiz>
    suspend fun intents(course: String, scope: String, contextId: String): ReviewResult<List<ReviewIntent>>
    suspend fun saveIntent(draft: ReviewIntentDraft): ReviewResult<ReviewIntent>
    suspend fun revokeIntent(id: String): ReviewResult<Unit>
    suspend fun exportGraph(course: String): ReviewResult<ReviewGraphExport>
}

/** 旧 Bridge 的默认行为：明确不可用，不返回伪造样本。 */
object UnavailableReviewBridge : ReviewBridge {
    override val mode: ReviewBridgeMode = ReviewBridgeMode.UNAVAILABLE
    private fun unavailable(): ReviewResult.NetworkError =
        ReviewResult.NetworkError("当前能力桥未提供期末复习适配器")
    override suspend fun knowledgePoints(course: String) = unavailable()
    override suspend fun quiz(request: ReviewQuizRequest) = unavailable()
    override suspend fun intents(course: String, scope: String, contextId: String) = unavailable()
    override suspend fun saveIntent(draft: ReviewIntentDraft) = unavailable()
    override suspend fun revokeIntent(id: String) = unavailable()
    override suspend fun exportGraph(course: String) = unavailable()
}

/** ① 语音 → 文字（后置：本轮仅 stub，不接真实 ASR） */
interface AsrAdapter {
    /**
     * @param audioRef 音频引用（本地路径/流式句柄）
     * @param fallbackText 无可识别结果时的回退文字
     * @param fallbackConf 回退置信度（非数值归一化 0.5）
     */
    suspend fun transcribe(audioRef: String, fallbackText: String, fallbackConf: Float): RecognizedSegment
}

/** ② 图像 / 手写 → 文字（拍照/手写采集入口使用） */
interface OcrAdapter {
    /** @param imageRef 图片/手写位图引用；低置信结果必须回 UI 供人工修正 */
    suspend fun recognize(imageRef: String, fallbackText: String, fallbackConf: Float): RecognizedSegment
}

/** ③ 多模态片段 → 结构化笔记（必须保留每段 src 供溯源） */
interface LlmAdapter {
    suspend fun structure(segments: List<RecognizedSegment>, noteTemplate: NoteTemplate): StructureResult
}

/** ④ 个人知识库检索（无命中返回空数组；不伪造数据） */
interface RagAdapter {
    suspend fun search(query: String, corpus: String?): List<SearchHit>
}

/** ⑤ 跨设备任务接续（显式确认才触发，不自动同步） */
interface CrossDeviceAdapter {
    suspend fun handoff(taskState: String): HandoffResult
}
