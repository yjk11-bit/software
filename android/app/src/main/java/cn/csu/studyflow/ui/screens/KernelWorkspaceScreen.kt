package cn.csu.studyflow.ui.screens

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import cn.csu.studyflow.BuildConfig
import cn.csu.studyflow.bridge.HandoffResult
import cn.csu.studyflow.bridge.NoteTemplate
import cn.csu.studyflow.bridge.RecognizedSegment
import cn.csu.studyflow.bridge.SearchHit
import cn.csu.studyflow.bridge.StudyFlowBridgeImpl
import cn.csu.studyflow.bridge.StructureResult
import cn.csu.studyflow.bridge.StructureSection
import cn.csu.studyflow.bridge.isLowConfidence
import cn.csu.studyflow.data.model.MistakeRecord
import cn.csu.studyflow.data.model.Scene
import cn.csu.studyflow.data.model.chunksOf
import cn.csu.studyflow.ui.components.ConfidenceBadge
import cn.csu.studyflow.ui.components.SectionCard
import cn.csu.studyflow.ui.components.StudyFlowProgressIndicator
import cn.csu.studyflow.ui.components.TagChip
import cn.csu.studyflow.ui.theme.semanticColors
import kotlinx.coroutines.launch

private const val PREF_NAME = "studyflow_settings"
private const val PREF_HOST = "lan_backend_host"

private fun readHost(context: Context): String =
    context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        .getString(PREF_HOST, BuildConfig.LAN_BACKEND_HOST) ?: BuildConfig.LAN_BACKEND_HOST

private fun saveHost(context: Context, host: String) {
    context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        .edit().putString(PREF_HOST, host).apply()
}

/**
 * 核心能力台（A5）：五项内核能力全部在移动端壳内可达。
 *
 * ① 采集（拍照 / 手写 / 文字）→ OCR 桥（拍照走系统相册，手写走应用内画布）
 * ② 结构化理解（笔记编辑入口）→ LLM 桥，src 保留
 * ③ 知识关联（知识点，非文件夹）→ 本地知识点 + RAG 检索壳
 * ④ 错题验证（八字段 + 掌握度；不碰权重草案）→ 本地验证状态
 * ⑤ 跨设备接续（显式确认）→ CrossDevice 桥（本轮 mock，后置）
 *
 * 检索主机：默认取 BuildConfig.LAN_BACKEND_HOST，用户可在页内改成实际局域网 IP；
 * 运行时值存 SharedPreferences，覆盖编译期默认值。无「实测数据」伪造。
 */
@Composable
fun KernelWorkspaceScreen(scene: Scene, onOpenHandwriting: () -> Unit) {
    val context = LocalContext.current
    var host by remember { mutableStateOf(readHost(context)) }
    var hostDraft by remember { mutableStateOf(host) }
    val bridge = remember { StudyFlowBridgeImpl { host } }
    val scope = rememberCoroutineScope()

    val segments = remember { mutableStateListOf<RecognizedSegment>() }
    val tabs = listOf("采集", "结构化理解", "知识关联", "错题验证", "跨设备接续")
    var tab by remember { mutableStateOf(0) }

    Column(Modifier.fillMaxWidth()) {
        // 设置条：局域网后端地址（默认占位 IP，需按实际网段改）
        Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
            Column(Modifier.padding(10.dp)) {
                Text("局域网后端地址（默认占位，真机同网段后改 IP）", style = MaterialTheme.typography.labelSmall)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = hostDraft,
                        onValueChange = { hostDraft = it },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        label = { Text("http://<局域网IP>:8000") },
                    )
                    Spacer(Modifier.padding(horizontal = 4.dp))
                    Button(onClick = {
                        host = hostDraft.trim().ifBlank { BuildConfig.LAN_BACKEND_HOST }
                        saveHost(context, host)
                    }) { Text("保存") }
                }
            }
        }
        TabRow(selectedTabIndex = tab) {
            tabs.forEachIndexed { i, label ->
                Tab(selected = i == tab, onClick = { tab = i }, text = { Text(label) })
            }
        }
        when (tab) {
            0 -> CaptureTab(scene, bridge, segments, onOpenHandwriting, scope)
            1 -> StructureTab(bridge, segments, scope)
            2 -> KnowledgeTab(scene, bridge, scope)
            3 -> MistakeVerifyTab(scene)
            4 -> HandoffTab(bridge, scope)
        }
    }
}

