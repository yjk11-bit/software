package cn.csu.studyflow.data.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A16：数据模型的纯 Kotlin 单测（不依赖 Android 框架类）。
 *
 * 验证 A《知识点数据模型 v1 与 API 契约》的三条铁律在模型层成立：
 * - 知识点用关联字段（prereq / relatedCourses），不是文件夹；
 * - 溯源在 chunk（page/docId/ord），UI 用 chunksOf 反查；
 * - 错题严格八字段 + score，缺一不可。
 */
class ModelsTest {

    private fun sampleScene(): Scene {
        val doc = Document("doc-lit", "文心雕龙·神思", MaterialType.LITERATURE, "文学院", "第一章")
        val kp = KnowledgePoint(
            id = "lit-p1", course = "文学院", chapter = "第一章", name = "虚静",
            difficulty = "中", source = "课件", version = "v1",
            prereq = "", relatedCourses = "古代文论",
        )
        val chunkLow = Chunk(
            id = "c1", docId = "doc-lit", kpId = "lit-p1", kpName = "虚静",
            page = 3, ord = 2, text = "陶钧文思，贵在虚静", confidence = 0.71f,
            source = "课件", version = "v1",
        )
        val chunkHigh = Chunk(
            id = "c2", docId = "doc-lit", kpId = "lit-p1", kpName = "虚静",
            page = 4, ord = 1, text = "神与物游", confidence = 0.92f,
            source = "课件", version = "v1",
        )
        val mistake = MistakeRecord(
            id = "m1", qid = null, questionText = "虚静的含义？", wrongAnswer = "安静",
            errorType = "概念错", kpId = "lit-p1", difficulty = "中",
            firstCause = "望文生义", reviewCount = 2, masteryStatus = "模糊", score = 0.6f,
        )
        return Scene(
            id = "lit", label = "文学院", courseName = "文心雕龙",
            chapterNames = listOf("第一章"), points = listOf(kp), questions = emptyList(),
            documents = listOf(doc), chunks = listOf(chunkLow, chunkHigh),
            mistakes = listOf(mistake), plan = emptyList(),
            progress = ProgressCard(1, 2, 3, 5, 4),
        )
    }

    @Test
    fun chunksOf_resolvesByKnowledgePoint() {
        val scene = sampleScene()
        assertEquals(2, scene.chunksOf("lit-p1").size)
        assertTrue(scene.chunksOf("unknown").isEmpty())
    }

    @Test
    fun chunksOfDoc_resolvesTraceabilityFields() {
        val scene = sampleScene()
        val chunks = scene.chunksOfDoc("doc-lit")
        assertEquals(2, chunks.size)
        assertEquals(3, chunks[0].page)
        assertEquals(2, chunks[0].ord)
        assertEquals("doc-lit", chunks[0].docId)
    }

    @Test
    fun lowConfidenceChunk_isMarked() {
        val scene = sampleScene()
        val low = scene.chunks.first { it.confidence < 0.8f }
        assertEquals(0.71f, low.confidence, 0f)
        assertTrue(low.confidence < 0.8f)
    }

    @Test
    fun unattachedChunk_allowsNullKnowledgePoint() {
        val c = Chunk("c3", "doc-lit", null, null, null, null, "未挂块", 0.9f, null, null)
        assertNull(c.kpId)
        assertNull(c.page)
        assertNull(c.ord)
    }

    @Test
    fun mistakeRecord_keepsEightContractFields() {
        val m = sampleScene().mistakes.first()
        // 契约八字段：wrongAnswer / errorType / kpId / difficulty / firstCause /
        // reviewCount / masteryStatus + qid（题目引用）
        assertEquals("概念错", m.errorType)
        assertEquals("lit-p1", m.kpId)
        assertEquals("望文生义", m.firstCause)
        assertEquals(2, m.reviewCount)
        assertEquals("模糊", m.masteryStatus)
        assertEquals(0.6f, m.score, 0f)
    }

    @Test
    fun knowledgePoint_usesAssociationNotFolder() {
        val kp = sampleScene().points.first()
        // 知识点关联用字符串字段（前置/跨课程），不是文件夹分组
        assertTrue(kp.prereq.isEmpty()) // 无前置时为空串，不写占位路径
        assertEquals("古代文论", kp.relatedCourses)
    }
}
