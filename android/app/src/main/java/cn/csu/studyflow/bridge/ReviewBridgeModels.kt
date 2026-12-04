package cn.csu.studyflow.bridge

/** B7 期末复习的独立模型。只承载契约与纯逻辑，不实现权重、计划或 FSRS。 */
enum class ReviewBridgeMode { REAL, MOCK, UNAVAILABLE }

sealed interface ReviewResult<out T> {
    data class Success<T>(val value: T) : ReviewResult<T>
    data class NetworkError(val message: String) : ReviewResult<Nothing>
    data class HttpError(val status: Int, val message: String) : ReviewResult<Nothing>
    data class JsonError(val message: String) : ReviewResult<Nothing>
}

data class ReviewKnowledgePoint(
    val id: String,
    val title: String,
    val chapter: String,
    val course: String,
)

data class ReviewFactor(
    val key: String,
    val label: String,
    val value: Double?,
    val weight: Double?,
    val contribution: Double?,
    val note: String,
)

data class ReviewReason(
    val base: Double?,
    val weak: Double?,
    val heat: Double?,
    val importance: Double?,
    val adjustment: List<String>,
    val baseBreakdown: List<ReviewFactor>,
    val userOverride: String,
    val coldStart: Map<String, Boolean>,
    val factors: Map<String, Double>,
    /** 原始 reason 与后端四个解释字段的合并且未删减的 JSON。 */
    val completeJson: String,
)

data class ReviewPrompt(
    val type: String,
    val kpId: String,
    val message: String,
)

data class ReviewItem(
    val id: String,
    val title: String,
    val chapter: String,
    val score: Double?,
    val baseScore: Double?,
    val adjustedScore: Double?,
    val mustInclude: Boolean,
    val reason: ReviewReason,
    val promptDetails: List<ReviewPrompt>,
)

data class ReviewExcluded(
    val kpId: String,
    val title: String,
    val reason: String,
)

data class ReviewQuiz(
    val items: List<ReviewItem>,
    val deferred: List<ReviewItem>,
    val excluded: List<ReviewExcluded>,
    val promptDetails: List<ReviewPrompt>,
    val logId: String,
    val consumedTaskIntents: Int,
    val ignoredMustInclude: List<String>,
)

data class ReviewQuizRequest(
    val course: String,
    val mustInclude: List<String>,
    val exclude: List<String>,
    val scope: String,
    val contextId: String,
    val useSavedIntents: Boolean,
)

data class ReviewIntentDraft(
    val kpId: String,
    val kind: String,
    val scope: String,
    val contextId: String,
    val course: String,
    val reason: String,
)

data class ReviewIntent(
    val id: String,
    val kpId: String,
    val kind: String,
    val scope: String,
    val contextId: String,
    val course: String,
    val reason: String,
    val revoked: Boolean,
    val consumed: Boolean,
) {
    val active: Boolean get() = !revoked && !consumed
}

data class ReviewGraphExport(
    val filename: String,
    val content: String,
    val readOnly: Boolean,
)

/** 整章必出在本地展开成知识点 ID；调用方同时从排除集合移除这些 ID，避免冲突。 */
fun chapterMustIds(points: List<ReviewKnowledgePoint>, chapter: String): List<String> =
    points.filter { it.chapter == chapter }.map { it.id }.distinct().sorted()

/** 已存意愿只在用户显式点击后合并；排除优先，与后端契约一致。 */
fun mergeSavedIntentSelection(
    mustInclude: Set<String>,
    exclude: Set<String>,
    intents: List<ReviewIntent>,
): Pair<Set<String>, Set<String>> {
    val active = intents.filter { it.active }
    val savedExclude = active.filter { it.kind == "exclude" }.mapTo(mutableSetOf()) { it.kpId }
    val savedMust = active.filter { it.kind == "must_include" || it.kind == "must" }
        .mapTo(mutableSetOf()) { it.kpId }
    val nextExclude = exclude + savedExclude
    val nextMust = (mustInclude + savedMust) - nextExclude
    return nextMust to nextExclude
}

class ReviewParseException(message: String) : IllegalArgumentException(message)

/** JVM 单测也可运行的小型严格 JSON 解析器；避免 org.json 的 Android 运行时依赖。 */
internal object ReviewJson {
    fun parse(text: String): Any? {
        if (text.isBlank()) throw ReviewParseException("响应体为空")
        val parser = Parser(text)
        val value = parser.value()
        parser.space()
        if (!parser.end()) throw ReviewParseException("JSON 末尾存在多余内容")
        return value
    }

