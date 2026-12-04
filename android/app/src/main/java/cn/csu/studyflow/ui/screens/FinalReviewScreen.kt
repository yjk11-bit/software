package cn.csu.studyflow.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import cn.csu.studyflow.BuildConfig
import cn.csu.studyflow.bridge.MockReviewBridge
import cn.csu.studyflow.bridge.ReviewBridge
import cn.csu.studyflow.bridge.ReviewBridgeMode
import cn.csu.studyflow.bridge.ReviewExcluded
import cn.csu.studyflow.bridge.ReviewGraphExport
import cn.csu.studyflow.bridge.ReviewIntent
import cn.csu.studyflow.bridge.ReviewIntentDraft
import cn.csu.studyflow.bridge.ReviewItem
import cn.csu.studyflow.bridge.ReviewKnowledgePoint
import cn.csu.studyflow.bridge.ReviewPrompt
import cn.csu.studyflow.bridge.ReviewQuiz
import cn.csu.studyflow.bridge.ReviewQuizRequest
import cn.csu.studyflow.bridge.ReviewResult
import cn.csu.studyflow.bridge.StudyFlowBridgeImpl
import cn.csu.studyflow.bridge.chapterMustIds
import cn.csu.studyflow.bridge.mergeSavedIntentSelection
import cn.csu.studyflow.ui.state.PageState
import cn.csu.studyflow.ui.state.PageStateContent
import cn.csu.studyflow.ui.theme.semanticColors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.Locale

private data class FinalReviewUiState(
    val course: String,
    val pointsState: PageState<List<ReviewKnowledgePoint>> = PageState.Loading,
    val step: Int = 1,
    val scope: String = "task",
    val contextId: String = "default",
    val intents: List<ReviewIntent> = emptyList(),
    val intentsLoading: Boolean = false,
    val intentsError: String? = null,
    val mustInclude: Set<String> = emptySet(),
    val exclude: Set<String> = emptySet(),
    val useSavedIntents: Boolean = false,
    val operationBusy: Boolean = false,
    val quizState: PageState<ReviewQuiz>? = null,
    val export: ReviewGraphExport? = null,
    val exportLoading: Boolean = false,
    val notice: String? = null,
)

