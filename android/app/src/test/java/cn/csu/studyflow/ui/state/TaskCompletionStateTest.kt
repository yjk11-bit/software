package cn.csu.studyflow.ui.state

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskCompletionStateTest {
    @Test
    fun completedTask_remainsAddressableAndCanBeUndone() {
        val state = TaskCompletionState()
        state.complete("plan:lit:0")

        assertTrue(state.isCompleted("plan:lit:0"))
        assertEquals(setOf("plan:lit:0"), state.completedIds)

        state.undo("plan:lit:0")
        assertFalse(state.isCompleted("plan:lit:0"))
    }

    @Test
    fun sceneScopedIds_doNotLeakAcrossScenes() {
        val state = TaskCompletionState(setOf("plan:lit:0"))
        assertTrue(state.isCompleted("plan:lit:0"))
        assertFalse(state.isCompleted("plan:cs:0"))

        state.complete("plan:lit:0")
        assertEquals(1, state.completedIds.size)
    }
}
