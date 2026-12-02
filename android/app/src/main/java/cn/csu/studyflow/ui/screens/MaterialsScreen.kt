package cn.csu.studyflow.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import cn.csu.studyflow.data.local.CorrectionState
import cn.csu.studyflow.data.model.Scene

/** 资料一级页：保留 LibraryScreen 的资料库 / 错题本二级 Tab 与原有业务。 */
@Composable
fun MaterialsScreen(
    scene: Scene,
    sub: String,
    corrections: CorrectionState,
    onSubChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxSize()) {
        Text(
            text = "资料",
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
        )
        LibraryScreen(
            scene = scene,
            sub = sub,
            corrections = corrections,
            onSubChange = onSubChange,
        )
    }
}