// ---- ① 采集：拍照 / 手写 / 文字 --------------------------------------------
@Composable
private fun CaptureTab(
    scene: Scene,
    bridge: StudyFlowBridgeImpl,
    segments: SnapshotStateList<RecognizedSegment>,
    onOpenHandwriting: () -> Unit,
    scope: kotlinx.coroutines.CoroutineScope,
) {
    var typed by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var last by remember { mutableStateOf<RecognizedSegment?>(null) }
    // 拍照入库联想（本地，无联网）：确认/拒绝的候选知识点
    val confirmedKps = remember { mutableStateListOf<String>() }
    val rejectedKps = remember { mutableStateListOf<String>() }
    // 本地关键词匹配：无联网；名称子串命中即候选，未命中给前 3 个兜底候选
    val lastText = last?.text ?: ""
    val candidates = remember(lastText, scene.id) {
        if (lastText.isBlank()) emptyList()
        else {
            val hit = scene.points.filter { p -> p.name.length >= 2 && lastText.contains(p.name) }
            if (hit.isNotEmpty()) hit else scene.points.take(3)
        }
    }
    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null && typed.isNotBlank()) {
            busy = true
            scope.launch {
                val r = bridge.ocr.recognize(uri.toString(), typed, 0.5f)
                segments.add(r); last = r; busy = false
            }
        }
    }

    LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            SectionCard(title = "采集入口") {
                OutlinedTextField(
                    value = typed,
                    onValueChange = { typed = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("文字内容（拍照/手写失败时的回退文本）") },
                    minLines = 2,
                )
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Button(onClick = { pickImage.launch("image/*") }, enabled = typed.isNotBlank()) { Text("拍照/选图 → OCR") }
                    OutlinedButton(onClick = onOpenHandwriting) { Text("手写 → 画布") }
                    OutlinedButton(onClick = {
                        if (typed.isNotBlank()) {
                            val r = RecognizedSegment(typed.trim(), 1.0f, "typed", "text")
                            segments.add(r); last = r
                        }
                    }) { Text("文字录入") }
                }
                Text(
                    "语音转写（ASR）真实通道后置：本轮仅 stub，不提供麦克风入口。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        item {
            Column {
                if (busy) StudyFlowProgressIndicator()
                last?.let { seg ->
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp)) {
                            Text("最近采集：${seg.text}", style = MaterialTheme.typography.bodyMedium)
                            Spacer(Modifier.height(4.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                ConfidenceBadge(seg.confidence, false)
                                if (isLowConfidence(seg.confidence)) TagChip("低置信 · 请核对", MaterialTheme.semanticColors.warningContainer)
                                if (seg.degraded) TagChip("降级结果", MaterialTheme.semanticColors.warningContainer)
                            }
                        }
                    }
                }
            }
        }
        // 拍照入库联想（合规新功能②）：本地关键词匹配候选知识点，逐条确认/拒绝，无联网
        if (last != null && candidates.isNotEmpty()) {
            item {
                SectionCard(title = "联想知识点（本地匹配 · 无联网 · 逐条确认/拒绝）") {
                    candidates.forEach { p ->
                        val state = when {
                            p.id in confirmedKps -> "confirmed"
                            p.id in rejectedKps -> "rejected"
                            else -> "pending"
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = p.name,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f),
                            )
                            when (state) {
                                "confirmed" -> TagChip("已确认挂接", MaterialTheme.semanticColors.successContainer)
                                "rejected" -> TagChip("已拒绝", MaterialTheme.semanticColors.errorContainer)
                                else -> {
                                    OutlinedButton(onClick = {
                                        confirmedKps.add(p.id); rejectedKps.remove(p.id)
                                    }) { Text("确认") }
                                    Spacer(Modifier.padding(horizontal = 3.dp))
                                    OutlinedButton(onClick = {
                                        rejectedKps.add(p.id); confirmedKps.remove(p.id)
                                    }) { Text("拒绝") }
                                }
                            }
                        }
                    }
                    if (confirmedKps.isNotEmpty()) {
                        Text(
                            "已确认挂接 ${confirmedKps.size} 个知识点（本地状态，未上传）",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
        }
        item { Text("已采集 ${segments.size} 段（供「结构化理解」使用）", style = MaterialTheme.typography.labelSmall) }
        items(segments.toList()) { seg ->
            Text("• ${seg.text}（置信度 ${"%.2f".format(seg.confidence)}，来源 ${seg.kind}）", style = MaterialTheme.typography.bodySmall)
        }
    }
}

