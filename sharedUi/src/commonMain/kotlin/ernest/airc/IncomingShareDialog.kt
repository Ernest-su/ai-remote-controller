package ernest.airc

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
fun IncomingShareDialog(
    targetName: String?,
    text: String?,
    error: String?,
    onClose: () -> Unit,
    onDevices: () -> Unit,
    onRemove: () -> Unit,
    onDownload: (() -> Unit)?,
    downloadEnabled: Boolean,
    onInput: () -> Unit,
    inputEnabled: Boolean,
    fileContent: @Composable ColumnScope.() -> Unit,
) {
    ManagementDialog("分享至电视", "incoming-share-dialog", onClose) {
        Text("目标电视：${targetName ?: "尚未连接"}")
        TextButton(onDevices, modifier = Modifier.heightIn(min = 48.dp)) { Text("选择或连接电视") }
        error?.let { ManagementMessage(it, error = true) }
        if (text != null) {
            Text(text.take(1000), color = RemoteColors.Secondary)
            onDownload?.let { ActionButton("用此地址下载到电视", downloadEnabled, it) }
            ActionButton("作为电视输入编辑", inputEnabled, onInput)
        }
        fileContent()
        Text("分享只填入内容，不自动下载、上传或播放。", color = RemoteColors.Secondary)
        TextButton(onRemove, modifier = Modifier.heightIn(min = 48.dp)) { Text("移除分享内容") }
    }
}

@Composable
fun PendingShareButton(onOpen: () -> Unit) {
    ManagementIconButton(ManagementIcons.File, "待处理的分享", tag = "pending-share", action = onOpen)
}
