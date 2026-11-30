package ernest.airc

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
fun ApkInspectionPanel(state: ApkInspectionState, onCancel: (() -> Unit)? = null) {
    if (state.busy) {
        LinearProgressIndicator(Modifier.fillMaxWidth()); Text("正在读取 APK 信息与摘要")
        state.total?.let { Text(managementTransferProgress(state.bytes, it), color = RemoteColors.Secondary) }
        onCancel?.let { OutlinedButton(it, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = MaterialTheme.shapes.small) { Text("取消 APK 解析") } }
    }
    if (state.phase == "cancelled") Text("APK 解析已取消，原文件保留。", color = RemoteColors.Secondary)
    state.error?.let { Text(it, color = RemoteColors.Warning) }
    state.info?.let { info ->
        HorizontalDivider(color = RemoteColors.Divider)
        SectionTitle("APK 信息", "仅解析，不安装或更新应用。")
        InfoRow("目标文件", "${fileRootTitle(info.root)}/${info.path}")
        ApkMetadataRows(info.packageName, info.versionName, info.versionCode, info.minSdk, info.abis, info.sizeBytes, info.sha256)
        info.split?.let { InfoRow("拆分包", it) }
        if (info.signatures.isEmpty()) Text("没有读取到已识别的签名记录。", color = RemoteColors.Secondary)
        info.signatures.forEach { signature ->
            InfoRow("签名方案", signature.scheme)
            signature.certificateSha256.forEach { InfoRow("声明证书 SHA-256", it) }
            if (!signature.certificateExtractionSupported) Text("此方案的证书指纹解析尚未支持。", color = RemoteColors.Secondary)
        }
        Text("证书指纹仅从 APK 声明读取，此步骤未验证签名真伪或文件可安装性。", color = RemoteColors.Secondary)
    }
}

@Composable
fun ApkMetadataRows(
    packageName: String,
    versionName: String?,
    versionCode: Long,
    minSdk: Int?,
    abis: List<String>,
    sizeBytes: Long,
    sha256: String,
) {
    InfoRow("包名", packageName)
    InfoRow("版本", "${versionName ?: "未读取名称"} ($versionCode)")
    minSdk?.let { InfoRow("最低 Android API", it.toString()) }
    if (abis.isNotEmpty()) InfoRow("适用架构", abis.joinToString())
    InfoRow("大小", managementFileSize(sizeBytes))
    InfoRow("SHA-256", sha256)
}
