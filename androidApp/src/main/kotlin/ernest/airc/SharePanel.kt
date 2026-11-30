package ernest.airc

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import kotlinx.coroutines.*

@Composable
internal fun SharePanel(share: IncomingShare, state: RemoteUiState, model: RemoteViewModel,
    onClose: () -> Unit, onDevices: () -> Unit, fileFormsAvailable: Boolean, openFileForm: (String) -> Unit, onInput: () -> Unit) {
    val scope = rememberCoroutineScope()
    var reading by remember(share.id) { mutableStateOf(false) }
    var error by remember(share.id) { mutableStateOf<String?>(null) }
    val input by model.tvInput.state.collectAsState()
    val download by model.urlDownloads.state.collectAsState()
    val transfer by model.transfers.state.collectAsState()
    val batch by model.batchTransfers.state.collectAsState()
    val target = state.history.find { it.id == state.selected }?.visibleName
    val text = share.text
    IncomingShareDialog(
        targetName = target ?: "当前连接设备".takeIf { state.connected },
        text = text,
        error = share.error,
        onClose = onClose,
        onDevices = onDevices,
        onRemove = { model.discardShare(); onClose() },
        onDownload = text?.takeIf(::validDownloadUrl)?.let { url ->
            { model.urlDownloads.editUrl(url.trim()); openFileForm("url") }
        },
        downloadEnabled = fileFormsAvailable && !transfer.running && !download.busy,
        onInput = { text?.let(model.tvInput::edit); onInput() },
        inputEnabled = !input.busy,
    ) {
        share.uri?.let { uri ->
            ActionButton("准备上传文件", fileFormsAvailable && !reading && !uploadSubmissionBlocked(transfer, batch)) {
                reading = true
                error = null
                scope.launch {
                    try {
                        if (model.prepareSharedUpload(share.id, uri)) openFileForm("upload")
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        error = failure.message ?: "无法读取分享文件。"
                    } finally {
                        reading = false
                    }
                }
            }
        }
        if (reading) LinearProgressIndicator(Modifier.fillMaxWidth())
        error?.let { Text(it, color = RemoteColors.Warning) }
    }
}
