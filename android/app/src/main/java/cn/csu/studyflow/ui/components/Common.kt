package cn.csu.studyflow.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import cn.csu.studyflow.data.model.ProgressCard
import cn.csu.studyflow.data.model.Scene
import cn.csu.studyflow.ui.theme.motion
import cn.csu.studyflow.ui.theme.semanticColors

/** 减少动画开启时以静态文字代替循环进度指示器。 */
@Composable
fun StudyFlowProgressIndicator(modifier: Modifier = Modifier) {
    if (MaterialTheme.motion.reduceMotion) {
        Text(
            text = "处理中…",
            modifier = modifier,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    } else {
        CircularProgressIndicator(modifier = modifier)
    }
}

/** 每页顶栏：场景切换 + 进度卡片（执行手册 4.2②：每页顶栏保留场景切换与进度卡片） */
@Composable
fun StudyFlowTopBar(
    scenes: List<Scene>,
    currentScene: Scene,
    onSceneSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    onHandwritingTest: () -> Unit = {},
) {
    Column(modifier = modifier.background(MaterialTheme.colorScheme.surface)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "StudyFlow 智学伴侣",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = currentScene.courseName,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.width(10.dp))
            Surface(
                onClick = onHandwritingTest,
                modifier = Modifier.heightIn(min = 48.dp),
                shape = RoundedCornerShape(6.dp),
                color = MaterialTheme.colorScheme.tertiaryContainer,
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = "手写验证",
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
                    )
                }
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            scenes.forEach { s ->
                FilterChip(
                    selected = s.id == currentScene.id,
                    onClick = { onSceneSelect(s.id) },
                    label = { Text(s.label) },
                    modifier = Modifier.heightIn(min = 48.dp),
                )
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LinearProgressIndicator(
                progress = {
                    if (currentScene.progress.total == 0) 0f
                    else currentScene.progress.mastered.toFloat() / currentScene.progress.total
                },
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(12.dp))
            Text(
                text = "已掌握 ${currentScene.progress.mastered}/${currentScene.progress.total} · 今日 ${currentScene.progress.todayPages}/${currentScene.progress.todayGoal} 页",
                style = MaterialTheme.typography.labelSmall,
            )
        }
        HorizontalDivider()
    }
}

/** 小标签（六标签 / 溯源 / 题型等） */
@Composable
fun TagChip(text: String, color: Color = MaterialTheme.colorScheme.secondaryContainer) {
    Surface(
        color = color,
        shape = RoundedCornerShape(6.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

/** 低置信度徽标：< 0.8 标黄（可修正），已修正变绿 */
@Composable
fun ConfidenceBadge(confidence: Float, corrected: Boolean) {
    val semanticColors = MaterialTheme.semanticColors
    if (corrected) {
        TagChip("已人工修正", semanticColors.successContainer)
    } else if (confidence < 0.8f) {
        TagChip("置信度 ${"%.2f".format(confidence)} · 待确认", semanticColors.warningContainer)
    } else {
        TagChip("置信度 ${"%.2f".format(confidence)}", MaterialTheme.colorScheme.secondaryContainer)
    }
}

/** 低置信卡片底色（「可检查可修正」：标黄 + 点回溯源） */
@Composable
fun lowConfidenceModifier(confidence: Float, corrected: Boolean): Modifier {
    val semanticColors = MaterialTheme.semanticColors
    return if (!corrected && confidence < 0.8f) {
        Modifier
            .background(semanticColors.warningContainer, RoundedCornerShape(12.dp))
            .border(1.dp, semanticColors.warningBorder, RoundedCornerShape(12.dp))
    } else {
        Modifier
    }
}

/** 溯源入口（可点开原文详情：文档名 + 页码/ord + 原文块） */
@Composable
fun SourceRefChip(ref: String, onClick: () -> Unit = {}) {
    Surface(
        onClick = onClick,
        modifier = Modifier.heightIn(min = 48.dp),
        color = MaterialTheme.colorScheme.primaryContainer,
        shape = RoundedCornerShape(6.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = "溯源 ▸ $ref",
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
            )
        }
    }
}

/** 章节内容块通用容器 */
@Composable
fun SectionCard(
    title: String,
    modifier: Modifier = Modifier,
    extra: @Composable () -> Unit = {},
    content: @Composable () -> Unit,
) {
    Column(modifier = modifier) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            extra()
        }
        content()
    }
}
