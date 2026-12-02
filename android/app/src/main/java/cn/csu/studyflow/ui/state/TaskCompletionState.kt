package cn.csu.studyflow.ui.state

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue

/** 首页今日任务的共享完成状态；以不可变 Set 替换触发 Compose 重组。 */
class TaskCompletionState(initialCompleted: Set<String> = emptySet()) {
    private var ids by mutableStateOf(initialCompleted.toSet())

    val completedIds: Set<String>
        get() = ids

    fun toggle(id: String) {
        if (isCompleted(id)) undo(id) else complete(id)
    }

    fun complete(id: String) {
        if (id !in ids) ids = ids + id
    }

    fun undo(id: String) {
        if (id in ids) ids = ids - id
    }

    fun isCompleted(id: String): Boolean = id in ids

    companion object {
        /** 只保存 Bundle 可承载的字符串列表，不依赖 SnapshotStateSet。 */
        val Saver = listSaver<TaskCompletionState, String>(
            save = { state -> state.completedIds.sorted() },
            restore = { saved -> TaskCompletionState(saved.toSet()) },
        )
    }
}

@Composable
fun rememberTaskCompletionState(): TaskCompletionState =
    rememberSaveable(saver = TaskCompletionState.Saver) {
        TaskCompletionState()
    }
