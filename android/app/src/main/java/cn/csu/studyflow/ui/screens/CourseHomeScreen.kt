package cn.csu.studyflow.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Create
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cn.csu.studyflow.data.local.StudyFlowPersistence
import cn.csu.studyflow.data.model.Scene
import cn.csu.studyflow.ui.state.TaskCompletionState
import kotlinx.coroutines.launch

private data class HomeTask(
    val id: String,
    val title: String,
    val detail: String,
    val meta: String,
)

private data class QuickAction(
    val label: String,
    val icon: ImageVector,
    val onClick: () -> Unit,
)

@Composable
fun CourseHomeScreen(
    scene: Scene,
    completionState: TaskCompletionState,
    onContinue: (String) -> Unit,
    onOpenReview: () -> Unit,
    onOpenSearch: () -> Unit,
    onOpenMaterials: () -> Unit,
    onOpenMistakes: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val listState = rememberSaveable(saver = LazyListState.Saver) { LazyListState() }
    var currentChapter by rememberSaveable(scene.id) {
        mutableStateOf(scene.chapterNames.firstOrNull().orEmpty())
    }
    val tasks = remember(scene) { buildHomeTasks(scene) }
    val reviewCount = scene.mistakes.count { it.score < 0.7f }
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    // 仅用于识别本次完成操作；旧 Snackbar 不得撤销之后的新操作。
    val completionOperations = remember { mutableStateMapOf<String, Int>() }

    // 持久化：从 SharedPreferences 恢复已完成任务，任务切换时落盘。
    val context = androidx.compose.ui.platform.LocalContext.current
    androidx.compose.runtime.LaunchedEffect(scene.id) {
        val saved = StudyFlowPersistence.loadPrefs(context)["completed_${scene.id}"]
        if (!saved.isNullOrBlank()) {
            saved.split(",").filter { it.isNotBlank() }.forEach { id ->
                completionState.complete(id)
            }
        }
    }

    val quickActions = listOf(
        QuickAction("搜索", Icons.Filled.Search, onOpenSearch),
        QuickAction("资料", Icons.Filled.List, onOpenMaterials),
        QuickAction("错题", Icons.Filled.Create, onOpenMistakes),
    )

    fun onTaskClick(task: HomeTask) {
        val operation = (completionOperations[task.id] ?: 0) + 1
        completionOperations[task.id] = operation
        if (completionState.isCompleted(task.id)) {
            completionState.undo(task.id)
        } else {
            completionState.complete(task.id)
        }
        // 落盘到 SharedPreferences
        StudyFlowPersistence.savePref(
            context,
            key = "completed_${scene.id}",
            value = completionState.completedIds.joinToString(","),
        )
        scope.launch {
            val result = snackbarHostState.showSnackbar(
                message = "已完成「${task.title}」",
                actionLabel = "撤销",
                duration = SnackbarDuration.Short,
            )
            if (result == SnackbarResult.ActionPerformed && completionOperations[task.id] == operation) {
                completionState.undo(task.id)
            }
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "continue") {
                ContinueLearningCard(
                    scene = scene,
                    chapter = currentChapter,
                    onContinue = onContinue,
                )
            }

            item(key = "today-title") {
                Column {
                    Text(
                        text = "今日任务",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "按自己的节奏来，完成后仍可撤销",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (scene.plan.isEmpty()) {
                item(key = "empty-plan") {
                    EmptyPlanCard(onOpenMaterials = onOpenMaterials)
                }
            } else {
                items(items = tasks, key = { it.id }) { task ->
                    val completed = task.id in completionState.completedIds
                    TaskRow(
                        task = task,
                        completed = completed,
                        onClick = { onTaskClick(task) },
                    )
                }
            }

            item(key = "review-entry") {
                ReviewEntry(reviewCount = reviewCount, onOpenReview = onOpenReview)
            }

            item(key = "quick-actions") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    quickActions.forEach { action ->
                        QuickActionCard(
                            action = action,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }

            item(key = "weekly-note") {
                Text(
                    text = "本周完成 待记录 · 连续学习 ${scene.progress.streakDays} 天",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 4.dp),
                )
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(16.dp),
        )
    }
}

@Composable
private fun ContinueLearningCard(
    scene: Scene,
    chapter: String,
    onContinue: (String) -> Unit,
) {
    val hasChapter = chapter.isNotBlank()
    val knowledgeCount = scene.points.count { it.chapter == chapter }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = "继续学习",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = scene.courseName,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = if (hasChapter) {
                    "当前章节：$chapter · $knowledgeCount 个知识点"
                } else {
                    "当前暂无可继续的章节"
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = { onContinue(chapter) },
                enabled = hasChapter,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Text("继续学习")
            }
        }
    }
}

@Composable
private fun TaskRow(
    task: HomeTask,
    completed: Boolean,
    onClick: () -> Unit,
) {
    Card(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 72.dp),
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = if (completed) Icons.Filled.CheckCircle else Icons.Outlined.CheckCircle,
                contentDescription = if (completed) "已完成，点击撤销" else "未完成，点击标记完成",
                tint = if (completed) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier.size(28.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = task.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    textDecoration = if (completed) TextDecoration.LineThrough else TextDecoration.None,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = task.detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = if (completed) "已完成 · 点击可撤销" else task.meta,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (completed) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
        }
    }
}

@Composable
private fun EmptyPlanCard(onOpenMaterials: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = "今天还没有学习计划",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "可以先看看课程资料，再决定想学习的内容。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = onOpenMaterials,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Text("浏览课程资料")
            }
        }
    }
}

@Composable
private fun ReviewEntry(reviewCount: Int, onOpenReview: () -> Unit) {
    Card(
        onClick = onOpenReview,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "待复习",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "$reviewCount 项掌握度低于 70% 的错题",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = "查看",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(12.dp),
            )
        }
    }
}

@Composable
private fun QuickActionCard(action: QuickAction, modifier: Modifier = Modifier) {
    Surface(
        onClick = action.onClick,
        modifier = modifier.heightIn(min = 72.dp),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(
                imageVector = action.icon,
                contentDescription = action.label,
                modifier = Modifier.size(22.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = action.label,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
            )
        }
    }
}

private fun buildHomeTasks(scene: Scene): List<HomeTask> {
    if (scene.plan.isEmpty()) return emptyList()

    val plannedTasks = scene.plan.mapIndexed { index, item ->
        HomeTask(
            id = "plan:${scene.id}:$index",
            title = item.title,
            detail = item.detail,
            meta = "学习计划 · ${item.due}",
        )
    }
    val reviewTasks = scene.mistakes
        .filter { it.score < 0.7f }
        .map { mistake ->
            HomeTask(
                id = "review:${scene.id}:${mistake.id}",
                title = "复习：${mistake.questionText}",
                detail = "${mistake.errorType} · ${mistake.masteryStatus}",
                meta = "错题复习 · 待完成",
            )
        }
    return plannedTasks + reviewTasks
}
