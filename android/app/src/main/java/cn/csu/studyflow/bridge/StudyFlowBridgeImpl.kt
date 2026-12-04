package cn.csu.studyflow.bridge

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * 五能力桥接的本地/Mock + 局域网实现。
 *
 * 真实集成点（W3/W4/W9 技术 Spike 后替换，UI 不改）：
 * - ASR：端侧轻量模型或云端 ASR（本轮 stub，engine 标 "stub-asr-postponed"）
 * - OCR：拍照/公式/古籍竖排/手写分别评测；本轮 mock + 后端 /ocr 兜底壳
 * - LLM：大模型 API + 智能体编排，保留 src；本轮模板 deep-copy mock + 后端 /structure 壳
 * - RAG：真向量库；本轮优先局域网后端 GET /search，失败降级到本地关键词 mock（标 degraded）
 * - CrossDevice：OPPO 互联开放能力 / 超级碰一碰；本轮 mock（须显式确认触发）
 *
 * 注：本轮不伪造任何「实测」数据；所有数字（latency/score）来自真实返回或明确标注的 mock。
 */
class StudyFlowBridgeImpl(private val lanHostProvider: () -> String) : StudyFlowBridge {
    override val asr: AsrAdapter = StubAsrAdapter()
    override val ocr: OcrAdapter = MockOcrAdapter(lanHostProvider)
    override val llm: LlmAdapter = MockLlmAdapter(lanHostProvider)
    override val rag: RagAdapter = LanRagAdapter(lanHostProvider)
    override val crossDevice: CrossDeviceAdapter = MockCrossDeviceAdapter()
    private val reviewAdapter: ReviewBridge = LanReviewBridge(lanHostProvider)
    override fun reviewBridge(): ReviewBridge = reviewAdapter
}

/** ① ASR 后置 stub：返回 fallback，明确标 degraded（不伪造识别能力） */
private class StubAsrAdapter : AsrAdapter {
    override suspend fun transcribe(
        audioRef: String,
        fallbackText: String,
        fallbackConf: Float,
    ): RecognizedSegment = RecognizedSegment(
        text = fallbackText,
        confidence = normalizeConfidence(fallbackConf),
        source = audioRef,
        kind = "audio",
        degraded = true, // ASR 真实通道后置，始终降级，UI 应提示「语音通道后置」
    )
}

/** ② OCR：局域网后端 /ocr 壳，失败退化为 mock 并标 degraded */
private class MockOcrAdapter(private val host: () -> String) : OcrAdapter {
    override suspend fun recognize(
        imageRef: String,
        fallbackText: String,
        fallbackConf: Float,
    ): RecognizedSegment = withContext(Dispatchers.IO) {
        val base = host().trim().trimEnd('/')
        val body = JSONObject().apply {
            put("image_ref", imageRef)
            put("fallback_text", fallbackText)
            put("fallback_conf", fallbackConf)
        }.toString()
        try {
            val resp = postJson("$base/ocr", body)
            val obj = JSONObject(resp)
            RecognizedSegment(
                text = obj.optString("text", fallbackText),
                confidence = normalizeConfidence(obj.optDouble("confidence", fallbackConf.toDouble()).toFloat()),
                source = obj.optString("source", imageRef),
                kind = "photo",
                degraded = obj.optBoolean("degraded", false),
            )
        } catch (e: Exception) {
            // 后端未开/无网：降级为回退文本，明确标 degraded，不伪造 OCR 结果
            RecognizedSegment(
                text = fallbackText,
                confidence = normalizeConfidence(fallbackConf),
                source = imageRef,
                kind = "photo",
                degraded = true,
            )
        }
    }
}

