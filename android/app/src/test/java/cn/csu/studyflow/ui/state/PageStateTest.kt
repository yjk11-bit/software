package cn.csu.studyflow.ui.state

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PageStateTest {
    @Test
    fun error_keepsCachedContent() {
        val state = PageState.Error(message = "连接失败", cached = "上次内容")
        assertEquals("上次内容", state.cached)
    }

    @Test
    fun offline_keepsCachedContent() {
        val state = PageState.Offline(cached = listOf("章节"))
        assertEquals(listOf("章节"), state.cached)
    }

    @Test
    fun errorWithoutCache_hasNoContentToRender() {
        val state = PageState.Error<String>(message = "连接失败")
        assertNull(state.cached)
    }

    @Test
    fun empty_requiresMainAction() {
        val state = PageState.Empty("暂无结果", "换个关键词试试", "清空关键词")
        assertTrue(state.actionLabel.isNotBlank())
    }

    @Test
    fun loadingAndContent_areDistinctStates() {
        val loading: PageState<String> = PageState.Loading
        val content: PageState<String> = PageState.Content("章节")
        assertTrue(loading is PageState.Loading)
        assertEquals("章节", (content as PageState.Content).data)
    }
}
