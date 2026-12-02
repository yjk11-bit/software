package cn.csu.studyflow.data.local

import android.content.Context
import cn.csu.studyflow.data.model.MistakeRecord
import cn.csu.studyflow.data.model.PlanItem
import cn.csu.studyflow.data.model.Question
import cn.csu.studyflow.data.model.KnowledgePoint
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 本地 JSON 文件持久化，覆盖错题、笔记、计划和用户偏好。
 * 不引入第三方依赖，仅使用 Android SDK 内置类。
 * 所有读写通过 sceneId 隔离不同课程场景。
 */
object StudyFlowPersistence {

    private const val PREFS_NAME = "studyflow-prefs"
    private const val FILE_PREFIX = "studyflow_"
    private const val FILE_SUFFIX = ".json"

    /** 所有写操作共用同一把锁，保证线程安全 */
    private val writeLock = Any()

    // ═══════════════════════════════════════════════════════════
    //  用户偏好（SharedPreferences）
    // ═══════════════════════════════════════════════════════════

    /** 读取全部偏好键值对 */
    fun loadPrefs(context: Context): Map<String, String> {
        return try {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.all.mapValues { it.value.toString() }
        } catch (_: Exception) {
            emptyMap()
        }
    }

    /** 写入单个偏好 */
    fun savePref(context: Context, key: String, value: String) {
        try {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putString(key, value).apply()
        } catch (_: Exception) {
            // 静默失败：偏好写入失败不应中断 UI 流程
        }
    }

    /** 删除单个偏好 */
    fun removePref(context: Context, key: String) {
        try {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().remove(key).apply()
        } catch (_: Exception) {
        }
    }

    // ═══════════════════════════════════════════════════════════
    //  错题（用户添加的，追加到 MockData.mistakes 之后）
    // ═══════════════════════════════════════════════════════════

