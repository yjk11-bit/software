package cn.csu.studyflow.ui.state

/**
 * 关键页面的统一状态。Error / Offline 可携带最后一次成功内容，
 * 使网络失败或离线只更新提示，不清空用户正在阅读的内容。
 */
sealed interface PageState<out T> {
    data object Loading : PageState<Nothing>

    data class Content<T>(val data: T) : PageState<T>

    data class Empty(
        val title: String,
        val detail: String,
        val actionLabel: String,
    ) : PageState<Nothing>

    data class Error<T>(
        val message: String,
        val cached: T? = null,
    ) : PageState<T>

    data class Offline<T>(
        val detail: String = "当前离线，仍可查看已加载内容",
        val cached: T? = null,
    ) : PageState<T>
}
