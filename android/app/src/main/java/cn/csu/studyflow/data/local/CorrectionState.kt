package cn.csu.studyflow.data.local

import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.Composable
import cn.csu.studyflow.data.model.Chunk

/**
 * 块级修正的本地状态容器（A3/A4/A14）。
 *
 * 契约铁律③：confidence < 0.8 的块标黄，允许人工「可检查可修正」。
 * 修正只落本地内存/广播状态（S4 壳，不写后端），但必须：
 *  - 真正替换 [Chunk.text] 的显示文本（不是只加一个徽标）；
 *  - 可撤销：保存修正前原文，点「撤销」恢复；
 *  - 跨页可见：章节导航 / 资料库 / 溯源详情共享同一份状态；
 *  - 配置变更存活：用 rememberSaveable + Saver 持久化 map/set。
 *
 * 不编造实测数据；所有编辑都是用户本地行为。
 */
class CorrectionState internal constructor(
    val edits: androidx.compose.runtime.snapshots.SnapshotStateMap<String, String>,
    val corrected: androidx.compose.runtime.snapshots.SnapshotStateList<String>,
) {
    /** 取展示文本：若用户改过则显示改后文本，否则原文 */
    fun displayText(chunk: Chunk): String = edits[chunk.id] ?: chunk.text

    /** 是否已修正（含文本改动或仅标记确认） */
    fun isCorrected(id: String): Boolean = id in corrected

    /** 是否有可撤销的原文 */
    fun hasEdit(id: String): Boolean = edits.containsKey(id)

    /** 提交一次文本修正；记录修正前原文以便撤销 */
    fun correct(id: String, original: String, newText: String) {
        if (newText != original) edits[id] = newText
        if (id !in corrected) corrected.add(id)
    }

    /** 只确认（不改文本）：低置信块人工确认无误 */
    fun acknowledge(id: String) {
        if (id !in corrected) corrected.add(id)
    }

    /** 撤销：删掉编辑（恢复 chunk.text 原文），并去掉修正标记 */
    fun undo(id: String) {
        edits.remove(id)
        corrected.removeAll { it == id }
    }

    companion object {
        // 注意：不能用 mapSaver 直接存普通 Map——mapSaver 底层走 listSaver，
        // 返回的 LinkedHashMap 不在 canBeSaved 白名单里，运行时会抛 "item can't be saved"。
        // 这里编码成 ArrayList<String>（"id\u0000text" 对）+ ArrayList<String>（修正 id 集）。
        val Saver = listSaver<CorrectionState, Any>(
            save = { state ->
                val pairs = state.edits.toMap().map { (k, v) -> "$k\u0000$v" }
                listOf(ArrayList(pairs), ArrayList(state.corrected.toSet()))
            },
            restore = { list ->
                @Suppress("UNCHECKED_CAST")
                val pairs = (list.getOrNull(0) as? List<String>) ?: emptyList()
                @Suppress("UNCHECKED_CAST")
                val corrected = (list.getOrNull(1) as? List<String>) ?: emptyList()
                CorrectionState(
                    mutableStateMapOf<String, String>().apply {
                        pairs.forEach { p ->
                            val i = p.indexOf('\u0000')
                            if (i > 0) put(p.substring(0, i), p.substring(i + 1))
                        }
                    },
                    mutableStateListOf<String>().apply { addAll(corrected) },
                )
            },
        )
    }
}

@Composable
fun rememberCorrectionState(): CorrectionState = rememberSaveable(saver = CorrectionState.Saver) {
    CorrectionState(mutableStateMapOf(), mutableStateListOf())
}
