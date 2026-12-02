package cn.csu.studyflow.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import cn.csu.studyflow.data.local.CorrectionState
import cn.csu.studyflow.data.model.Chunk
import cn.csu.studyflow.data.model.KnowledgePoint
import cn.csu.studyflow.data.model.Scene
import cn.csu.studyflow.data.model.chunksOf
import cn.csu.studyflow.ui.components.ChunkDetailDialog
import cn.csu.studyflow.ui.components.SourceRefChip
import cn.csu.studyflow.ui.components.TagChip
import cn.csu.studyflow.ui.theme.semanticColors

/**
 * ② 章节/知识点导航：课程—章节—知识点三级组织
 * 契约对齐：章节是知识点上的字符串字段（无独立表）；知识点卡片的摘要/
 * 溯源/待确认都从 chunk 反查渲染（铁律②），不用文件夹树；
 * 平板（expanded）双栏：左章节列表 / 右知识点详情。
 *
 * A3/A4/A8/A14：溯源 P.x 可点开原文详情；低置信块标黄且可在详情里真正修正文本；
 * 修正状态由 [corrections] 跨页共享，配置变更存活。
 */
@Composable
fun ChapterNavScreen(scene: Scene, wide: Boolean, corrections: CorrectionState) {
    var selectedChapter by rememberSaveable(scene.id) { mutableStateOf(scene.chapterNames.firstOrNull() ?: "") }
    var detail by remember { mutableStateOf<Chunk?>(null) }
    // 文档标题来自本地静态数据，直接派生即可，不进 rememberSaveable（避免 Map  saver 兼容风险）
    val docTitles = scene.documents.associate { it.id to it.title }

    fun chunksFor(point: KnowledgePoint): List<Chunk> = scene.chunksOf(point.id)

    if (wide) {
        Row(Modifier.fillMaxWidth()) {
            ChapterList(
                chapterNames = scene.chapterNames,
                selected = selectedChapter,
                onSelect = { selectedChapter = it },
                modifier = Modifier.weight(1f),
            )
            VerticalDivider(Modifier.fillMaxHeight())
            PointDetailColumn(
                chapterTitle = selectedChapter,
                points = scene.points.filter { it.chapter == selectedChapter },
                corrections = corrections,
                chunksOf = { scene.chunksOf(it) },
                docTitleOf = { docTitles[it] ?: it },
                onOpenDetail = { detail = it },
                modifier = Modifier.weight(1.4f),
            )
        }
    } else {
        LazyColumn(
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            scene.chapterNames.forEachIndexed { idx, ch ->
                item(key = "h-$ch") {
                    Text(
                        text = "第 ${idx + 1} 章 · $ch",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                items(scene.points.filter { it.chapter == ch }, key = { it.id }) { p ->
                    KnowledgePointCard(
                        point = p,
                        chunks = chunksFor(p),
                        corrections = corrections,
                        docTitleOf = { docTitles[it] ?: it },
                        onOpenDetail = { detail = it },
                    )
                }
            }
        }
    }

    detail?.let { chunk ->
        ChunkDetailDialog(
            chunk = chunk,
            docTitle = docTitles[chunk.docId] ?: chunk.docId,
            corrections = corrections,
            onDismiss = { detail = null },
        )
    }
}

@Composable
private fun ChapterList(
    chapterNames: List<String>,
    selected: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(modifier = modifier, contentPadding = PaddingValues(8.dp)) {
        items(chapterNames, key = { it }) { ch ->
            val isSel = ch == selected
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clickable { onSelect(ch) }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = ch,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (isSel) FontWeight.Bold else FontWeight.Normal,
                    color = if (isSel) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}

@Composable
private fun PointDetailColumn(
    chapterTitle: String,
    points: List<KnowledgePoint>,
    corrections: CorrectionState,
    chunksOf: (String) -> List<Chunk>,
    docTitleOf: (String) -> String,
    onOpenDetail: (Chunk) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Text(
                text = chapterTitle,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
        }
        items(points, key = { it.id }) { p ->
            KnowledgePointCard(p, chunksOf(p.id), corrections, docTitleOf, onOpenDetail)
        }
    }
}

/** 知识点卡片：六标签 + chunk 反查（摘要/溯源/待确认）+ 前置关联 */
@Composable
private fun KnowledgePointCard(
    point: KnowledgePoint,
    chunks: List<Chunk>,
    corrections: CorrectionState,
    docTitleOf: (String) -> String,
    onOpenDetail: (Chunk) -> Unit,
) {
    val lowChunks = chunks.filter { !corrections.isCorrected(it.id) && it.confidence < 0.8f }
    val summary = chunks.firstOrNull()?.let { corrections.displayText(it) } ?: "（暂无关联资料块）"
    val pages = chunks.mapNotNull { it.page }.distinct()
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = point.name,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                if (point.mastered) {
                    TagChip("✓ 已掌握", MaterialTheme.semanticColors.successContainer)
                } else {
                    TagChip("学习中", MaterialTheme.colorScheme.tertiaryContainer)
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = summary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TagChip("难度 ${point.difficulty}")
                TagChip("来源 ${point.source}")
                TagChip("版本 ${point.version}")
            }
            if (point.prereq.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    point.prereq.split(",").filter { it.isNotBlank() }.forEach { pid ->
                        TagChip("← 前置 $pid")
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (pages.isEmpty()) {
                    TagChip("无溯源块")
                } else {
                    // A3：每个 P.x 都是可点溯源，打开对应原文/文档/页码详情
                    pages.forEach { page ->
                        val chunk = chunks.firstOrNull { it.page == page }
                        if (chunk != null) {
                            SourceRefChip("P.$page", onClick = { onOpenDetail(chunk) })
                        } else {
                            SourceRefChip("P.$page")
                        }
                    }
                }
                if (lowChunks.isEmpty() && chunks.isNotEmpty()) {
                    TagChip("全部已确认", MaterialTheme.semanticColors.successContainer)
                } else if (lowChunks.isNotEmpty()) {
                    TagChip("${lowChunks.size} 块待确认", MaterialTheme.semanticColors.warningContainer)
                    // A4：点修正打开第一条低置信块详情，真正编辑文本而非只加徽标。
                    TextButton(
                        onClick = { onOpenDetail(lowChunks.first()) },
                        modifier = Modifier.heightIn(min = 48.dp),
                        contentPadding = PaddingValues(horizontal = 4.dp),
                    ) {
                        Text("修正", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
            if (point.relatedCourses.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    point.relatedCourses.split(",").filter { it.isNotBlank() }.forEach { course ->
                        TagChip("关联课程 $course", MaterialTheme.semanticColors.infoContainer)
                    }
                }
            }
        }
    }
}