/** 页面唯一写入口：用户事件进入控制器，Compose 只渲染不可变状态。 */
private class FinalReviewController(
    private val bridge: ReviewBridge,
    private val coroutineScope: CoroutineScope,
    course: String,
) {
    var state by mutableStateOf(FinalReviewUiState(course = course))
        private set

    private var loadJob: Job? = null
    private var intentsJob: Job? = null
    private var quizJob: Job? = null
    private var operationJob: Job? = null
    private var exportJob: Job? = null
    private var loadVersion = 0
    private var intentsVersion = 0
    private var quizVersion = 0

    fun load(course: String = state.course) {
        loadVersion += 1
        val version = loadVersion
        loadJob?.cancel()
        intentsJob?.cancel()
        quizJob?.cancel()
        operationJob?.cancel()
        exportJob?.cancel()
        state = FinalReviewUiState(course = course)
        loadJob = coroutineScope.launch {
            when (val result = bridge.knowledgePoints(course)) {
                is ReviewResult.Success -> {
                    if (version != loadVersion) return@launch
                    state = state.copy(
                        pointsState = if (result.value.isEmpty()) {
                            PageState.Empty("这门课还没有知识点", "后端返回了空列表；请先在当前课程整理知识点", "重新加载")
                        } else {
                            PageState.Content(result.value)
                        },
                    )
                    if (result.value.isNotEmpty()) loadIntents()
                }
                is ReviewResult.NetworkError -> if (version == loadVersion) {
                    state = state.copy(pointsState = PageState.Offline(result.message))
                }
                is ReviewResult.HttpError -> if (version == loadVersion) {
                    state = state.copy(pointsState = PageState.Error("HTTP ${result.status}：${result.message}"))
                }
                is ReviewResult.JsonError -> if (version == loadVersion) {
                    state = state.copy(pointsState = PageState.Error("返回数据格式不正确：${result.message}"))
                }
            }
        }
    }

    fun showStep(step: Int) {
        if (step == 3) preview() else state = state.copy(step = step.coerceIn(1, 2))
    }

    fun selectScope(scope: String) {
        if (scope !in setOf("task", "cycle") || scope == state.scope) return
        intentsVersion += 1
        intentsJob?.cancel()
        quizJob?.cancel()
        operationJob?.cancel()
        state = state.copy(
            scope = scope,
            contextId = if (scope == "cycle") state.course else "default",
            step = 1,
            quizState = null,
            useSavedIntents = false,
            intents = emptyList(),
            intentsLoading = false,
            intentsError = null,
            mustInclude = emptySet(),
            exclude = emptySet(),
            operationBusy = false,
        )
    }

    fun editContext(value: String) {
        if (value == state.contextId) return
        intentsVersion += 1
        intentsJob?.cancel()
        quizJob?.cancel()
        operationJob?.cancel()
        state = state.copy(
            contextId = value,
            useSavedIntents = false,
            quizState = null,
            intents = emptyList(),
            intentsLoading = false,
            intentsError = null,
            mustInclude = emptySet(),
            exclude = emptySet(),
            operationBusy = false,
        )
    }

    fun loadIntents() {
        val course = state.course
        val scope = state.scope
        val context = state.contextId.trim()
        if (context.isEmpty()) {
            state = state.copy(intentsError = "请输入上下文 ID 后再读取已存意愿")
            return
        }
        intentsVersion += 1
        val version = intentsVersion
        intentsJob?.cancel()
        state = state.copy(intentsLoading = true, intentsError = null)
        intentsJob = coroutineScope.launch {
            when (val result = bridge.intents(course, scope, context)) {
                is ReviewResult.Success -> if (version == intentsVersion) {
                    state = state.copy(intents = result.value, intentsLoading = false)
                }
                is ReviewResult.NetworkError -> if (version == intentsVersion) {
                    state = state.copy(intentsLoading = false, intentsError = "网络错误：${result.message}")
                }
                is ReviewResult.HttpError -> if (version == intentsVersion) {
                    state = state.copy(intentsLoading = false, intentsError = "HTTP ${result.status}：${result.message}")
                }
                is ReviewResult.JsonError -> if (version == intentsVersion) {
                    state = state.copy(intentsLoading = false, intentsError = "JSON 错误：${result.message}")
                }
            }
        }
    }

    fun chapterMust(chapter: String) {
        val points = (state.pointsState as? PageState.Content)?.data.orEmpty()
        val ids = chapterMustIds(points, chapter)
        state = state.copy(
            mustInclude = state.mustInclude + ids,
            exclude = state.exclude - ids.toSet(),
            notice = "已将「$chapter」展开为 ${ids.size} 个知识点 ID，仅用于本次组卷；逐条标记可保存意愿",
        )
    }

    fun save(point: ReviewKnowledgePoint, kind: String) {
        if (state.operationBusy || state.contextId.isBlank()) {
            if (state.contextId.isBlank()) state = state.copy(notice = "请先在第一步填写上下文 ID")
            return
        }
        val normalizedKind = if (kind == "must") "must_include" else kind
        val draft = ReviewIntentDraft(
            kpId = point.id, kind = normalizedKind, scope = state.scope,
            contextId = state.contextId.trim(), course = state.course,
            reason = "原生期末复习：${if (normalizedKind == "must_include") "必出" else "排除"}",
        )
        operationJob?.cancel()
        state = state.copy(operationBusy = true, notice = null)
        operationJob = coroutineScope.launch {
            when (val result = bridge.saveIntent(draft)) {
                is ReviewResult.Success -> {
                    val saved = result.value
                    state = state.copy(
                        operationBusy = false,
                        intents = state.intents.filterNot {
                            it.kpId == saved.kpId && it.kind == saved.kind &&
                                it.scope == saved.scope && it.active
                        } + saved,
                        mustInclude = if (normalizedKind == "must_include") {
                            state.mustInclude + point.id
                        } else state.mustInclude - point.id,
                        exclude = if (normalizedKind == "exclude") {
                            state.exclude + point.id
                        } else state.exclude - point.id,
                        useSavedIntents = false,
                        quizState = null,
                        notice = "意愿已保存。若要让后端同时应用其它已存意愿，请点“应用已存意愿并预览”",
                    )
                }
                is ReviewResult.NetworkError -> operationFailed("网络错误：${result.message}")
                is ReviewResult.HttpError -> operationFailed("HTTP ${result.status}：${result.message}")
                is ReviewResult.JsonError -> operationFailed("JSON 错误：${result.message}")
            }
        }
    }

    fun revoke(intent: ReviewIntent) {
        if (state.operationBusy || !intent.active) return
        operationJob?.cancel()
        state = state.copy(operationBusy = true, notice = null)
        operationJob = coroutineScope.launch {
            when (val result = bridge.revokeIntent(intent.id)) {
                is ReviewResult.Success -> state = state.copy(
                    operationBusy = false,
                    intents = state.intents.map {
                        if (it.id == intent.id) it.copy(revoked = true) else it
                    },
                    mustInclude = state.mustInclude - intent.kpId,
                    exclude = state.exclude - intent.kpId,
                    useSavedIntents = false,
                    quizState = null,
                    notice = "已撤销意愿；请重新预览。历史记录仍保留",
                )
                is ReviewResult.NetworkError -> operationFailed("网络错误：${result.message}")
                is ReviewResult.HttpError -> operationFailed("HTTP ${result.status}：${result.message}")
                is ReviewResult.JsonError -> operationFailed("JSON 错误：${result.message}")
            }
        }
    }

    private fun operationFailed(message: String) {
        state = state.copy(operationBusy = false, notice = message)
    }

    fun applySavedAndPreview() {
        val merged = mergeSavedIntentSelection(state.mustInclude, state.exclude, state.intents)
        state = state.copy(mustInclude = merged.first, exclude = merged.second)
        preview(useSaved = true)
    }

    fun confirmDeferred(id: String) {
        state = state.copy(
            mustInclude = state.mustInclude + id,
            exclude = state.exclude - id,
            notice = "已确认前置 $id；正在重新组卷",
        )
        preview()
    }

    fun preview(useSaved: Boolean = state.useSavedIntents) {
        val context = state.contextId.trim()
        if (context.isEmpty()) {
            state = state.copy(step = 1, notice = "上下文 ID 不能为空")
            return
        }
        quizVersion += 1
        val version = quizVersion
        quizJob?.cancel()
        val cached = (state.quizState as? PageState.Content)?.data
            ?: (state.quizState as? PageState.Error)?.cached
            ?: (state.quizState as? PageState.Offline)?.cached
        val request = ReviewQuizRequest(
            course = state.course,
            mustInclude = state.mustInclude.sorted(),
            exclude = state.exclude.sorted(),
            scope = state.scope,
            contextId = context,
            useSavedIntents = useSaved,
        )
        state = state.copy(step = 3, useSavedIntents = useSaved, quizState = PageState.Loading)
        quizJob = coroutineScope.launch {
            when (val result = bridge.quiz(request)) {
                is ReviewResult.Success -> if (version == quizVersion) {
                    state = state.copy(quizState = PageState.Content(result.value))
                }
                is ReviewResult.NetworkError -> if (version == quizVersion) {
                    state = state.copy(quizState = PageState.Offline(result.message, cached))
                }
                is ReviewResult.HttpError -> if (version == quizVersion) {
                    state = state.copy(quizState = PageState.Error("HTTP ${result.status}：${result.message}", cached))
                }
                is ReviewResult.JsonError -> if (version == quizVersion) {
                    state = state.copy(quizState = PageState.Error("返回数据格式不正确：${result.message}", cached))
                }
            }
        }
    }

    fun loadGraph() {
        exportJob?.cancel()
        state = state.copy(exportLoading = true, notice = null)
        exportJob = coroutineScope.launch {
            when (val result = bridge.exportGraph(state.course)) {
                is ReviewResult.Success -> state = state.copy(export = result.value, exportLoading = false)
                is ReviewResult.NetworkError -> state = state.copy(exportLoading = false, notice = "图谱读取网络错误：${result.message}")
                is ReviewResult.HttpError -> state = state.copy(exportLoading = false, notice = "图谱读取 HTTP ${result.status}：${result.message}")
                is ReviewResult.JsonError -> state = state.copy(exportLoading = false, notice = "图谱 JSON 错误：${result.message}")
            }
        }
    }

    fun clearNotice() {
        state = state.copy(notice = null)
    }
}

