package cn.csu.studyflow.ui.screens

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cn.csu.studyflow.data.local.StudyFlowPersistence

/** 本地数据管理：展示当前场景下用户手动保存的所有内容，支持一键清除。 */
@Composable
fun DataManagementScreen(
    sceneId: String,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var showClearDialog by remember { mutableStateOf(false) }

    // 读取当前场景全部持久化内容
    val mistakes = remember(sceneId) { StudyFlowPersistence.loadMistakes(context, sceneId) }
    val notes = remember(sceneId) { StudyFlowPersistence.loadNotes(context, sceneId) }
    val plans = remember(sceneId) { StudyFlowPersistence.loadPlans(context, sceneId) }
    val extraPoints = remember(sceneId) { StudyFlowPersistence.loadExtraPoints(context, sceneId) }
    val extraQuestions = remember(sceneId) { StudyFlowPersistence.loadExtraQuestions(context, sceneId) }
    val prefs = remember(sceneId) { StudyFlowPersistence.loadPrefs(context) }

    if (showClearDialog) {
        AlertDialog(
            onDismissRequest = { showClearDialog = false },
            title = { Text("确认清除全部本地数据") },
            text = { Text("将清除当前场景下所有错题、笔记、计划、知识点的本地存储。此操作不可撤销。") },
            confirmButton = {
                Button(
                    onClick = {
                        StudyFlowPersistence.clearMistakes(context, sceneId)
                        // 按场景清空全部本地文件
                        val files = context.filesDir.listFiles { f ->
                            f.name.startsWith("studyflow_") && f.name.endsWith(".json")
                        }
                        files?.forEach { it.delete() }
                        Toast.makeText(context, "本地数据已清除", Toast.LENGTH_SHORT).show()
                        showClearDialog = false
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                ) { Text("确认清除") }
            },
            dismissButton = {
                TextButton(onClick = { showClearDialog = false }) {
                    Text("取消")
                }
            },
        )
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "dm:title") {
            Text("本地数据管理", style = MaterialTheme.typography.titleLarge)
        }
        item(key = "dm:schema") {
            Text(
                text = "数据版本：v1 · 场景：$sceneId",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        item(key = "dm:prefs") {
            SectionCard(title = "偏好设置", count = prefs.size) {
                if (prefs.isEmpty()) {
                    EmptyRow("暂无保存的偏好设置")
                } else {
                    prefs.entries.take(20).forEach { (key, value) ->
                        RowItem(label = key, value = value)
                    }
                }
            }
        }
        item(key = "dm:mistakes") {
            SectionCard(title = "错题记录", count = mistakes.size) {
                if (mistakes.isEmpty()) {
                    EmptyRow("暂无保存的错题记录")
                } else {
                    mistakes.forEach { (record, _) ->
                        RowItem(
                            label = record.questionText,
                            value = "错因：${record.errorType} · 掌握：${record.masteryStatus}",
                        )
                    }
                }
            }
        }
        item(key = "dm:notes") {
            SectionCard(title = "知识点笔记", count = notes.size) {
                if (notes.isEmpty()) {
                    EmptyRow("暂无保存的笔记")
                } else {
                    notes.entries.forEach { (kpId, note) ->
                        RowItem(label = kpId, value = note)
                    }
                }
            }
        }
        item(key = "dm:plans") {
            SectionCard(title = "学习计划", count = plans.size) {
                if (plans.isEmpty()) {
                    EmptyRow("暂无保存的计划")
                } else {
                    plans.forEach { plan ->
                        RowItem(
                            label = plan.title,
                            value = plan.detail,
                        )
                    }
                }
            }
        }
        item(key = "dm:points") {
            SectionCard(title = "用户知识点", count = extraPoints.size) {
                if (extraPoints.isEmpty()) {
                    EmptyRow("暂无自定义知识点")
                } else {
                    extraPoints.forEach { point ->
                        RowItem(label = point.name, value = point.chapter)
                    }
                }
            }
        }
        item(key = "dm:questions") {
            SectionCard(title = "用户题目", count = extraQuestions.size) {
                if (extraQuestions.isEmpty()) {
                    EmptyRow("暂无自定义题目")
                } else {
                    extraQuestions.forEach { q ->
                        RowItem(label = q.stem, value = "类型：${q.qtype} · 难度：${q.difficulty}")
                    }
                }
            }
        }
        item(key = "dm:privacy") {
            Text(
                text = "以上数据均仅存储在本地 filesDir 目录中，不上传至任何云端服务。清除后不可恢复。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        item(key = "dm:clear") {
            Button(
                onClick = { showClearDialog = true },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                ),
            ) {
                Text("清除全部本地数据")
            }
        }
    }
}

@Composable
private fun SectionCard(
    title: String,
    count: Int,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Card(modifier = modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = "$title · $count 项",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(8.dp))
            content()
        }
    }
}

@Composable
private fun RowItem(label: String, value: String) {
    Column(modifier = Modifier.padding(vertical = 4.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun EmptyRow(hint: String) {
    Text(
        text = hint,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}