    fun stringify(value: Any?): String = when (value) {
        null -> "null"
        is String -> quote(value)
        is Boolean -> value.toString()
        is Double, is Float, is Int, is Long -> {
            val number = (value as Number).toDouble()
            if (!number.isFinite()) throw ReviewParseException("JSON 不支持非有限数值")
            if (number == Math.rint(number) && Math.abs(number) <= 9.0e15) {
                number.toLong().toString()
            } else number.toString()
        }
        is Map<*, *> -> value.entries.joinToString(",", "{", "}") { (key, item) ->
            "${quote(key.toString())}:${stringify(item)}"
        }
        is Iterable<*> -> value.joinToString(",", "[", "]") { stringify(it) }
        else -> quote(value.toString())
    }

    private fun quote(value: String): String = buildString {
        append('"')
        value.forEach { char ->
            when (char) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (char < ' ') append("\\u%04x".format(char.code)) else append(char)
            }
        }
        append('"')
    }

    private class Parser(val text: String) {
        var index = 0
        fun end() = index >= text.length
        fun space() { while (!end() && text[index].isWhitespace()) index++ }

        fun value(): Any? {
            space()
            if (end()) throw ReviewParseException("JSON 意外结束")
            return when (text[index]) {
                '{' -> objectValue()
                '[' -> arrayValue()
                '"' -> stringValue()
                't' -> literal("true", true)
                'f' -> literal("false", false)
                'n' -> literal("null", null)
                else -> numberValue()
            }
        }

        private fun objectValue(): Map<String, Any?> {
            index++
            val out = linkedMapOf<String, Any?>()
            space()
            if (!end() && text[index] == '}') { index++; return out }
            while (true) {
                space()
                if (end() || text[index] != '"') throw ReviewParseException("对象键必须是字符串")
                val key = stringValue()
                space()
                expect(':')
                out[key] = value()
                space()
                if (!end() && text[index] == '}') { index++; return out }
                expect(',')
            }
        }

        private fun arrayValue(): List<Any?> {
            index++
            val out = mutableListOf<Any?>()
            space()
            if (!end() && text[index] == ']') { index++; return out }
            while (true) {
                out += value()
                space()
                if (!end() && text[index] == ']') { index++; return out }
                expect(',')
            }
        }

        private fun stringValue(): String {
            expect('"')
            val out = StringBuilder()
            while (!end()) {
                when (val char = text[index++]) {
                    '"' -> return out.toString()
                    '\\' -> {
                        if (end()) throw ReviewParseException("字符串转义不完整")
                        when (val escaped = text[index++]) {
                            '"', '\\', '/' -> out.append(escaped)
                            'b' -> out.append('\b')
                            'f' -> out.append('\u000C')
                            'n' -> out.append('\n')
                            'r' -> out.append('\r')
                            't' -> out.append('\t')
                            'u' -> {
                                if (index + 4 > text.length) throw ReviewParseException("Unicode 转义不完整")
                                val hex = text.substring(index, index + 4)
                                out.append(hex.toIntOrNull(16)?.toChar()
                                    ?: throw ReviewParseException("Unicode 转义无效"))
                                index += 4
                            }
                            else -> throw ReviewParseException("未知字符串转义：$escaped")
                        }
                    }
                    else -> {
                        if (char < ' ') throw ReviewParseException("字符串包含未转义控制字符")
                        out.append(char)
                    }
                }
            }
            throw ReviewParseException("字符串未闭合")
        }

        private fun numberValue(): Double {
            val start = index
            if (!end() && text[index] == '-') index++
            while (!end() && text[index].isDigit()) index++
            if (!end() && text[index] == '.') {
                index++
                while (!end() && text[index].isDigit()) index++
            }
            if (!end() && (text[index] == 'e' || text[index] == 'E')) {
                index++
                if (!end() && (text[index] == '+' || text[index] == '-')) index++
                while (!end() && text[index].isDigit()) index++
            }
            val raw = text.substring(start, index)
            return raw.toDoubleOrNull()?.takeIf { it.isFinite() }
                ?: throw ReviewParseException("数值无效：$raw")
        }

        private fun <T> literal(raw: String, result: T): T {
            if (!text.startsWith(raw, index)) throw ReviewParseException("无法识别 JSON 字面量")
            index += raw.length
            return result
        }

        private fun expect(char: Char) {
            if (end() || text[index] != char) throw ReviewParseException("位置 $index 应为 $char")
            index++
        }
    }
}

