package cn.csu.studyflow.bridge

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** B7：不依赖 Android 设备/框架的契约形状、选择与真实适配器错误分类测试。 */
class ReviewBridgeShapeTest {
    @Test
    fun knowledgePoints_acceptsArrayAndItemsAndEscapes() {
        val array = ReviewWireParser.knowledgePoints(
            """[{"id":"kp-1","name":"红黑树 \"旋转\"","chapter":"树\n平衡","course":"数据结构"}]""",
            "数据结构",
        )
        assertEquals("红黑树 \"旋转\"", array.single().title)
        assertEquals("树\n平衡", array.single().chapter)

        val wrapped = ReviewWireParser.knowledgePoints(
            """{"items":[{"id":"kp-2","title":"复杂度","chapter":"基础"}]}""",
            "数据结构",
        )
        assertEquals("kp-2", wrapped.single().id)
        assertEquals("数据结构", wrapped.single().course)
    }

    @Test(expected = ReviewParseException::class)
    fun knowledgePoints_rejectsCrossCoursePayload() {
        ReviewWireParser.knowledgePoints(
            """[{"id":"other","name":"虚静","course":"中国古代文学"}]""",
            "数据结构",
        )
    }

    @Test
    fun quiz_readsActualBackendReasonDeferredAndExclusion() {
        val result = ReviewWireParser.quiz(
            """
            {
              "items":[{
                "kp_id":"kp-rb","name":"红黑树旋转","course":"数据结构","chapter":"树",
                "must_include":true,"base_score":0.62,"adjusted_score":0.806,
                "base_score_breakdown":{
                  "wrong":{"label":"错题权重","value":1.0,"weight":0.4,"contribution":0.4},
                  "importance":{"label":"章节重要度","value":0.8,"weight":0.2,"contribution":0.16},
                  "heat":{"label":"群体匿名难点热度","value":0.0,"weight":0.2,"contribution":0.0,"note":"群体数据不足，热度因子未启用"},
                  "self_weak":{"label":"学生自评薄弱","value":0.6,"weight":0.05,"contribution":0.03}
                },
                "adjustment_reason":["前置「二叉搜索树」未掌握，门控降低本点直接出题概率（不判死）"],
                "user_override_reason":"因你指定必出而出现",
                "cold_start_flags":{"heat_cold_start":true},
                "adjustment_factors":{"perf":0.4,"perf_mult":1.3,"gate":0.7,"boost":1.0}
              }],
              "deferred":[{"kp_id":"kp-bst","name":"二叉搜索树","base_score":0.7,"adjusted_score":0.91,
                "base_score_breakdown":{},"adjustment_reason":["因后置依赖提升优先级"],
                "user_override_reason":"无用户覆盖，按权重排序","cold_start_flags":{"heat_cold_start":true},
                "adjustment_factors":{"perf":0.0}}],
              "excluded":[{"kp_id":"kp-x","name":"排除点","user_override_reason":"本次已排除（你指定）"}],
              "prompt_details":[{"type":"prereq_weak","kp_id":"kp-bst","message":"前置较弱，是否一并加入必出？"}],
              "log_id":"log-42","consumed_task_intents":2,"ignored_must_include":[]
            }
            """.trimIndent(),
        )
        val item = result.items.single()
        assertEquals("kp-rb", item.id)
        assertEquals(0.806, item.score!!, 0.0)
        assertEquals(0.8, item.reason.importance!!, 0.0)
        assertEquals(0.6, item.reason.weak!!, 0.0)
        assertEquals("群体数据不足，热度因子未启用", item.reason.baseBreakdown.single { it.key == "heat" }.note)
        assertTrue(item.reason.completeJson.contains("user_override_reason"))
        assertTrue(item.reason.completeJson.contains("cold_start_flags"))
        assertEquals("kp-bst", result.deferred.single().id)
        assertEquals("log-42", result.logId)
        assertEquals(2, result.consumedTaskIntents)
        assertEquals("本次已排除（你指定）", result.excluded.single().reason)
    }

    @Test
    fun quiz_alsoReadsDocumentedLegacyAliases() {
        val quiz = ReviewWireParser.quiz(
            """{"items":[{"id":"a","title":"A","score":0.75,
                "reason":{"base":0.5,"weak":0.9,"heat":0.1,"importance":0.8,"adjustment":"薄弱提升"},
                "prompt_details":[{"type":"note","kp_id":"a","message":"完整提示"}]}],
                "deferred":[],"excluded":[],"prompt_details":[]}""".trimIndent(),
        )
        val item = quiz.items.single()
        assertEquals(0.75, item.score!!, 0.0)
        assertEquals(0.9, item.reason.weak!!, 0.0)
        assertEquals(listOf("薄弱提升"), item.reason.adjustment)
        assertEquals("完整提示", item.promptDetails.single().message)
    }

