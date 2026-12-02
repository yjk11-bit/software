package cn.csu.studyflow.ui.state

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/** 统一页面状态骨架；Loading 使用静态占位，不创建循环动画。 */
@Composable
fun <T> PageStateContent(
    state: PageState<T>,
    onRetry: () -> Unit,
    onEmptyAction: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable (T) -> Unit,
) {
    Box(modifier = modifier.fillMaxSize()) {
        when (state) {
            PageState.Loading -> LoadingSkeleton()
            is PageState.Content -> content(state.data)
            is PageState.Empty -> CenteredState(
                title = state.title,
                detail = state.detail,
                actionLabel = state.actionLabel,
                onAction = onEmptyAction,
            )
            is PageState.Error<*> -> RetainedOrFullState(
                title = "内容暂时不可用",
                detail = state.message,
                cached = state.cached,
                actionLabel = "重试",
                onAction = onRetry,
                content = content,
            )
            is PageState.Offline<*> -> RetainedOrFullState(
                title = "当前处于离线状态",
                detail = state.detail,
                cached = state.cached,
                actionLabel = "重新连接",
                onAction = onRetry,
                content = content,
            )
        }
    }
}

@Composable
private fun <T> RetainedOrFullState(
    title: String,
    detail: String,
    cached: Any?,
    actionLabel: String,
    onAction: () -> Unit,
    content: @Composable (T) -> Unit,
) {
    if (cached == null) {
        CenteredState(title, detail, actionLabel, onAction)
        return
    }
    Column(Modifier.fillMaxSize()) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                    Text(detail, style = MaterialTheme.typography.bodySmall)
                }
                Spacer(Modifier.width(8.dp))
                OutlinedButton(onClick = onAction, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(actionLabel)
                }
            }
        }
        Box(Modifier.weight(1f)) {
            @Suppress("UNCHECKED_CAST")
            content(cached as T)
        }
    }
}

@Composable
private fun CenteredState(
    title: String,
    detail: String,
    actionLabel: String,
    onAction: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(
            detail,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(20.dp))
        Button(onClick = onAction, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(actionLabel)
        }
    }
}

@Composable
private fun LoadingSkeleton() {
    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        repeat(4) { index ->
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.fillMaxWidth().height(if (index == 0) 156.dp else 88.dp),
            ) {}
        }
        Text(
            "正在整理内容…",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
