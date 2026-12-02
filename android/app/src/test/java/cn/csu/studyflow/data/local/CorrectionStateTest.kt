package cn.csu.studyflow.data.local

import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CorrectionStateTest {
    private fun state() = CorrectionState(mutableStateMapOf(), mutableStateListOf())

    @Test
    fun repeatedConfirmation_thenUndo_clearsCorrectedState() {
        val state = state()
        state.acknowledge("chunk-1")
        state.acknowledge("chunk-1")
        state.correct("chunk-1", original = "原文", newText = "修正")
        state.correct("chunk-1", original = "原文", newText = "修正")

        state.undo("chunk-1")

        assertFalse(state.isCorrected("chunk-1"))
        assertFalse(state.hasEdit("chunk-1"))
    }

    @Test
    fun correctedIds_remainUnique() {
        val state = state()
        state.acknowledge("chunk-1")
        state.acknowledge("chunk-1")

        assertTrue(state.isCorrected("chunk-1"))
        assertTrue(state.corrected.count { it == "chunk-1" } == 1)
    }
}