/**
 * B7 原生期末复习。默认连接后端设置中的 LAN 地址；测试/演示只能显式传入 MockReviewBridge。
 */
@Composable
fun FinalReviewScreen(
    courseName: String,
    modifier: Modifier = Modifier,
    bridge: ReviewBridge? = null,
) {
    val context = LocalContext.current
    val actualBridge = bridge ?: remember {
        val preferences = context.getSharedPreferences("studyflow_settings", Context.MODE_PRIVATE)
        val host = preferences.getString("lan_backend_host", BuildConfig.LAN_BACKEND_HOST)
            ?: BuildConfig.LAN_BACKEND_HOST
        StudyFlowBridgeImpl { host }.reviewBridge()
    }
    val coroutineScope = rememberCoroutineScope()
    val controller = remember(actualBridge) { FinalReviewController(actualBridge, coroutineScope, courseName) }
    LaunchedEffect(courseName, actualBridge) { controller.load(courseName) }
    val state = controller.state

    Column(modifier.fillMaxSize()) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
            Text("期末复习", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            Text(
                "$courseName · 选范围 → 设必出/排除 → 预览解释",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (actualBridge.mode != ReviewBridgeMode.REAL) {
            Surface(
                color = MaterialTheme.semanticColors.warningContainer,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                shape = MaterialTheme.shapes.medium,
            ) {
                Text(
                    if (actualBridge is MockReviewBridge || actualBridge.mode == ReviewBridgeMode.MOCK) {
                        "Mock 明确样本：不连接后端、不运行真实权重、不消费意愿"
                    } else "当前 Bridge 未提供期末复习能力，请检查实现",
                    Modifier.padding(12.dp),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        StepIndicator(state.step, controller::showStep)
        state.notice?.let { notice ->
            Surface(
                color = MaterialTheme.semanticColors.infoContainer,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                shape = MaterialTheme.shapes.medium,
            ) {
                Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(notice, Modifier.weight(1f).padding(vertical = 8.dp), style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = controller::clearNotice) { Text("知道了") }
                }
            }
        }
        PageStateContent(
            state = state.pointsState,
            onRetry = { controller.load() },
            onEmptyAction = { controller.load() },
            modifier = Modifier.weight(1f),
        ) { points ->
            when (state.step) {
                1 -> ScopeStep(state, controller)
                2 -> IntentStep(state, points, controller)
                else -> QuizStep(state, controller)
            }
        }
    }
}

@Composable
private fun StepIndicator(current: Int, onStep: (Int) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
    ) {
        listOf("选范围", "设意愿", "看解释").forEachIndexed { index, label ->
            val step = index + 1
            Surface(
                color = if (current == step) MaterialTheme.colorScheme.primaryContainer
                else MaterialTheme.colorScheme.surfaceVariant,
                shape = MaterialTheme.shapes.small,
                modifier = Modifier.weight(1f).padding(horizontal = 4.dp).clickable { onStep(step) },
            ) {
                Text(
                    "$step · $label",
                    Modifier.padding(vertical = 10.dp),
                    style = MaterialTheme.typography.labelLarge,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun ScopeStep(state: FinalReviewUiState, controller: FinalReviewController) {
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("1. 选择复习范围", style = MaterialTheme.typography.titleMedium)
                    Text("只使用当前课程「${state.course}」，不会跨课程抽题。", style = MaterialTheme.typography.bodyMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = state.scope == "task",
                            onClick = { controller.selectScope("task") },
                            label = { Text("本次任务") },
                        )
                        FilterChip(
                            selected = state.scope == "cycle",
                            onClick = { controller.selectScope("cycle") },
                            label = { Text("复习周期") },
                        )
                    }
                    Text(
                        if (state.scope == "task") "task：任务意愿在成功组卷后由后端消费并软撤销。"
                        else "cycle：周期意愿不会因一次组卷被消费。",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    OutlinedTextField(
                        value = state.contextId,
                        onValueChange = controller::editContext,
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("上下文 ID（task_id / cycle_id）") },
                        supportingText = { Text("读取、保存、撤销和组卷使用同一上下文") },
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = controller::loadIntents,
                            enabled = !state.intentsLoading,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text("读取已存意愿") }
                        Button(
                            onClick = { controller.showStep(2) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text("下一步") }
                    }
                }
            }
        }
        item { IntentManagement(state, controller) }
        item { GraphExportCard(state, controller) }
    }
}

@Composable
private fun IntentStep(
    state: FinalReviewUiState,
    points: List<ReviewKnowledgePoint>,
    controller: FinalReviewController,
) {
    val chapters = points.groupBy { it.chapter.ifBlank { "未分章" } }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text(
                "2. 设置必出 / 排除 · 已选必出 ${state.mustInclude.size}，排除 ${state.exclude.size}",
                style = MaterialTheme.typography.titleMedium,
            )
        }
        item { SavedIntentApplication(state, controller) }
        chapters.forEach { (chapter, chapterPoints) ->
            item(key = "chapter:$chapter") {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(chapter, style = MaterialTheme.typography.titleMedium)
                        Text("${chapterPoints.size} 个知识点", style = MaterialTheme.typography.bodySmall)
                        OutlinedButton(
                            onClick = { controller.chapterMust(chapter) },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        ) { Text("整章必出（前端展开为逐条 ID）") }
                        Text("整章按钮只影响本次请求；下面逐条按钮会保存到后端。", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            items(chapterPoints, key = { it.id }) { point ->
                KnowledgePointIntentCard(point, state, controller)
            }
        }
        item { IntentManagement(state, controller) }
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { controller.showStep(1) },
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                ) { Text("上一步") }
                Button(
                    onClick = { controller.preview() },
                    enabled = !state.operationBusy,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                ) { Text("预览与解释") }
            }
        }
    }
}