internal object ReviewWireParser {
    fun knowledgePoints(text: String, course: String): List<ReviewKnowledgePoint> {
        val root = ReviewJson.parse(text)
        val array = when (root) {
            is List<*> -> root
            is Map<*, *> -> root["items"] as? List<*>
            else -> null
        } ?: throw ReviewParseException("知识点响应应为数组或包含 items 数组")
        return array.map { item ->
            val obj = item.asObject()
            val id = obj.requiredString("id", "kp_id")
            val itemCourse = obj.string("course")
            if (itemCourse.isNotBlank() && itemCourse != course) {
                throw ReviewParseException("知识点 $id 不属于当前课程")
            }
            ReviewKnowledgePoint(
                id = id,
                title = obj.string("title", "name").ifBlank { id },
                chapter = obj.string("chapter").ifBlank { "未分章" },
                course = course,
            )
        }.distinctBy { it.id }.sortedWith(compareBy({ it.chapter }, { it.title }, { it.id }))
    }

    fun quiz(text: String): ReviewQuiz {
        val obj = ReviewJson.parse(text).asObject()
        return ReviewQuiz(
            items = obj.requiredArray("items").map { item(it.asObject()) },
            deferred = obj.array("deferred").map { item(it.asObject()) },
            excluded = obj.array("excluded").map {
                val excluded = it.asObject()
                ReviewExcluded(
                    kpId = excluded.string("kp_id", "id"),
                    title = excluded.string("name", "title"),
                    reason = excluded.string("user_override_reason", "reason"),
                )
            },
            promptDetails = obj.array("prompt_details").map { prompt(it.asObject()) },
            logId = obj.string("log_id"),
            consumedTaskIntents = obj.int("consumed_task_intents") ?: 0,
            ignoredMustInclude = obj.array("ignored_must_include").mapNotNull { it as? String },
        )
    }

    fun intents(text: String): List<ReviewIntent> {
        val obj = ReviewJson.parse(text).asObject()
        return obj.requiredArray("intents").map { intent(it.asObject(), null) }
    }

    fun intent(text: String, fallback: ReviewIntentDraft): ReviewIntent =
        intent(ReviewJson.parse(text).asObject(), fallback)

    fun graph(text: String): ReviewGraphExport {
        val obj = ReviewJson.parse(text).asObject()
        return ReviewGraphExport(
            filename = obj.string("filename").ifBlank { "knowledge_graph.json" },
            content = obj["content"] as? String
                ?: throw ReviewParseException("图谱导出缺少字符串 content"),
            readOnly = obj.bool("read_only") ?: true,
        )
    }

    fun revoke(text: String) {
        val obj = ReviewJson.parse(text).asObject()
        if (obj.bool("revoked") != true || obj.bool("ok") == false) {
            throw ReviewParseException("后端未确认撤销意愿")
        }
    }

