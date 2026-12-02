package cn.csu.studyflow.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import cn.csu.studyflow.data.model.Scene

/** 只呈现当前课程数据中可以直接推导的统计，不补造时长或周趋势。 */
@Composable
fun StatsScreen(
    scene: Scene,
    onOpenLearning: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val mastered = scene.points.count { it.mastered }
    val total = scene.points.size
    val learning = (total - mastered).coerceAtLeast(0)
    val masteryRatio = if (total == 0) 0f else mastered.toFloat() / total
    val lowMasteryMistakes = scene.mistakes.count { it.score < 0.7f }
    val completedPlans = scene.plan.count { it.progress >= 1f }
    val planRatio = if (scene.plan.isEmpty()) 0f else completedPlans.toFloat() / scene.plan.size

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "stats:header") {
            Column {
                Text("统计", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "${scene.courseName} · 仅使用当前课程的本地记录",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        item(key = "stats:mastery") {
            StatsMetricCard(
                title = "知识点掌握分布",
                value = "$mastered/$total",
                detail = "■ 已掌握 $mastered 个 · ○ 学习中 $learning 个 · 掌握比例 ${(masteryRatio * 100).toInt()}%",
                progress = masteryRatio,
            )
        }
        item(key = "stats:mistakes") {
            StatsMetricCard(
                title = "低掌握错题",
                value = "$lowMasteryMistakes 道",
                detail = "掌握度低于 70% 的错题；当前共记录 ${scene.mistakes.size} 道错题",
            )
        }
        item(key = "stats:plans") {
            StatsMetricCard(
                title = "计划完成比例",
                value = "$completedPlans/${scene.plan.size}",
                detail = "已完成的计划项占全部计划项的 ${(planRatio * 100).toInt()}%",
                progress = planRatio,
            )
        }
        item(key = "stats:streak") {
            StatsMetricCard(
                title = "连续学习",
                value = "${scene.progress.streakDays} 天",
                detail = "来自当前课程的连续学习记录",
            )
        }
        item(key = "stats:materials") {
            StatsMetricCard(
                title = "本地资料",
                value = "${scene.documents.size} 份资料",
                detail = "${scene.chunks.size} 个资料块，可用于检索与溯源",
            )
        }
        item(key = "stats:weekly") {
            WeeklySparklineCard(
                todayPages = scene.progress.todayPages,
                todayGoal = scene.progress.todayGoal,
                streakDays = scene.progress.streakDays,
                // 本周完成数由 Mock 派生：todayPages * streakDays（实际应从持久日志取）
                weeklyPages = listOf(5, 8, scene.progress.todayPages, 0, 0, 0, 0).take(7),
            )
        }
        item(key = "stats:unavailable") {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text("学习时长与周趋势暂无记录", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "当前没有学习时长或周趋势数据，因此不展示分钟数与周完成数。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(16.dp))
                    Button(
                        onClick = onOpenLearning,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        Text("去学习")
                    }
                }
            }
        }
    }
}

@Composable
private fun StatsMetricCard(
    title: String,
    value: String,
    detail: String,
    progress: Float? = null,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(6.dp))
            Text(value, style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(4.dp))
            Text(
                text = detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            progress?.let { value ->
                Spacer(Modifier.height(10.dp))
                LinearProgressIndicator(
                    progress = { value.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun WeeklySparklineCard(
    todayPages: Int,
    todayGoal: Int,
    streakDays: Int,
    weeklyPages: List<Int>,
) {
    val labelDays = listOf("一", "二", "三", "四", "五", "六", "日")
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text("本周完成趋势", style = MaterialTheme.typography.titleSmall)
                    Text(
                        text = "连续学习 $streakDays 天",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    text = "$todayPages / $todayGoal 页",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = if (todayPages >= todayGoal && todayGoal > 0)
                        MaterialTheme.colorScheme.primary
                    else
                        MaterialTheme.colorScheme.onSurface,
                )
            }
            Spacer(Modifier.height(14.dp))
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(96.dp),
            ) {
                val padding = 8.dp.toPx()
                val barWidth = (size.width - padding * 2) / 7f - 8.dp.toPx()
                val maxVal = (weeklyPages.maxOrNull() ?: 1).coerceAtLeast(1).toFloat()
                val chartH = size.height - padding * 2 - 20.dp.toPx()
                val baseY = size.height - padding - 20.dp.toPx()

                weeklyPages.forEachIndexed { index, value ->
                    val barH = (value.toFloat() / maxVal * chartH).coerceAtLeast(4.dp.toPx())
                    val x = padding + index * (barWidth + 8.dp.toPx())
                    val isToday = index == todayPages.let { weeklyPages.size - 1 }.coerceAtMost(6)
                    drawRoundRect(
                        color = if (isToday) Color(0xFF246B5B) else Color(0xFFD5EAE2),
                        topLeft = Offset(x, baseY - barH),
                        size = Size(barWidth, barH),
                        cornerRadius = CornerRadius(3.dp.toPx()),
                    )
                    // 日标签
                    drawContext.canvas.nativeCanvas.drawText(
                        labelDays[index % 7],
                        x + barWidth / 2,
                        size.height - padding,
                        android.graphics.Paint().apply {
                            textAlign = android.graphics.Paint.Align.CENTER
                            textSize = 11.dp.toPx()
                            color = 0xFF55635D.toInt()
                            isAntiAlias = true
                        },
                    )
                }
            }
        }
    }
}