    @Test
    fun realAdapter_distinguishesNetworkHttpJsonAndEmpty() = runTest {
        val network = LanReviewBridge({ "http://unused" }) { _, _ -> throw IOException("离线") }
        assertTrue(network.knowledgePoints("数据结构") is ReviewResult.NetworkError)

        val http = LanReviewBridge({ "http://unused" }) { _, _ ->
            ReviewHttpResponse(503, """{"error":{"message":"服务暂不可用"}}""")
        }
        val httpResult = http.knowledgePoints("数据结构")
        assertTrue(httpResult is ReviewResult.HttpError)
        assertEquals(503, (httpResult as ReviewResult.HttpError).status)
        assertEquals("服务暂不可用", httpResult.message)

        val malformed = LanReviewBridge({ "http://unused" }) { _, _ -> ReviewHttpResponse(200, "{") }
        assertTrue(malformed.knowledgePoints("数据结构") is ReviewResult.JsonError)

        val empty = LanReviewBridge({ "http://unused" }) { _, _ -> ReviewHttpResponse(200, "[]") }
        assertEquals(emptyList<ReviewKnowledgePoint>(),
            (empty.knowledgePoints("数据结构") as ReviewResult.Success).value)
    }

    @Test
    fun realAdapter_postsExpandedIdsAndSingleIntentShape() = runTest {
        val calls = mutableListOf<Pair<String, String?>>()
        val bridge = LanReviewBridge({ "http://example/" }) { url, body ->
            calls += url to body
            if (url.endsWith("/review/quiz")) {
                ReviewHttpResponse(200, """{"items":[],"deferred":[],"excluded":[],"prompt_details":[]}""")
            } else {
                ReviewHttpResponse(201, """{"id":"i-1","kp_id":"kp-2","kind":"must_include","scope":"task","context_id":"ctx","ok":true}""")
            }
        }
        bridge.quiz(ReviewQuizRequest("数据结构", listOf("kp-2", "kp-1"), emptyList(), "task", "ctx", true))
        assertTrue(calls[0].second!!.contains("\"must_include\":[\"kp-1\",\"kp-2\"]"))
        assertTrue(calls[0].second!!.contains("\"context_id\":\"ctx\""))
        assertTrue(calls[0].second!!.contains("\"use_saved_intents\":true"))

        bridge.saveIntent(ReviewIntentDraft("kp-2", "must", "task", "ctx", "数据结构", "整章必出"))
        val body = calls[1].second!!
        assertTrue(body.contains("\"kind\":\"must_include\""))
        assertFalse(body.contains("must_include\":["))
    }

    @Test
    fun chapterExpansionAndSavedApply_areExplicitAndDeterministic() {
        val points = listOf(
            ReviewKnowledgePoint("b", "B", "树", "数据结构"),
            ReviewKnowledgePoint("a", "A", "树", "数据结构"),
            ReviewKnowledgePoint("c", "C", "图", "数据结构"),
        )
        assertEquals(listOf("a", "b"), chapterMustIds(points, "树"))
        val intents = listOf(
            ReviewIntent("1", "a", "must_include", "task", "ctx", "数据结构", "", false, false),
            ReviewIntent("2", "b", "exclude", "task", "ctx", "数据结构", "", false, false),
            ReviewIntent("3", "c", "must_include", "task", "ctx", "数据结构", "", true, false),
        )
        val (must, exclude) = mergeSavedIntentSelection(setOf("c"), emptySet(), intents)
        assertEquals(setOf("a", "c"), must)
        assertEquals(setOf("b"), exclude)
    }

    @Test
    fun graphExport_isReadOnlyContentNotFileSuccess() {
        val graph = ReviewWireParser.graph(
            """{"filename":"graph.json","content":"{\"nodes\":[]}","read_only":true}""",
        )
        assertEquals("graph.json", graph.filename)
        assertTrue(graph.readOnly)
        assertEquals("{\"nodes\":[]}", graph.content)
    }

    @Test
    fun mockAdapter_isExplicitAndDoesNotConsumeIntents() = runTest {
        val bridge = MockReviewBridge()
        assertEquals(ReviewBridgeMode.MOCK, bridge.mode)
        val quiz = (bridge.quiz(ReviewQuizRequest(
            "Mock 课程", listOf("mock-rotation"), emptyList(), "cycle", "demo", false,
        )) as ReviewResult.Success).value
        assertEquals("mock-log-not-backend", quiz.logId)
        assertEquals("mock-tree", quiz.deferred.single().id)
        assertEquals(0, quiz.consumedTaskIntents)
    }
}