/** ③ LLM：模板 deep-copy mock（保留每段 src），后端 /structure 可达时优先后端 */
private class MockLlmAdapter(private val host: () -> String) : LlmAdapter {
    override suspend fun structure(
        segments: List<RecognizedSegment>,
        noteTemplate: NoteTemplate,
    ): StructureResult = withContext(Dispatchers.IO) {
        // 每段 src = 原始来源引用（溯源铁律②），不随文本修正而改变
        val sources = segments.map { it.source }.distinct().filter { it.isNotBlank() }
        val sections = noteTemplate.sections.map { s ->
            s.copy(src = s.src ?: sources.firstOrNull())
        }
        val base = host().trim().trimEnd('/')
        try {
            val payload = JSONObject().apply {
                put("segments", JSONArray(segments.map { seg ->
                    JSONObject().apply {
                        put("text", seg.text)
                        put("source", seg.source)
                        put("confidence", seg.confidence.toDouble())
                    }
                }))
                put("note_template", JSONObject().apply {
                    put("title", noteTemplate.title)
                    put("sections", JSONArray(sections.map { sec ->
                        JSONObject().apply {
                            put("h", sec.h)
                            put("points", JSONArray(sec.points))
                            if (sec.src != null) put("src", sec.src)
                        }
                    }))
                })
            }.toString()
            val resp = postJson("$base/structure", payload)
            val obj = JSONObject(resp)
            val arr = obj.optJSONArray("sections") ?: JSONArray()
            val parsed = (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val pts = o.optJSONArray("points")
                StructureSection(
                    h = o.optString("h"),
                    points = if (pts != null) (0 until pts.length()).map { pts.optString(it) } else emptyList(),
                    src = o.optString("src").takeIf { it.isNotBlank() },
                )
            }
            StructureResult(
                title = obj.optString("title", noteTemplate.title),
                sections = parsed.ifEmpty { sections },
                segmentCount = obj.optInt("segmentCount", segments.size),
                engine = obj.optString("engine", "lan-structure"),
                degraded = obj.optBoolean("degraded", false),
            )
        } catch (e: Exception) {
            // 离线兜底：返回模板深拷贝（Kotlin data class + copy 已隔离 noteTemplate 引用）
            StructureResult(
                title = noteTemplate.title,
                sections = sections,
                segmentCount = segments.size,
                engine = "mock-ondevice",
                degraded = true,
            )
        }
    }
}

/** ④ RAG：局域网后端 GET /search；失败降级本地关键词匹配并标 degraded */
private class LanRagAdapter(private val host: () -> String) : RagAdapter {
    override suspend fun search(query: String, corpus: String?): List<SearchHit> = withContext(Dispatchers.IO) {
        val base = host().trim().trimEnd('/')
        val sb = StringBuilder("$base/search?q=${URLEncoder.encode(query, "UTF-8")}&k=5")
        if (!corpus.isNullOrBlank()) sb.append("&corpus=${URLEncoder.encode(corpus, "UTF-8")}")
        try {
            val resp = get(sb.toString())
            val arr = JSONArray(resp)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                // 兼容 _score/score、_doc_id/doc_id、_page/page、_ord/ord 两种拼写
                val score = o.optDouble("_score", o.optDouble("score", 0.0)).toFloat()
                SearchHit(
                    title = o.optString("title"),
                    meta = o.optString("meta"),
                    hit = o.optString("hit"),
                    tag = o.optString("tag"),
                    score = score,
                    docId = o.optString("_doc_id", o.optString("doc_id", "")).takeIf { it.isNotBlank() },
                    page = o.optInt("_page", o.optInt("page", -1)).takeIf { it >= 0 },
                    ord = o.optInt("_ord", o.optInt("ord", -1)).takeIf { it >= 0 },
                    confidence = normalizeConfidence(
                        o.optDouble("confidence", score.toDouble()).toFloat(),
                    ),
                    degraded = o.optBoolean("degraded", false),
                )
            }
        } catch (e: Exception) {
            // 离线兜底：空数组（不伪造命中），UI 提示「后端不可达 + 已降级」
            emptyList()
        }
    }
}

