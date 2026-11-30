package cn.csu.studyflow.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import cn.csu.studyflow.data.local.CorrectionState
import cn.csu.studyflow.data.model.Chunk

/**
 * A3 溯源详情 + A4 块级修正的统一入口。
 *
 * 点 P.x 溯源徽标后弹出：原文（chunk.text）+ 文档名 + page/ord + 置信度。
 * 低置信块（confidence < 0.8）提供「可检查可修正」：可编辑文本并提交到本地状态，
 * 也可「确认无误」只打标，或「撤销」恢复原文（铁律③）。
 * 所有坐标来自契约 chunk.page + doc_id + ord，真实 AI 结论都能点回原文。
 */
@Composable
fun ChunkDetailDialog(
    chunk: Chunk,
    docTitle: String,
    corrections: CorrectionState,
    onDismiss: () -> Unit,
) {
    val displayed = corrections.displayText(chunk)
    var draft by remember(chunk.id, displayed) { mutableStateOf(displayed) }
    val lowConfidence = chunk.confidence < 0.8f
    val corrected = corrections.isCorrected(chunk.id)
    val edited = corrections.hasEdit(chunk.id)
    val kpLabel = chunk.kpName ?: chunk.kpId ?: "未挂知识点"

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "溯源详情 · P.${chunk.page ?: "-"} · ord ${chunk.ord ?: "-"}",
                style = MaterialTheme.typography.titleMedium,
            )
        },
        text = {
            Column(Modifier.fillMaxWidth()) {
                Text("资料：$docTitle", style = MaterialTheme.typography.bodySmall)
                Text("知识点：$kpLabel", style = MaterialTheme.typography.bodySmall)
                Text("置信度 ${"%.2f".format(chunk.confidence)} · 来源 ${chunk.source ?: "-"} · 版本 ${chunk.version ?: "-"}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (lowConfidence) {
                    Text("低置信块（< 0.8）：标黄可修正", style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error)
                }
                Spacer(Modifier.height(8.dp))
                Text("原文：", style = MaterialTheme.typography.labelMedium)
                Text(chunk.text, style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    label = { Text(if (edited) "修正后文本（本地）" else "修正文本（留空则仅确认）") },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 3,
                )
                if (edited) {
                    Text("已保存本地修正；点「撤销」恢复上方原文。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary)
                } else if (corrected) {
                    Text("已人工确认无误（文本未改动）。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (draft.isNotBlank() && draft.trim() != chunk.text.trim()) {
                    corrections.correct(chunk.id, chunk.text, draft.trim())
                } else {
                    corrections.acknowledge(chunk.id)
                }
                onDismiss()
            }) { Text("保存修正 / 确认") }
        },
        dismissButton = {
            // M3 1.3 的 AlertDialog 没有 neutralButton 槽；撤销放在 text 列内
            Row {
                if (edited || corrected) {
                    TextButton(onClick = { corrections.undo(chunk.id); onDismiss() }) { Text("撤销") }
                }
                TextButton(onClick = onDismiss) { Text("关闭") }
            }
        },
    )
}
