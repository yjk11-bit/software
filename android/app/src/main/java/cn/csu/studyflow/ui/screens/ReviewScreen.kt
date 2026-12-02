package cn.csu.studyflow.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import cn.csu.studyflow.data.model.Scene
import cn.csu.studyflow.ui.components.TagChip

/** 复习队列与学习计划的兼容承载；新结构分别由首页「待复习」和学习「计划」进入。 */
@Composable
fun ReviewScreen(
    scene: Scene,
    sub: String,
    onSubChange: (String) -> Unit,
    showTabs: Boolean = true,
) {
    val tabs = listOf("review" to "复习入口", "plan" to "学习计划")
    val selectedIndex = tabs.indexOfFirst { it.first == sub }.coerceAtLeast(0)

    Column {
        if (showTabs) {
            TabRow(selectedTabIndex = selectedIndex) {
                tabs.forEachIndexed { i, (key, label) ->
                    Tab(
                        selected = i == selectedIndex,
                        onClick = { onSubChange(key) },
                        text = { Text(label) },
                    )
                }
            }
        }
        if (sub == "plan" && showTabs) {
            PlanList(scene)
        } else {
            ReviewQueue(scene)
        }
    }
}

/** 今日复习队列：按掌握度升序取错题与薄弱知识点 */
@Composable
private fun ReviewQueue(scene: Scene) {
    val queue = scene.mistakes.filter { it.score < 0.7f }
        .sortedBy { it.score }
    // List 可由 rememberSaveable 直接保存；切 Tab/旋转后仍保留复习中的标记。
    val started = rememberSaveable(scene.id) { mutableStateOf(listOf<String>()) }
    val pointNames = scene.points.associate { it.id to it.name }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    Text(
                        text = "今日复习队列 · ${queue.size} 项待复习",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "按掌握度从低到高排列；语音问答（步6）为后置待办，S3 起接入。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        items(queue, key = { "${scene.id}:review:${it.id}" }) { e ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    Text(
                        text = e.questionText,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(4.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TagChip("知识点 ${pointNames[e.kpId] ?: e.kpId}")
                        TagChip("掌握状态 ${e.masteryStatus}")
                        TagChip("掌握度 ${(e.score * 100).toInt()}%")
                    }
                    Spacer(Modifier.height(8.dp))
                    Button(
                        onClick = {
                            started.value = if (e.id in started.value) started.value - e.id
                            else started.value + e.id
                        },
                    ) {
                        Text(
                            if (e.id in started.value) "复习中…（苏格拉底式 · 占位）"
                            else "开始复习（苏格拉底式 · 占位）"
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TemplateStep(title: String, detail: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(end = 8.dp),
        )
        Text(
            text = detail,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun PlanList(scene: Scene) {
    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            // 学习计划静态模板（S4 合规新功能③）：本地静态模板，不联网；文案口径待 D 定稿
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "学习计划模板（静态 · 本地）",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f),
                        )
                        TagChip("内容口径待 D 定稿")
                    }
                    Spacer(Modifier.height(8.dp))
                    TemplateStep("① 到期复习", "按掌握度与复习次数触发，错题到期即入今日复习队列")
                    TemplateStep("② 25 分钟最小动作", "一次只做 25 分钟的最小复习动作，完成即打卡")
                    TemplateStep("③ 卡住触发「懂停」", "卡住超过阈值时停下诊断（回看知识点/溯源），而不是硬刷题")
                }
            }
        }
        item {
            Text(
                text = "我的计划",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
            )
        }
        items(
            count = scene.plan.size,
            key = { index -> "${scene.id}:plan:$index:${scene.plan[index].title}" },
        ) { index ->
            val item = scene.plan[index]
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = item.title,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f),
                        )
                        TagChip("截止 ${item.due}")
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = item.detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        LinearProgressIndicator(
                            progress = { item.progress },
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.padding(horizontal = 6.dp))
                        Text(
                            text = "${(item.progress * 100).toInt()}%",
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                }
            }
        }
    }
}