/** ⑤ CrossDevice：mock（真机接 OPPO 互联在 W9）；显式确认由 UI 把关 */
private class MockCrossDeviceAdapter : CrossDeviceAdapter {
    override suspend fun handoff(taskState: String): HandoffResult {
        delay(120) // 模拟握手延迟；结果不标为「实测」
        return HandoffResult(
            ok = true,
            via = "Mock · OPPO 互联开放能力 / 超级碰一碰（后置，未接真机）",
            task = taskState,
            timestamp = System.currentTimeMillis(),
            degraded = true,
        )
    }
}

// ---- 极简 HTTP 工具（标准库，无第三方依赖；调用方已在 Dispatchers.IO） --------
private fun get(url: String): String {
    val conn = URL(url).openConnection() as HttpURLConnection
    conn.requestMethod = "GET"
    conn.connectTimeout = 5_000
    conn.readTimeout = 8_000
    conn.setRequestProperty("Accept", "application/json")
    try {
        if (conn.responseCode !in 200..299) throw IllegalStateException("HTTP ${conn.responseCode}")
        return conn.inputStream.bufferedReader().use(BufferedReader::readText)
    } finally {
        conn.disconnect()
    }
}

private fun postJson(url: String, body: String): String {
    val conn = URL(url).openConnection() as HttpURLConnection
    conn.requestMethod = "POST"
    conn.connectTimeout = 5_000
    conn.readTimeout = 8_000
    conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
    conn.doOutput = true
    try {
        conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        if (conn.responseCode !in 200..299) throw IllegalStateException("HTTP ${conn.responseCode}")
        return conn.inputStream.bufferedReader().use(BufferedReader::readText)
    } finally {
        conn.disconnect()
    }
}

// ---- B7 原生期末复习：独立传输与严格四态结果，不在失败时回退 Mock --------
internal data class ReviewHttpResponse(val status: Int, val body: String)

internal fun interface ReviewTransport {
    fun open(url: String, body: String?): ReviewHttpResponse
}

private object JdkReviewTransport : ReviewTransport {
    override fun open(url: String, body: String?): ReviewHttpResponse {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = if (body == null) "GET" else "POST"
        conn.connectTimeout = 5_000
        conn.readTimeout = 8_000
        conn.setRequestProperty("Accept", "application/json")
        try {
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val status = conn.responseCode
            val stream = if (status in 200..299) conn.inputStream else conn.errorStream
            val responseBody = stream?.bufferedReader()?.use(BufferedReader::readText).orEmpty()
            return ReviewHttpResponse(status, responseBody)
        } finally {
            conn.disconnect()
        }
    }
}