@Composable
private fun SavedIntentApplication(state: FinalReviewUiState, controller: FinalReviewController) {
    val active = state.intents.filter { it.active }
    Surface(
        color = MaterialTheme.semanticColors.infoContainer,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("已存意愿不会自动应用", style = MaterialTheme.typography.titleSmall)
            Text(
                if (state.useSavedIntents) "本次预览已显式请求 use_saved_intents=true"
                else "当前仅发送上方已展开的 must_include / exclude ID；点击下方按钮才应用已存意愿。",
                style = MaterialTheme.typography.bodySmall,
            )
            Button(
                onClick = controller::applySavedAndPreview,
                enabled = active.isNotEmpty() && !state.operationBusy,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) { Text("应用 ${active.size} 条已存意愿并预览") }
        }
    }
}

@Composable
private fun KnowledgePointIntentCard(
    point: ReviewKnowledgePoint,
    state: FinalReviewUiState,
    controller: FinalReviewController,
) {
    val related = state.intents.filter { it.kpId == point.id && it.active }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(point.title, style = MaterialTheme.typography.titleSmall)
            Text("ID：${point.id} · ${point.chapter}", style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = point.id in state.mustInclude,
                    onClick = { controller.save(point, "must_include") },
                    enabled = !state.operationBusy,
                    label = { Text("必出") },
                )
                FilterChip(
                    selected = point.id in state.exclude,
                    onClick = { controller.save(point, "exclude") },
                    enabled = !state.operationBusy,
                    label = { Text("排除") },
                )
                if (state.operationBusy) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
            }
            related.forEach { intent ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "已存：${intentLabel(intent.kind)} · ${intent.id}",
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    TextButton(onClick = { controller.revoke(intent) }, enabled = !state.operationBusy) {
                        Text("撤销")
                    }
                }
            }
        }
    }
}

