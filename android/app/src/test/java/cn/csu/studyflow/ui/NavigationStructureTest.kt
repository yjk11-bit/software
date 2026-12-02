package cn.csu.studyflow.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NavigationStructureTest {
    @Test
    fun topLevelLabels_matchProductStructure() {
        assertEquals(listOf("首页", "学习", "资料", "统计", "我的"), topDests.map { it.label })
        assertTrue(topDests.all { it.label.length <= 2 })
        assertEquals(5, topDests.distinctBy { it.route }.size)
    }

    @Test
    fun topLevelRoutes_resolveToExistingDefaults() {
        assertEquals("learning/courses", resolveRoute("learning"))
        assertEquals("library/materials", resolveRoute("library"))
        assertEquals("review/review", resolveRoute("review"))
        assertEquals("home", resolveRoute("home"))
    }

    @Test
    fun secondaryRoutes_keepTheirTopLevelSelection() {
        assertEquals("learning", "learning/chapters".selectedTopRoute())
        assertEquals("learning", "chapters".selectedTopRoute())
        assertEquals("home", "home/review".selectedTopRoute())
        assertEquals("home", "review/review".selectedTopRoute())
        assertEquals("learning", "review/plan".selectedTopRoute())
        assertEquals("profile", "profile/lab".selectedTopRoute())
        assertEquals("profile", "kernel".selectedTopRoute())
    }
}