// ---- ② 结构化理解：笔记编辑入口 -------------------------------------------
@Composable
private fun StructureTab(
    bridge: StudyFlowBridgeImpl,
    segments: List<RecognizedSegment>,
    scope: kotlinx.coroutines.CoroutineScope,
) {
    var title by remember { mutableStateOf("未命名笔记") }
    var edit by remember { mutableStateOf("") }
    var result by remember { mutableStateOf<StructureResult?>(null) }
    var busy by remember { mutableStateOf(false) }

    LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            SectionCard(title = "笔记编辑（模板 + 来源引用）") {
                OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("标题") }, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = edit,
                    onValueChange = { edit = it },
                    label = { Text("笔记正文（可编辑；每行一条要点）") },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 3,
                )
                Spacer(Modifier.height(6.dp))
                Button(onClick = {
                    busy = true
                    val template = NoteTemplate(title, listOf(StructureSection("要点", edit.lines().filter { it.isNotBlank() })))
                    scope.launch {
                        result = bridge.llm.structure(segments, template)
                        busy = false
                    }
                }, enabled = segments.isNotEmpty()) { Text("生成结构化笔记") }
                Text("依赖「采集」页至少 1 段；每段来源（src）会被保留以支持溯源。", style = MaterialTheme.typography.labelSmall)
            }
        }
        item {
            Column {
                if (busy) StudyFlowProgressIndicator()
                result?.let { r ->
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp)) {
                            Text(r.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Text("引擎 ${r.engine} · ${r.segmentCount} 段 · ${if (r.degraded) "降级" else "正常"}",
                                style = MaterialTheme.typography.labelSmall)
                            Spacer(Modifier.height(6.dp))
                            r.sections.forEach { s ->
                                Text(s.h, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                                s.points.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
                                val src = s.src
                                if (src != null) {
                                    Text("溯源 ▸ $src", style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary)
                                }
                                Spacer(Modifier.height(4.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

// ---- ③ 知识关联：知识点（非文件夹）+ RAG 检索壳 ---------------------------
@Composable
private fun KnowledgeTab(scene: Scene, bridge: StudyFlowBridgeImpl, scope: kotlinx.coroutines.CoroutineScope) {
    var query by remember { mutableStateOf("") }
    var hits by remember { mutableStateOf<List<SearchHit>>(emptyList()) }
    var searched by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }

    LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            SectionCard(title = "知识关联（按知识点，不建文件夹）") {
                OutlinedTextField(value = query, onValueChange = { query = it }, label = { Text("检索知识点/原文") }, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(6.dp))
                Button(onClick = {
                    busy = true; searched = true
                    scope.launch { hits = bridge.rag.search(query, null); busy = false }
                }) { Text("检索知识库（局域网）") }
                Text("检索走后端 /search；离线返回空数组并在下方标注降级，不伪造命中。", style = MaterialTheme.typography.labelSmall)
            }
        }
        item {
            Column {
                if (busy) StudyFlowProgressIndicator()
                if (searched && hits.isEmpty() && !busy) {
                    Text("无命中（后端不可达或确无结果）· 已降级，未伪造数据。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                hits.forEach { h ->
                    Card(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                        Column(Modifier.padding(10.dp)) {
                            Text(h.title, style = MaterialTheme.typography.titleSmall)
                            // A3 溯源：命中可回原文时展示 docId/page/ord 并提示到「资料库」核对
                            Text(h.hit, style = MaterialTheme.typography.bodySmall)
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                TagChip(h.tag)
                                h.page?.let { TagChip("P.$it") }
                                h.docId?.let { TagChip("doc $it") }
                                h.ord?.let { TagChip("ord $it") }
                                TagChip("相关度 ${"%.2f".format(h.score)}")
                                if (h.degraded) TagChip("降级", MaterialTheme.semanticColors.warningContainer)
                            }
                            if (h.docId != null || h.page != null) {
                                Text("溯源：到「资料库」按 P./ord 查原文；AI 结论不脱离原文展示。",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }
            }
        }
        item { HorizontalDivider() }
        item { Text("本地知识点 → 资料块关联（${scene.points.size} 个知识点）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold) }
        items(scene.points, key = { it.id }) { p ->
            val chunks = scene.chunksOf(p.id)
            Column {
                Text("${p.name} · ${p.chapter}", style = MaterialTheme.typography.bodyMedium)
                chunks.forEach { c ->
                    Text("  ← ${c.docId}${c.page?.let { " P.$it" } ?: ""} · ${c.text.take(24)}…",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.clickable {})
                }
            }
        }
    }
}

// ---- ④ 错题验证：可交互面板（增删改合并 + 自动捕获可撤销），不碰权重草案 ----
@Composable
private fun MistakeVerifyTab(scene: Scene) {
    val records = remember { mutableStateListOf<MistakeRecord>().apply { addAll(scene.mistakes) } }
    val autoIds = remember { mutableStateListOf<String>() }   // 自动捕获的记录（可撤销）
    val selected = remember { mutableStateListOf<String>() }  // 合并勾选
    var editTarget by remember { mutableStateOf<MistakeRecord?>(null) }
    var showAdd by remember { mutableStateOf(false) }

    LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Text(
                "错题本（本地面板）：增删改合并 + 自动捕获入本（可解释、可撤销）；八字段按契约；错题权重公式是「待商量草案·数值勿改」，此处不计算。",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { showAdd = true }) { Text("＋ 添加错题") }
                OutlinedButton(onClick = {
                    // 自动捕获演示：模拟采集侧触发（可解释：来源=采集侧；可撤销）
                    val n = autoIds.size + 1
                    val kp = scene.points.firstOrNull()
                    val auto = MistakeRecord(
                        id = "auto-$n", qid = null,
                        questionText = "自动捕获：${kp?.name ?: "未命名知识点"} 的课堂疑问",
                        wrongAnswer = "-", errorType = "待确认",
                        kpId = kp?.id ?: "", difficulty = "中",
                        firstCause = "自动捕获（采集侧触发）", reviewCount = 0,
                        masteryStatus = "未掌握", score = 0.3f,
                    )
                    records.add(auto); autoIds.add(auto.id)
                }) { Text("自动捕获演示") }
                if (selected.size >= 2) {
                    OutlinedButton(onClick = {
                        val picked = records.filter { it.id in selected }
                        val base = picked.first()
                        val merged = base.copy(
                            questionText = picked.joinToString(" ＋ ") { it.questionText },
                            reviewCount = picked.maxOf { it.reviewCount },
                        )
                        val baseIdx = records.indexOfFirst { it.id == base.id }
                        records.removeAll { it.id in selected }
                        records.add(baseIdx.coerceAtMost(records.size), merged)
                        selected.clear()
                    }) { Text("合并所选（${selected.size}）") }
                }
            }
        }
        items(records, key = { it.id }) { m: MistakeRecord ->
            Card(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(start = 4.dp, top = 4.dp, bottom = 4.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = m.id in selected,
                        onCheckedChange = { c ->
                            if (c) selected.add(m.id) else selected.remove(m.id)
                        },
                    )
                    Column(Modifier.weight(1f)) {
                        Text(m.questionText, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            TagChip("错因 ${m.errorType}")
                            TagChip("知识点 ${m.kpId}")
                            TagChip("难度 ${m.difficulty}")
                            TagChip("复习 ${m.reviewCount} 次")
                            when (m.masteryStatus) {
                                "已掌握" -> TagChip(m.masteryStatus, MaterialTheme.semanticColors.successContainer)
                                "模糊" -> TagChip(m.masteryStatus, MaterialTheme.semanticColors.warningContainer)
                                else -> TagChip(m.masteryStatus, MaterialTheme.semanticColors.errorContainer)
                            }
                            if (m.id in autoIds) TagChip("自动捕获", MaterialTheme.semanticColors.infoContainer)
                        }
                        Text("错答：${m.wrongAnswer} · 掌握度 ${(m.score * 100).toInt()}%",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Column {
                        TextButton(onClick = { editTarget = m }) { Text("编辑") }
                        TextButton(onClick = {
                            if (m.id in autoIds) {
                                records.remove(m); autoIds.remove(m.id); selected.remove(m.id)
                            } else {
                                records.remove(m); selected.remove(m.id)
                            }
                        }) { Text("删除") }
                        if (m.id in autoIds) {
                            TextButton(onClick = {
                                records.remove(m); autoIds.remove(m.id); selected.remove(m.id)
                            }) { Text("撤销捕获") }
                        }
                    }
                }
            }
        }
    }

    if (showAdd) {
        MistakeEditDialog(
            title = "添加错题",
            initial = null,
            onConfirm = { q, err, cause, status ->
                val kp = scene.points.firstOrNull()
                records.add(MistakeRecord(
                    id = "wb-" + (records.size + 1), qid = null, questionText = q,
                    wrongAnswer = "-", errorType = err, kpId = kp?.id ?: "",
                    difficulty = "中", firstCause = cause, reviewCount = 0,
                    masteryStatus = status, score = 0.3f,
                ))
                showAdd = false
            },
            onDismiss = { showAdd = false },
        )
    }
    editTarget?.let { m ->
        MistakeEditDialog(
            title = "编辑错题",
            initial = m,
            onConfirm = { q, err, cause, status ->
                val idx = records.indexOfFirst { it.id == m.id }
                if (idx >= 0) records[idx] = m.copy(questionText = q, errorType = err, firstCause = cause, masteryStatus = status)
                editTarget = null
            },
            onDismiss = { editTarget = null },
        )
    }
}

/** 增/改共用的错题编辑弹窗（本地状态） */
@Composable
private fun MistakeEditDialog(
    title: String,
    initial: MistakeRecord?,
    onConfirm: (q: String, err: String, cause: String, status: String) -> Unit,
    onDismiss: () -> Unit,
) {
    var q by remember { mutableStateOf(initial?.questionText ?: "") }
    var err by remember { mutableStateOf(initial?.errorType ?: "概念错") }
    var cause by remember { mutableStateOf(initial?.firstCause ?: "") }
    var status by remember { mutableStateOf(initial?.masteryStatus ?: "未掌握") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                OutlinedTextField(q, { q = it }, label = { Text("题干") }, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(err, { err = it }, label = { Text("错误类型（概念错/计算错/审题错/漏步/表达不清）") }, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(cause, { cause = it }, label = { Text("首次错因") }, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("未掌握", "模糊", "已掌握").forEach { s ->
                        FilterChip(selected = status == s, onClick = { status = s }, label = { Text(s) })
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(q.trim(), err.trim(), cause.trim(), status) }) { Text("保存") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

// ---- ⑤ 跨设备接续：显式确认 ----------------------------------------------
@Composable
private fun HandoffTab(bridge: StudyFlowBridgeImpl, scope: kotlinx.coroutines.CoroutineScope) {
    var task by remember { mutableStateOf("") }
    var confirmed by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<HandoffResult?>(null) }
    var busy by remember { mutableStateOf(false) }

    LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            SectionCard(title = "跨设备接续（须显式确认，不自动同步）") {
                OutlinedTextField(value = task, onValueChange = { task = it }, label = { Text("当前任务状态（JSON/描述）") }, modifier = Modifier.fillMaxWidth(), minLines = 2)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    androidx.compose.material3.Checkbox(checked = confirmed, onCheckedChange = { confirmed = it })
                    Text("我确认将此任务接续到其他设备", style = MaterialTheme.typography.labelSmall)
                }
                Button(onClick = {
                    busy = true
                    scope.launch { result = bridge.crossDevice.handoff(task); busy = false }
                }, enabled = confirmed && task.isNotBlank()) { Text("发起接续") }
                Text("本轮为 Mock（未接真机 OPPO 互联），结果标记降级；真实通道后置。", style = MaterialTheme.typography.labelSmall)
            }
        }
        item {
            Column {
                if (busy) StudyFlowProgressIndicator()
                result?.let { r ->
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp)) {
                            Text(if (r.ok) "接续成功（Mock）" else "接续失败", style = MaterialTheme.typography.titleSmall)
                            Text("通道：${r.via}", style = MaterialTheme.typography.bodySmall)
                            Text("时间：${r.timestamp}", style = MaterialTheme.typography.labelSmall)
                            if (r.degraded) TagChip("降级 · 未接真机", MaterialTheme.semanticColors.warningContainer)
                        }
                    }
                }
            }
        }
    }
}