@Composable
private fun IntentManagement(state: FinalReviewUiState, controller: FinalReviewController) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("已存意愿管理", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                if (state.intentsLoading) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                else TextButton(onClick = controller::loadIntents) { Text("刷新") }
            }
            state.intentsError?.let {
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            if (!state.intentsLoading && state.intents.isEmpty()) {
                Text("当前范围没有意愿记录；空列表不是错误。", style = MaterialTheme.typography.bodyMedium)
            }
            state.intents.forEach { intent ->
                HorizontalDivider()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("${intentLabel(intent.kind)} · ${intent.kpId}", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "${intentStatus(intent)} · ${intent.scope}/${intent.contextId}" +
                                (intent.reason?.let { "\n$it" } ?: ""),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    if (intent.active) {
                        TextButton(onClick = { controller.revoke(intent) }, enabled = !state.operationBusy) {
                            Text("撤销")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QuizStep(state: FinalReviewUiState, controller: FinalReviewController) {
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = { controller.showStep(2) },
                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
            ) { Text("返回修改") }
            OutlinedButton(
                onClick = { controller.preview() },
                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
            ) { Text("重新组卷") }
        }
        Text(
            "3. 预览与完整解释 · ${if (state.useSavedIntents) "已显式应用已存意愿" else "仅本次选择"}",
            Modifier.padding(vertical = 8.dp),
            style = MaterialTheme.typography.bodySmall,
        )
        state.quizState?.let { quizState ->
            PageStateContent(
                state = quizState,
                onRetry = { controller.preview() },
                onEmptyAction = { controller.showStep(2) },
                modifier = Modifier.weight(1f),
            ) { quiz -> QuizContent(quiz, controller) }
        } ?: Box(Modifier.weight(1f))
    }
}

@Composable
private fun QuizContent(quiz: ReviewQuiz, controller: FinalReviewController) {
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text(
                "log_id：${quiz.logId ?: "未返回"} · 已消费任务意愿：${quiz.consumedTaskIntents}",
                style = MaterialTheme.typography.bodySmall,
            )
        }
        if (quiz.promptDetails.isNotEmpty()) {
            items(quiz.promptDetails) { prompt -> PromptCard(prompt) }
        }
        if (quiz.deferred.isNotEmpty()) {
            item {
                Surface(
                    color = MaterialTheme.semanticColors.warningContainer,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        "待确认前置（${quiz.deferred.size}）位于推荐列表之前；它们尚未加入 must_include，只有点击确认才重新组卷。",
                        Modifier.padding(12.dp),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            items(quiz.deferred, key = { "deferred:${it.id}" }) { item ->
                ReviewItemCard(item, deferred = true)
                Button(
                    onClick = { controller.confirmDeferred(item.id) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) { Text("确认将 ${item.title} 加入必出并重新组卷") }
            }
        }
        if (quiz.items.isEmpty()) {
            item {
                Card(Modifier.fillMaxWidth()) {
                    Text(
                        "本次没有已入选推荐项。请检查待确认前置与排除记录，或返回修改选择。",
                        Modifier.padding(16.dp),
                    )
                }
            }
        } else {
            item { Text("推荐项（${quiz.items.size}）", style = MaterialTheme.typography.titleMedium) }
            items(quiz.items, key = { "quiz:${it.id}" }) { item -> ReviewItemCard(item, deferred = false) }
        }
        if (quiz.excluded.isNotEmpty()) {
            item { Text("排除记录（${quiz.excluded.size}）", style = MaterialTheme.typography.titleMedium) }
            items(quiz.excluded, key = { "excluded:${it.kpId}" }) { excluded -> ExcludedCard(excluded) }
        }
        if (quiz.ignoredMustInclude.isNotEmpty()) {
            item {
                Text(
                    "后端未纳入的必出：${quiz.ignoredMustInclude.joinToString()}",
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Composable
private fun ReviewItemCard(item: ReviewItem, deferred: Boolean) {
    var showRaw by remember(item.id, deferred) { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(item.title, style = MaterialTheme.typography.titleMedium)
            Text(
                "ID：${item.id} · ${item.chapter.ifBlank { "未分章" }} · " +
                    (if (deferred) "待确认前置" else if (item.mustInclude) "必出" else "推荐"),
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                "score=${score(item.score)} · base_score=${score(item.baseScore)} · adjusted_score=${score(item.adjustedScore)}",
                style = MaterialTheme.typography.bodyMedium,
            )
            HorizontalDivider()
            Text("推荐理由（完整字段）", style = MaterialTheme.typography.titleSmall)
            Text(
                "base=${score(item.reason.base)}；weak=${score(item.reason.weak)}；" +
                    "heat=${score(item.reason.heat)}；importance=${score(item.reason.importance)}",
                style = MaterialTheme.typography.bodySmall,
            )
            if (item.reason.baseBreakdown.isNotEmpty()) {
                Text("base_score_breakdown", style = MaterialTheme.typography.labelLarge)
                item.reason.baseBreakdown.forEach { factor ->
                    Text(
                        "• ${factor.label}（${factor.key}）：value=${score(factor.value)}，" +
                            "weight=${score(factor.weight)}，contribution=${score(factor.contribution)}" +
                            (factor.note?.let { "；$it" } ?: ""),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            Text("adjustment_reason", style = MaterialTheme.typography.labelLarge)
            if (item.reason.adjustment.isEmpty()) Text("无", style = MaterialTheme.typography.bodySmall)
            item.reason.adjustment.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
            Text(
                "user_override_reason：${item.reason.userOverride ?: "未返回"}",
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                "cold_start_flags：${item.reason.coldStart.entries.joinToString { "${it.key}=${it.value}" }.ifBlank { "无" }}",
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                "adjustment_factors：${item.reason.factors.entries.joinToString { "${it.key}=${it.value}" }.ifBlank { "无" }}",
                style = MaterialTheme.typography.bodySmall,
            )
            item.promptDetails.forEach { prompt ->
                Text("${prompt.type}/${prompt.kpId ?: "-"}：${prompt.message}", style = MaterialTheme.typography.bodySmall)
            }
            TextButton(onClick = { showRaw = !showRaw }) { Text(if (showRaw) "收起原始 reason JSON" else "查看原始 reason JSON") }
            if (showRaw) {
                SelectionContainer {
                    Text(item.reason.completeJson, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                }
            }
        }
    }
}

@Composable
private fun PromptCard(prompt: ReviewPrompt) {
    Surface(
        color = MaterialTheme.semanticColors.warningContainer,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            "${prompt.type} · ${prompt.kpId ?: "未指定知识点"}\n${prompt.message}",
            Modifier.padding(12.dp),
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun ExcludedCard(excluded: ReviewExcluded) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Text("${excluded.title}（${excluded.kpId}）", style = MaterialTheme.typography.bodyMedium)
            Text(excluded.reason, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun GraphExportCard(state: FinalReviewUiState, controller: FinalReviewController) {
    val context = LocalContext.current
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("知识图谱 JSON 导出", style = MaterialTheme.typography.titleMedium)
            Text(
                "只读导出当前课程。应用不会假装写入文件；可显示完整内容，或打开系统分享面板选择保存位置。",
                style = MaterialTheme.typography.bodySmall,
            )
            Button(
                onClick = controller::loadGraph,
                enabled = !state.exportLoading,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) { Text(if (state.exportLoading) "正在读取…" else "读取图谱导出内容") }
            state.export?.let { graph ->
                Text("文件建议名：${graph.filename} · read_only=${graph.readOnly}", style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { shareGraph(context, graph) },
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    ) { Text("系统分享 / 保存") }
                    OutlinedButton(
                        onClick = {
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            clipboard.setPrimaryClip(ClipData.newPlainText(graph.filename, graph.content))
                            Toast.makeText(context, "已复制 JSON；尚未写入文件", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    ) { Text("复制 JSON") }
                }
                Text("以下为后端返回的完整只读内容，尚未写入本地文件：", style = MaterialTheme.typography.bodySmall)
                Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.small) {
                    SelectionContainer {
                        Text(
                            graph.content,
                            Modifier.fillMaxWidth().heightIn(max = 360.dp).verticalScroll(rememberScrollState()).padding(12.dp),
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                }
            }
        }
    }
}

private fun shareGraph(context: Context, graph: ReviewGraphExport) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "application/json"
        putExtra(Intent.EXTRA_SUBJECT, graph.filename)
        putExtra(Intent.EXTRA_TEXT, graph.content)
    }
    try {
        context.startActivity(Intent.createChooser(send, "分享或选择保存图谱 JSON"))
    } catch (_: Exception) {
        Toast.makeText(context, "没有可用分享应用；请复制页面上显示的 JSON", Toast.LENGTH_LONG).show()
    }
}

private fun intentLabel(kind: String) = if (kind == "must_include" || kind == "must") "必出" else "排除"

private fun intentStatus(intent: ReviewIntent) = when {
    intent.revoked -> "已撤销"
    intent.consumed -> "已消费"
    else -> "生效中"
}

private fun score(value: Double?): String = value?.let {
    if (it.isFinite()) String.format(Locale.US, "%.4f", it).trimEnd('0').trimEnd('.') else it.toString()
} ?: "未返回"
