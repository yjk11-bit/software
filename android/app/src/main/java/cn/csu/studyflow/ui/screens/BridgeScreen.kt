package cn.csu.studyflow.ui.screens

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Create
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * Bridge 五能力采集入口壳。
 *
 * 当前实现（S4 第一阶段）：
 * - 相机：系统 Intent (ACTION_IMAGE_CAPTURE)，自动路由到系统相机应用
 * - 麦克风：占位（点击提示"语音模块即将上线"）
 * - 文件：系统文件选择器 (ACTION_OPEN_DOCUMENT)，支持 PDF/DOC/图片
 * - 剪藏：占位（点击提示"剪藏能力即将上线"）
 * - OCR：占位（点击提示"OCR 识别即将上线"）
 *
 * 每个能力独立卡片，48dp 触控高度，含 contentDescription，单色图标不依赖颜色编码。
 * 相机与文件选择器走 ActivityResult 标准 API，不引入 CameraX 等第三方依赖。
 */
@Composable
fun BridgeScreen(
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current

    // 相机 Intent
    val cameraLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicturePreview(),
    ) { bitmap ->
        if (bitmap != null) {
            Toast.makeText(context, "已拍摄（${bitmap.width}×${bitmap.height}），在后续版本中接入识别与入库。", Toast.LENGTH_SHORT).show()
        }
    }

    // 文件选择器
    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) {
            // 持久化读权限
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
            val name = uri.lastPathSegment ?: uri.toString()
            Toast.makeText(context, "已选择：$name，在后续版本中接入导入与分块。", Toast.LENGTH_SHORT).show()
        }
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "bridge:title") {
            Column {
                Text("采集工坊", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "五种资料入口；部分能力将在后续版本逐步开放。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        item(key = "bridge:camera") {
            BridgeEntryCard(
                title = "拍照录入",
                detail = "拍摄课件、板书或手写笔记，自动识别入库",
                icon = Icons.Filled.Add,
                available = true,
                onClick = {
                    try {
                        cameraLauncher.launch(null)
                    } catch (_: ActivityNotFoundException) {
                        Toast.makeText(context, "未找到相机应用", Toast.LENGTH_SHORT).show()
                    }
                },
            )
        }
        item(key = "bridge:file") {
            BridgeEntryCard(
                title = "文件导入",
                detail = "导入 PDF、Word 文档或图片，自动分块检索",
                icon = Icons.Filled.Star,
                available = true,
                onClick = {
                    try {
                        filePickerLauncher.launch(arrayOf(
                            "application/pdf",
                            "application/msword",
                            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                            "image/*",
                            "text/plain",
                        ))
                    } catch (_: ActivityNotFoundException) {
                        Toast.makeText(context, "未找到文件管理器", Toast.LENGTH_SHORT).show()
                    }
                },
            )
        }
        item(key = "bridge:mic") {
            BridgeEntryCard(
                title = "语音录入",
                detail = "语音转文字记录，点击录音即可开始",
                icon = Icons.Filled.Create,
                available = false,
                onClick = {
                    Toast.makeText(context, "语音模块即将上线", Toast.LENGTH_SHORT).show()
                },
                comingSoon = true,
            )
        }
        item(key = "bridge:clip") {
            BridgeEntryCard(
                title = "网页剪藏",
                detail = "保存网页节选与引用信息，自动关联课程",
                icon = Icons.Filled.Edit,
                available = false,
                onClick = {
                    Toast.makeText(context, "剪藏能力即将上线", Toast.LENGTH_SHORT).show()
                },
                comingSoon = true,
            )
        }
        item(key = "bridge:ocr") {
            BridgeEntryCard(
                title = "OCR 识别",
                detail = "从已有图片中提取文字，校正后入库",
                icon = Icons.Filled.List,
                available = false,
                onClick = {
                    Toast.makeText(context, "OCR 识别即将上线", Toast.LENGTH_SHORT).show()
                },
                comingSoon = true,
            )
        }
    }
}

@Composable
private fun BridgeEntryCard(
    title: String,
    detail: String,
    icon: ImageVector,
    available: Boolean,
    onClick: () -> Unit,
    comingSoon: Boolean = false,
) {
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = if (available) {
            CardDefaults.cardColors()
        } else {
            CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
            )
        },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 72.dp)
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                icon,
                contentDescription = title,
                modifier = Modifier.size(28.dp),
                tint = if (available) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
            )
            Spacer(Modifier.size(16.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = if (available) MaterialTheme.colorScheme.onSurface
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (comingSoon) {
                        Spacer(Modifier.size(8.dp))
                        Text(
                            text = "即将上线",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.tertiary,
                            modifier = Modifier
                                .background(
                                    MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.6f),
                                    RoundedCornerShape(4.dp),
                                )
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    text = detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}