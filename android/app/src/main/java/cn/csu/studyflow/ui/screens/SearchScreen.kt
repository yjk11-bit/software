package cn.csu.studyflow.ui.screens

import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import cn.csu.studyflow.data.local.CorrectionState
import cn.csu.studyflow.data.model.Chunk
import cn.csu.studyflow.data.model.KnowledgePoint
import cn.csu.studyflow.data.model.MistakeRecord
import cn.csu.studyflow.data.model.Scene
import cn.csu.studyflow.ui.components.ChunkDetailDialog
import cn.csu.studyflow.ui.components.TagChip

private val localSearchFilters = listOf(
    "all" to "全部",
    "point" to "知识点",
    "chunk" to "资料块",
    "mistake" to "错题",
)

private fun matchesLocalQuery(query: String, vararg values: String?): Boolean {
    if (query.isBlank()) return true
    return values.any { it?.contains(query, ignoreCase = true) == true }
}

/** 当前课程的本地即时检索；留空用于浏览全部，不发起网络请求。 */
@Composable
fun SearchScreen(
    scene: Scene,
    corrections: CorrectionState,
    modifier: Modifier = Modifier,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf("all") }
    var detail by remember(scene.id) { mutableStateOf<Chunk?>(null) }

    val trimmedQuery = query.trim()
    val pointNames = scene.points.associate { it.id to it.name }
    val docTitles = scene.documents.associate { it.id to it.title }

    val points = scene.points.filter { point ->
        (filter == "all" || filter == "point") && matchesLocalQuery(
            trimmedQuery,
            point.id,
            point.name,
            point.course,
            point.chapter,
            point.difficulty,
            point.source,
            point.version,
            point.prereq,
            point.relatedCourses,
        )
    }
    val chunks = scene.chunks.filter { chunk ->
        (filter == "all" || filter == "chunk") && matchesLocalQuery(
            trimmedQuery,
            chunk.id,
            corrections.displayText(chunk),
            chunk.kpName,
            chunk.kpId,
            chunk.source,
            chunk.version,
            docTitles[chunk.docId],
        )
    }
    val mistakes = scene.mistakes.filter { mistake ->
        (filter == "all" || filter == "mistake") && matchesLocalQuery(
            trimmedQuery,
            mistake.id,
            mistake.qid,
            mistake.questionText,
            mistake.wrongAnswer,
            mistake.errorType,
            mistake.firstCause,
            mistake.masteryStatus,
            mistake.difficulty,
            pointNames[mistake.kpId],
        )
    }
    val resultCount = points.size + chunks.size + mistakes.size

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "search:header") {
            Column {
                Text("本地搜索", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "仅检索当前课程的知识点、资料块和错题，不联网；留空可浏览全部。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        item(key = "search:query") {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("关键词") },
                placeholder = { Text("知识点、原文、错题或错因") },
            )
        }
        item(key = "search:filters") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                localSearchFilters.forEach { (key, label) ->
                    FilterChip(
                        selected = filter == key,
                        onClick = { filter = key },
                        label = { Text(label) },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                }
            }
        }
        item(key = "search:summary") {
            Text(
                text = "共 $resultCount 条本地结果",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (resultCount == 0) {
            item(key = "search:empty") {
                Card(Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = if (trimmedQuery.isEmpty()) "没有可显示的本地内容" else "未找到“$trimmedQuery”相关内容",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "可清空关键词并恢复全部类型，再浏览当前课程的本地数据。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(16.dp))
                        Button(
                            onClick = {
                                query = ""
                                filter = "all"
                            },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text("清空关键词")
                        }
                    }
                }
            }
        }

        if (points.isNotEmpty()) {
            item(key = "search:points-heading") {
                Text("知识点 · ${points.size}", style = MaterialTheme.typography.titleMedium)
            }
            items(points, key = { "point:${it.id}" }) { point ->
                SearchPointCard(point)
            }
        }
        if (chunks.isNotEmpty()) {
            item(key = "search:chunks-heading") {
                Text("资料块 · ${chunks.size}", style = MaterialTheme.typography.titleMedium)
            }
            items(chunks, key = { "chunk:${it.id}" }) { chunk ->
                SearchChunkCard(
                    chunk = chunk,
                    docTitle = docTitles[chunk.docId] ?: chunk.docId,
                    corrections = corrections,
                    onOpenDetail = { detail = chunk },
                )
            }
        }
        if (mistakes.isNotEmpty()) {
            item(key = "search:mistakes-heading") {
                Text("错题 · ${mistakes.size}", style = MaterialTheme.typography.titleMedium)
            }
            items(mistakes, key = { "mistake:${it.id}" }) { mistake ->
                SearchMistakeCard(
                    mistake = mistake,
                    pointName = pointNames[mistake.kpId] ?: mistake.kpId,
                )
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
private fun SearchPointCard(point: KnowledgePoint) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Text(point.name, style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(4.dp))
            Text(
                text = "${point.course} · ${point.chapter}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TagChip("难度 ${point.difficulty}")
                TagChip("来源 ${point.source}")
                TagChip(if (point.mastered) "✓ 已掌握" else "○ 学习中")
            }
        }
    }
}

@Composable
private fun SearchChunkCard(
    chunk: Chunk,
    docTitle: String,
    corrections: CorrectionState,
    onOpenDetail: () -> Unit,
) {
    val corrected = corrections.isCorrected(chunk.id)
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Text(
                text = chunk.kpName ?: chunk.kpId ?: "未挂知识点",
                style = MaterialTheme.typography.titleSmall,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = corrections.displayText(chunk),
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "资料：$docTitle · 溯源 P.${chunk.page ?: "-"} · 块 ${chunk.ord ?: "-"}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            TagChip(
                when {
                    corrected -> "已人工修正"
                    chunk.confidence < 0.8f -> "低置信 ${"%.2f".format(chunk.confidence)} · 待确认"
                    else -> "置信度 ${"%.2f".format(chunk.confidence)}"
                },
            )
            Spacer(Modifier.height(8.dp))
            Button(onClick = onOpenDetail, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("查看溯源与修正")
            }
        }
    }
}

@Composable
private fun SearchMistakeCard(mistake: MistakeRecord, pointName: String) {
    val score = mistake.score.coerceIn(0f, 1f)
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Text(mistake.questionText, style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(4.dp))
            Text(
                text = "错答：${mistake.wrongAnswer}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "知识点：$pointName · 错因：${mistake.errorType} · ${mistake.masteryStatus}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                LinearProgressIndicator(
                    progress = { score },
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "  掌握度 ${(score * 100).toInt()}%",
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        }
    }
}
