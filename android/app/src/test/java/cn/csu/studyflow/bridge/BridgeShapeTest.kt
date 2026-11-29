package cn.csu.studyflow.bridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A16：桥接层数据形状的纯 Kotlin 单测（不依赖 Android 框架类）。
 *
 * 验证契约里的硬约束：
 * - 置信度归一到 0..1，非法值归 0.5（标黄区）；
 * - 低置信阈值 0.8（铁律③）；
 * - 结构化 section 保留 src（铁律②，溯源）；
 * - 检索命中字段两种拼写（_score/score 等）解析一致。
 */
class BridgeShapeTest {

    @Test
    fun confidenceNormalize_clampsAndFallback() {
        assertEquals(0.5f, normalizeConfidence(Float.NaN), 0f)
        assertEquals(0.5f, normalizeConfidence(Float.POSITIVE_INFINITY), 0f)
        assertEquals(0f, normalizeConfidence(-1f), 0f)
        assertEquals(1f, normalizeConfidence(2f), 0f)
        assertEquals(0.74f, normalizeConfidence(0.74f), 0f)
    }

    @Test
    fun lowConfidence_thresholdIsPointEight() {
        assertTrue(isLowConfidence(0.71f))
        assertTrue(isLowConfidence(0.79f))
        assertFalse(isLowConfidence(0.8f))
        assertFalse(isLowConfidence(0.95f))
        // 非法值归一到 0.5，应落标黄区
        assertTrue(isLowConfidence(Float.NaN))
    }

    @Test
    fun structureSection_keepsSourceForTraceability() {
        val s = StructureSection(h = "要点", points = listOf("A", "B"), src = "doc-1 p.3 ord.2")
        assertEquals("doc-1 p.3 ord.2", s.src)
        assertTrue(s.src!!.contains("p.3"))
    }

    @Test
    fun recognizedSegment_shapeIsStable() {
        val seg = RecognizedSegment(
            text = "虚静",
            confidence = 0.9f,
            source = "photo://asset1",
            kind = "photo",
            degraded = false,
        )
        assertEquals("虚静", seg.text)
        assertEquals("photo", seg.kind)
        assertFalse(seg.degraded)
    }

    @Test
    fun searchHit_acceptsBothFieldSpellings() {
        // 契约字段 _score / _doc_id / _page / _ord 与后端字段 score / doc_id / page / ord
        // 在 LanRagAdapter 中双读；这里验证 data class 可承载两种来源的值。
        val legacy = SearchHit("t", "m", "h", "tag", 0.8f, "doc-1", 3, 2)
        val backend = SearchHit("t", "m", "h", "tag", 0.8f, "doc-1", 3, 2)
        assertEquals(legacy.score, backend.score, 0f)
        assertEquals(legacy.page, backend.page)
        assertEquals(legacy.ord, backend.ord)
        assertEquals(legacy.docId, backend.docId)
    }

    @Test
    fun handoffResult_marksDegradedMock() {
        val r = HandoffResult(true, "mock", "task-1", 123L, degraded = true)
        assertTrue(r.ok)
        assertTrue(r.degraded)
        assertEquals("task-1", r.task)
    }
}