    /**
     * 加载当前场景下用户添加的错题。
     * @return Pair.second 恒为 true，表示均为用户自行添加。
     */
    fun loadMistakes(context: Context, sceneId: String): List<Pair<MistakeRecord, Boolean>> {
        return try {
            val json = readSceneFile(context, sceneId)
            val arr = json.optJSONArray(KEY_MISTAKES) ?: return emptyList()
            (0 until arr.length()).map { i ->
                arr.getJSONObject(i).toMistakeRecord() to true
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    /** 追加一条错题 */
    fun saveMistake(context: Context, sceneId: String, mistake: MistakeRecord) {
        synchronized(writeLock) {
            try {
                val json = readSceneFile(context, sceneId)
                val arr = json.optJSONArray(KEY_MISTAKES)
                    ?: JSONArray().also { json.put(KEY_MISTAKES, it) }
                arr.put(mistake.toJson())
                writeSceneFile(context, sceneId, json)
            } catch (_: Exception) {
            }
        }
    }

    /** 按 id 删除一条错题 */
    fun removeMistake(context: Context, sceneId: String, mistakeId: String) {
        synchronized(writeLock) {
            try {
                val json = readSceneFile(context, sceneId)
                val arr = json.optJSONArray(KEY_MISTAKES) ?: return
                val filtered = JSONArray()
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    if (obj.optString("id", "") != mistakeId) {
                        filtered.put(obj)
                    }
                }
                json.put(KEY_MISTAKES, filtered)
                writeSceneFile(context, sceneId, json)
            } catch (_: Exception) {
            }
        }
    }

    /** 清空当前场景下所有用户错题 */
    fun clearMistakes(context: Context, sceneId: String) {
        synchronized(writeLock) {
            try {
                val json = readSceneFile(context, sceneId)
                json.put(KEY_MISTAKES, JSONArray())
                writeSceneFile(context, sceneId, json)
            } catch (_: Exception) {
            }
        }
    }

    // ═══════════════════════════════════════════════════════════
    //  知识点笔记：kpId → 笔记文本
    // ═══════════════════════════════════════════════════════════

    /** 读取当前场景全部笔记 */
    fun loadNotes(context: Context, sceneId: String): Map<String, String> {
        return try {
            val json = readSceneFile(context, sceneId)
            val notesObj = json.optJSONObject(KEY_NOTES) ?: return emptyMap()
            val map = mutableMapOf<String, String>()
            val keys = notesObj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                map[key] = notesObj.optString(key, "")
            }
            map
        } catch (_: Exception) {
            emptyMap()
        }
    }

    /** 为指定知识点写入 / 覆盖笔记 */
    fun saveNote(context: Context, sceneId: String, kpId: String, note: String) {
        synchronized(writeLock) {
            try {
                val json = readSceneFile(context, sceneId)
                val notesObj = json.optJSONObject(KEY_NOTES)
                    ?: JSONObject().also { json.put(KEY_NOTES, it) }
                notesObj.put(kpId, note)
                writeSceneFile(context, sceneId, json)
            } catch (_: Exception) {
            }
        }
    }

    /** 删除指定知识点的笔记 */
    fun removeNote(context: Context, sceneId: String, kpId: String) {
        synchronized(writeLock) {
            try {
                val json = readSceneFile(context, sceneId)
                val notesObj = json.optJSONObject(KEY_NOTES) ?: return
                notesObj.remove(kpId)
                writeSceneFile(context, sceneId, json)
            } catch (_: Exception) {
            }
        }
    }

    // ═══════════════════════════════════════════════════════════
    //  计划项（全量替换）
    // ═══════════════════════════════════════════════════════════

    /** 读取当前场景全部计划项 */
    fun loadPlans(context: Context, sceneId: String): List<PlanItem> {
        return try {
            val json = readSceneFile(context, sceneId)
            val arr = json.optJSONArray(KEY_PLANS) ?: return emptyList()
            (0 until arr.length()).map { i ->
                arr.getJSONObject(i).toPlanItem()
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    /** 全量保存计划项列表（覆盖旧数据） */
    fun savePlans(context: Context, sceneId: String, plans: List<PlanItem>) {
        synchronized(writeLock) {
            try {
                val json = readSceneFile(context, sceneId)
                val arr = JSONArray()
                for (p in plans) {
                    arr.put(p.toJson())
                }
                json.put(KEY_PLANS, arr)
                writeSceneFile(context, sceneId, json)
            } catch (_: Exception) {
            }
        }
    }

    // ═══════════════════════════════════════════════════════════
    //  用户添加的知识点
    // ═══════════════════════════════════════════════════════════

    /** 读取用户添加的全部知识点 */
    fun loadExtraPoints(context: Context, sceneId: String): List<KnowledgePoint> {
        return try {
            val json = readSceneFile(context, sceneId)
            val arr = json.optJSONArray(KEY_EXTRA_POINTS) ?: return emptyList()
            (0 until arr.length()).map { i ->
                arr.getJSONObject(i).toKnowledgePoint()
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    /** 追加一个用户知识点 */
    fun saveExtraPoint(context: Context, sceneId: String, point: KnowledgePoint) {
        synchronized(writeLock) {
            try {
                val json = readSceneFile(context, sceneId)
                val arr = json.optJSONArray(KEY_EXTRA_POINTS)
                    ?: JSONArray().also { json.put(KEY_EXTRA_POINTS, it) }
                arr.put(point.toJson())
                writeSceneFile(context, sceneId, json)
            } catch (_: Exception) {
            }
        }
    }

    // ═══════════════════════════════════════════════════════════
    //  用户添加的题目
    // ═══════════════════════════════════════════════════════════

    /** 读取用户添加的全部题目 */
    fun loadExtraQuestions(context: Context, sceneId: String): List<Question> {
        return try {
            val json = readSceneFile(context, sceneId)
            val arr = json.optJSONArray(KEY_EXTRA_QUESTIONS) ?: return emptyList()
            (0 until arr.length()).map { i ->
                arr.getJSONObject(i).toQuestion()
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    /** 追加一个用户题目 */
    fun saveExtraQuestion(context: Context, sceneId: String, question: Question) {
        synchronized(writeLock) {
            try {
                val json = readSceneFile(context, sceneId)
                val arr = json.optJSONArray(KEY_EXTRA_QUESTIONS)
                    ?: JSONArray().also { json.put(KEY_EXTRA_QUESTIONS, it) }
                arr.put(question.toJson())
                writeSceneFile(context, sceneId, json)
            } catch (_: Exception) {
            }
        }
    }

    // ═══════════════════════════════════════════════════════════
    //  内部：文件读写 & 原子替换
    // ═══════════════════════════════════════════════════════════

    private const val KEY_MISTAKES = "mistakes"
    private const val KEY_NOTES = "notes"
    private const val KEY_PLANS = "plans"
    private const val KEY_EXTRA_POINTS = "extraPoints"
    private const val KEY_EXTRA_QUESTIONS = "extraQuestions"

    /** 场景数据文件路径：filesDir/studyflow_{sceneId}.json */
    private fun sceneFile(context: Context, sceneId: String): File =
        File(context.filesDir, "$FILE_PREFIX$sceneId$FILE_SUFFIX")

    /** 读取场景 JSON 文件，不存在时返回空对象 */
    private fun readSceneFile(context: Context, sceneId: String): JSONObject {
        val file = sceneFile(context, sceneId)
        if (!file.exists()) return JSONObject()
        return JSONObject(file.readText())
    }

    /**
     * 原子写入：先写临时文件，再 rename 到目标文件。
     * 避免写入中途崩溃导致 JSON 文件损坏。
     */
    private fun writeSceneFile(context: Context, sceneId: String, json: JSONObject) {
        val file = sceneFile(context, sceneId)
        val tmp = File(file.parent, file.name + ".tmp")
        tmp.writeText(json.toString(2))
        if (!tmp.renameTo(file)) {
            // rename 失败时回退到直接写入（可能性极低）
            file.writeText(json.toString(2))
            tmp.delete()
        }
    }

    // ═══════════════════════════════════════════════════════════
    //  模型 ↔ JSONObject 双向转换
    // ═══════════════════════════════════════════════════════════

    // ── MistakeRecord ──────────────────────────────────────

    private fun JSONObject.toMistakeRecord(): MistakeRecord = MistakeRecord(
        id = getString("id"),
        qid = if (has("qid") && !isNull("qid")) getString("qid") else null,
        questionText = getString("questionText"),
        wrongAnswer = getString("wrongAnswer"),
        errorType = getString("errorType"),
        kpId = getString("kpId"),
        difficulty = getString("difficulty"),
        firstCause = getString("firstCause"),
        reviewCount = getInt("reviewCount"),
        masteryStatus = getString("masteryStatus"),
        score = getDouble("score").toFloat(),
    )

    private fun MistakeRecord.toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        if (qid != null) put("qid", qid) else put("qid", JSONObject.NULL)
        put("questionText", questionText)
        put("wrongAnswer", wrongAnswer)
        put("errorType", errorType)
        put("kpId", kpId)
        put("difficulty", difficulty)
        put("firstCause", firstCause)
        put("reviewCount", reviewCount)
        put("masteryStatus", masteryStatus)
        put("score", score.toDouble())
    }

    // ── PlanItem ───────────────────────────────────────────

    private fun JSONObject.toPlanItem(): PlanItem = PlanItem(
        title = getString("title"),
        detail = getString("detail"),
        progress = getDouble("progress").toFloat(),
        due = getString("due"),
    )

    private fun PlanItem.toJson(): JSONObject = JSONObject().apply {
        put("title", title)
        put("detail", detail)
        put("progress", progress.toDouble())
        put("due", due)
    }

    // ── KnowledgePoint ─────────────────────────────────────

    private fun JSONObject.toKnowledgePoint(): KnowledgePoint = KnowledgePoint(
        id = getString("id"),
        course = getString("course"),
        chapter = getString("chapter"),
        name = getString("name"),
        difficulty = getString("difficulty"),
        source = getString("source"),
        version = getString("version"),
        prereq = getString("prereq"),
        relatedCourses = getString("relatedCourses"),
        mastered = getBoolean("mastered"),
    )

    private fun KnowledgePoint.toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("course", course)
        put("chapter", chapter)
        put("name", name)
        put("difficulty", difficulty)
        put("source", source)
        put("version", version)
        put("prereq", prereq)
        put("relatedCourses", relatedCourses)
        put("mastered", mastered)
    }

    // ── Question ───────────────────────────────────────────

    private fun JSONObject.toQuestion(): Question = Question(
        id = getString("id"),
        kpId = getString("kpId"),
        stem = getString("stem"),
        qtype = getString("qtype"),
        difficulty = getString("difficulty"),
        source = getString("source"),
    )

    private fun Question.toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("kpId", kpId)
        put("stem", stem)
        put("qtype", qtype)
        put("difficulty", difficulty)
        put("source", source)
    }
}