    private fun item(obj: Map<String, Any?>): ReviewItem {
        val legacyReason = (obj["reason"] as? Map<*, *>)?.asStringKeyMap() ?: emptyMap()
        val baseBreakdown = (obj["base_score_breakdown"] as? Map<*, *>)?.asStringKeyMap()
            ?: (legacyReason["base_breakdown"] as? Map<*, *>)?.asStringKeyMap()
            ?: emptyMap()
        val factors = baseBreakdown.map { (key, raw) ->
            val factor = (raw as? Map<*, *>)?.asStringKeyMap() ?: emptyMap()
            ReviewFactor(
                key = key,
                label = factor.string("label").ifBlank { key },
                value = factor.double("value"),
                weight = factor.double("weight"),
                contribution = factor.double("contribution"),
                note = factor.string("note"),
            )
        }
        val complete = linkedMapOf<String, Any?>()
        complete.putAll(legacyReason)
        listOf(
            "base_score_breakdown", "adjustment_reason", "user_override_reason",
            "cold_start_flags", "adjustment_factors",
        ).forEach { key -> if (obj.containsKey(key)) complete[key] = obj[key] }
        val weak = legacyReason.double("weak")
            ?: factors.firstOrNull { it.key == "self_weak" }?.value
        val reason = ReviewReason(
            base = legacyReason.double("base") ?: obj.double("base_score"),
            weak = weak,
            heat = legacyReason.double("heat") ?: factors.firstOrNull { it.key == "heat" }?.value,
            importance = legacyReason.double("importance")
                ?: factors.firstOrNull { it.key == "importance" }?.value,
            adjustment = stringValues(legacyReason["adjustment"]) + stringValues(obj["adjustment_reason"]),
            baseBreakdown = factors,
            userOverride = obj.string("user_override_reason", "override_reason")
                .ifBlank { legacyReason.string("user_override") },
            coldStart = ((obj["cold_start_flags"] as? Map<*, *>)?.asStringKeyMap() ?: emptyMap())
                .mapNotNull { (key, value) -> (value as? Boolean)?.let { key to it } }.toMap(),
            factors = ((obj["adjustment_factors"] as? Map<*, *>)?.asStringKeyMap() ?: emptyMap())
                .mapNotNull { (key, value) -> (value as? Number)?.let { key to it.toDouble() } }.toMap(),
            completeJson = ReviewJson.stringify(complete),
        )
        return ReviewItem(
            id = obj.requiredString("id", "kp_id"),
            title = obj.string("title", "name").ifBlank { obj.string("id", "kp_id") },
            chapter = obj.string("chapter"),
            score = obj.double("score") ?: obj.double("adjusted_score") ?: obj.double("base_score"),
            baseScore = obj.double("base_score") ?: reason.base,
            adjustedScore = obj.double("adjusted_score") ?: obj.double("score"),
            mustInclude = obj.bool("must_include") ?: false,
            reason = reason,
            promptDetails = obj.array("prompt_details").map { prompt(it.asObject()) },
        )
    }

    private fun prompt(obj: Map<String, Any?>) = ReviewPrompt(
        type = obj.string("type"),
        kpId = obj.string("kp_id"),
        message = obj.string("message"),
    )

    private fun intent(obj: Map<String, Any?>, fallback: ReviewIntentDraft?): ReviewIntent {
        val kind = obj.string("kind").ifBlank { fallback?.kind.orEmpty() }.let {
            if (it == "must") "must_include" else it
        }
        if (kind !in setOf("must_include", "exclude")) throw ReviewParseException("未知意愿类型：$kind")
        return ReviewIntent(
            id = obj.requiredString("id"),
            kpId = obj.string("kp_id").ifBlank { fallback?.kpId.orEmpty() },
            kind = kind,
            scope = obj.string("scope").ifBlank { fallback?.scope ?: "task" },
            contextId = obj.string("context_id").ifBlank { fallback?.contextId.orEmpty() },
            course = obj.string("course").ifBlank { fallback?.course.orEmpty() },
            reason = obj.string("reason").ifBlank { fallback?.reason.orEmpty() },
            revoked = obj.bool("revoked") == true || obj.string("revoked_at").isNotBlank(),
            consumed = obj.string("consumed_at").isNotBlank(),
        )
    }

    private fun stringValues(raw: Any?): List<String> = when (raw) {
        null -> emptyList()
        is String -> listOf(raw)
        is List<*> -> raw.map { if (it is String) it else ReviewJson.stringify(it) }
        else -> listOf(ReviewJson.stringify(raw))
    }

    private fun Any?.asObject(): Map<String, Any?> = (this as? Map<*, *>)?.asStringKeyMap()
        ?: throw ReviewParseException("应为 JSON 对象")

    private fun Map<*, *>.asStringKeyMap(): Map<String, Any?> =
        entries.associate { (key, value) -> key.toString() to value }

    private fun Map<String, Any?>.requiredArray(key: String): List<*> = this[key] as? List<*>
        ?: throw ReviewParseException("缺少 $key 数组")

    private fun Map<String, Any?>.array(key: String): List<*> = this[key] as? List<*> ?: emptyList<Any?>()

    private fun Map<String, Any?>.string(vararg keys: String): String {
        for (key in keys) (this[key] as? String)?.let { return it }
        return ""
    }

    private fun Map<String, Any?>.requiredString(vararg keys: String): String =
        string(*keys).takeIf { it.isNotBlank() } ?: throw ReviewParseException("缺少 ${keys.joinToString("/")}")

    private fun Map<String, Any?>.double(key: String): Double? = (this[key] as? Number)?.toDouble()

    private fun Map<String, Any?>.int(key: String): Int? = (this[key] as? Number)?.toInt()

    private fun Map<String, Any?>.bool(key: String): Boolean? = this[key] as? Boolean
}
