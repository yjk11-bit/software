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