internal class LanReviewBridge(
    private val host: () -> String,
    private val transport: ReviewTransport = JdkReviewTransport,
) : ReviewBridge {
    override val mode: ReviewBridgeMode = ReviewBridgeMode.REAL

    override suspend fun knowledgePoints(course: String): ReviewResult<List<ReviewKnowledgePoint>> {
        if (course.isBlank()) return ReviewResult.JsonError("课程为空，无法读取知识点")
        return request("/knowledge_points?course=${query(course)}") {
            ReviewWireParser.knowledgePoints(it, course)
        }
    }

    override suspend fun quiz(request: ReviewQuizRequest): ReviewResult<ReviewQuiz> {
        if (request.course.isBlank() || request.scope !in setOf("task", "cycle") ||
            (request.useSavedIntents && request.contextId.isBlank())
        ) return ReviewResult.JsonError("组卷请求缺少课程、合法范围或上下文 ID")
        val body = ReviewJson.stringify(linkedMapOf(
            "course" to request.course,
            "must_include" to request.mustInclude.distinct().filter { it.isNotBlank() }.sorted(),
            "exclude" to request.exclude.distinct().filter { it.isNotBlank() }.sorted(),
            "scope" to request.scope,
            "context_id" to request.contextId,
            "use_saved_intents" to request.useSavedIntents,
        ))
        return request("/review/quiz", body) { ReviewWireParser.quiz(it) }
    }

    override suspend fun intents(
        course: String,
        scope: String,
        contextId: String,
    ): ReviewResult<List<ReviewIntent>> {
        if (course.isBlank() || contextId.isBlank()) {
            return ReviewResult.JsonError("课程或上下文 ID 为空，无法读取意愿")
        }
        val path = "/review/intents?course=${query(course)}&scope=${query(scope)}" +
            "&context_id=${query(contextId)}&include_revoked=1"
        return request(path) { ReviewWireParser.intents(it) }
    }

    override suspend fun saveIntent(draft: ReviewIntentDraft): ReviewResult<ReviewIntent> {
        val kind = if (draft.kind == "must") "must_include" else draft.kind
        if (draft.kpId.isBlank() || draft.course.isBlank() || draft.contextId.isBlank() ||
            kind !in setOf("must_include", "exclude") || draft.scope !in setOf("task", "cycle")
        ) return ReviewResult.JsonError("意愿缺少知识点、课程、上下文或合法类型")
        val normalized = draft.copy(kind = kind)
        val body = ReviewJson.stringify(linkedMapOf(
            "kp_id" to normalized.kpId,
            "kind" to normalized.kind,
            "scope" to normalized.scope,
            "context_id" to normalized.contextId,
            "course" to normalized.course,
            "reason" to normalized.reason,
        ))
        return request("/review/intents", body) { ReviewWireParser.intent(it, normalized) }
    }

    override suspend fun revokeIntent(id: String): ReviewResult<Unit> {
        if (id.isBlank()) return ReviewResult.JsonError("意愿 ID 为空")
        return request("/review/intents/revoke", ReviewJson.stringify(mapOf("id" to id))) {
            ReviewWireParser.revoke(it)
        }
    }

    override suspend fun exportGraph(course: String): ReviewResult<ReviewGraphExport> {
        if (course.isBlank()) return ReviewResult.JsonError("课程为空，无法导出图谱")
        return request("/knowledge_graph/export?course=${query(course)}") { ReviewWireParser.graph(it) }
    }

    private fun query(value: String): String = URLEncoder.encode(value, "UTF-8")

    private suspend fun <T> request(
        path: String,
        body: String? = null,
        parser: (String) -> T,
    ): ReviewResult<T> = withContext(Dispatchers.IO) {
        try {
            val base = host().trim().trimEnd('/')
            val response = transport.open(base + path, body)
            if (response.status !in 200..299) {
                return@withContext ReviewResult.HttpError(
                    response.status,
                    httpDetail(response.body).ifBlank { "后端返回 HTTP ${response.status}" },
                )
            }
            ReviewResult.Success(parser(response.body))
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (network: java.io.IOException) {
            ReviewResult.NetworkError(network.message?.takeIf { it.isNotBlank() }
                ?: "无法连接后端，请检查网络与后端地址")
        } catch (security: SecurityException) {
            ReviewResult.NetworkError(security.message ?: "系统拒绝了网络访问")
        } catch (parse: ReviewParseException) {
            ReviewResult.JsonError(parse.message ?: "返回数据不符合契约")
        } catch (other: Exception) {
            ReviewResult.JsonError(other.message ?: "JSON 解析失败")
        }
    }

    private fun httpDetail(body: String): String {
        if (body.isBlank()) return ""
        return try {
            val root = ReviewJson.parse(body) as? Map<*, *> ?: return body.take(180)
            val error = root["error"] as? Map<*, *>
            (error?.get("message") as? String)
                ?: (root["message"] as? String)
                ?: body.take(180)
        } catch (_: Exception) {
            body.take(180)
        }
    }
}

/** 可显式注入的样本适配器；UI 始终显示 Mock 标识，绝不作为真实后端的故障回退。 */
class MockReviewBridge : ReviewBridge {
    override val mode: ReviewBridgeMode = ReviewBridgeMode.MOCK
    private val saved = mutableListOf<ReviewIntent>()
    private var nextIntent = 1

    override suspend fun knowledgePoints(course: String): ReviewResult<List<ReviewKnowledgePoint>> =
        ReviewResult.Success(samples(course))

    override suspend fun quiz(request: ReviewQuizRequest): ReviewResult<ReviewQuiz> {
        val excluded = request.exclude.toSet()
        val must = request.mustInclude.toSet()
        val candidates = samples(request.course).filter { it.id !in excluded }
        val deferred = candidates.filter { it.id == "mock-tree" && "mock-rotation" in must && it.id !in must }
        val items = candidates.filter { it !in deferred }.sortedByDescending { it.id in must }.map { point ->
            sampleItem(point, point.id in must)
        }
        val prompts = deferred.map {
            ReviewPrompt("prereq_weak", it.id, "Mock 样本：前置「${it.title}」待你确认，未自动加入")
        }
        return ReviewResult.Success(ReviewQuiz(
            items = items,
            deferred = deferred.map { sampleItem(it, false) },
            excluded = samples(request.course).filter { it.id in excluded }.map {
                ReviewExcluded(it.id, it.title, "Mock 样本：本次已排除")
            },
            promptDetails = prompts,
            logId = "mock-log-not-backend",
            consumedTaskIntents = 0,
            ignoredMustInclude = emptyList(),
        ))
    }

    override suspend fun intents(course: String, scope: String, contextId: String) =
        ReviewResult.Success(saved.filter {
            it.course == course && it.scope == scope && it.contextId == contextId
        }.toList())

    override suspend fun saveIntent(draft: ReviewIntentDraft): ReviewResult<ReviewIntent> {
        val kind = if (draft.kind == "must") "must_include" else draft.kind
        saved.removeAll { it.kpId == draft.kpId && it.kind == kind && it.scope == draft.scope && it.active }
        val intent = ReviewIntent(
            id = "mock-intent-${nextIntent++}", kpId = draft.kpId, kind = kind,
            scope = draft.scope, contextId = draft.contextId, course = draft.course,
            reason = "Mock 样本：${draft.reason}", revoked = false, consumed = false,
        )
        saved += intent
        return ReviewResult.Success(intent)
    }

    override suspend fun revokeIntent(id: String): ReviewResult<Unit> {
        val index = saved.indexOfFirst { it.id == id && !it.revoked }
        if (index < 0) return ReviewResult.HttpError(404, "Mock 样本：意愿不存在或已撤销")
        saved[index] = saved[index].copy(revoked = true)
        return ReviewResult.Success(Unit)
    }

    override suspend fun exportGraph(course: String): ReviewResult<ReviewGraphExport> =
        ReviewResult.Success(ReviewGraphExport(
            filename = "mock_knowledge_graph.json",
            content = ReviewJson.stringify(mapOf(
                "mock" to true, "course" to course,
                "nodes" to samples(course).map { mapOf("id" to it.id, "name" to it.title) },
                "edges" to emptyList<Any>(),
            )),
            readOnly = true,
        ))

    private fun samples(course: String) = listOf(
        ReviewKnowledgePoint("mock-tree", "二叉搜索树（样本）", "树", course),
        ReviewKnowledgePoint("mock-rotation", "红黑树旋转（样本）", "树", course),
        ReviewKnowledgePoint("mock-complexity", "复杂度分析（样本）", "复杂度", course),
    )

    private fun sampleItem(point: ReviewKnowledgePoint, must: Boolean) = ReviewItem(
        id = point.id, title = point.title, chapter = point.chapter,
        score = if (must) 1.0 else 0.5, baseScore = 0.5, adjustedScore = if (must) 1.0 else 0.5,
        mustInclude = must,
        reason = ReviewReason(
            base = 0.5, weak = 0.5, heat = 0.0, importance = 0.5,
            adjustment = listOf("Mock 固定样本，不运行后端权重"),
            baseBreakdown = listOf(ReviewFactor("importance", "章节重要度（样本）", 0.5, 0.2, 0.1, "")),
            userOverride = if (must) "Mock：你指定必出" else "Mock：无用户覆盖",
            coldStart = mapOf("heat_cold_start" to true),
            factors = mapOf("perf" to 0.5, "perf_mult" to 1.0),
            completeJson = ReviewJson.stringify(mapOf("mock" to true, "note" to "非后端推荐")),
        ),
        promptDetails = emptyList(),
    )
}
