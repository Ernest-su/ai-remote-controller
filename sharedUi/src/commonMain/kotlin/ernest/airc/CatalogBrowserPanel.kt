package ernest.airc

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

data class CatalogBrowserState(
    val address: String = "", val catalog: AppCatalog? = null, val selectedUrl: String? = null,
    val recent: List<String> = emptyList(), val busy: Boolean = false, val bytes: Long = 0,
    val total: Long? = null, val error: String? = null,
)

@Composable
fun CatalogInstallPreparation(
    checksum: String,
    available: Boolean,
    busy: Boolean,
    connectionKey: String? = null,
    onPrepare: (Boolean) -> Unit,
) {
    val destination = listOf(checksum, connectionKey)
    var owner by rememberSaveable { mutableStateOf(destination) }
    var replace by rememberSaveable { mutableStateOf(false) }
    val replaceAllowed = owner == destination && replace
    LaunchedEffect(destination) {
        if (owner != destination) {
            replace = false
            owner = destination
        }
    }
    ToggleSettingRow("允许覆盖安装现有应用", replaceAllowed, !busy, checkbox = true) {
        owner = destination
        replace = it
    }
    Button(
        onClick = { onPrepare(replaceAllowed) },
        enabled = available && !busy,
        shape = MaterialTheme.shapes.small,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("catalog-install"),
    ) {
        Text("准备安装并运行")
    }
}

@Composable
fun CatalogTransferStatus(
    busy: Boolean,
    message: String?,
    error: String?,
    cancelLabel: String,
    onCancel: () -> Unit,
) {
    if (!busy && message == null && error == null) return
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        message?.let { Text(it, color = RemoteColors.Secondary) }
        error?.let { ManagementMessage(it, error = true) }
        if (busy) {
            OutlinedButton(
                onCancel,
                shape = MaterialTheme.shapes.small,
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text(cancelLabel) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CatalogBrowserPanel(
    state: CatalogBrowserState, busy: Boolean, onAddress: (String) -> Unit, onLoad: (String) -> Unit,
    onRemoveRecent: (String) -> Unit, onCancel: () -> Unit, onScan: (() -> Unit)? = null,
    onDownload: ((CatalogApp) -> Unit)? = null, onApkAddress: ((String) -> Unit)? = null, statusMessage: String? = null, contentIdentity: String? = null,
    icon: @Composable (String) -> Unit = { Icon(ManagementIcons.Apps, null, Modifier.size(48.dp), tint = RemoteColors.Secondary) },
    additionalContent: LazyListScope.() -> Unit = {},
) {
    var recentOpen by remember { mutableStateOf(false) }
    var category by rememberSaveable(state.selectedUrl) { mutableIntStateOf(-1) }
    var query by rememberSaveable { mutableStateOf("") }
    val listState = rememberLazyListState()
    val contentKey = remember(contentIdentity, state.selectedUrl, state.catalog, state.error) {
        "${contentIdentity}|${state.selectedUrl}|${state.catalog.hashCode()}|${state.error}"
    }
    var shownContent by rememberSaveable { mutableStateOf(contentKey) }
    LaunchedEffect(contentKey) {
        if (shownContent != contentKey) { listState.scrollToItem(0); shownContent = contentKey }
    }
    LazyColumn(Modifier.fillMaxSize().imePadding().testTag("app-catalog-page"),
        state = listState, contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("从网址添加应用", style = MaterialTheme.typography.titleMedium)
                Text(if (onScan == null) "输入应用列表地址。" else "输入 APK 或应用列表地址，也可扫描二维码。", style = MaterialTheme.typography.bodyMedium, color = RemoteColors.Secondary)
                OutlinedTextField(state.address, onAddress, label = { Text(if (onScan == null) "应用列表地址" else "APK / 应用列表地址") },
                    enabled = !busy, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("catalog-address"))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button({ onLoad(state.address) }, enabled = !busy && state.address.isNotBlank(), shape = MaterialTheme.shapes.small, modifier = Modifier.heightIn(min = 48.dp).testTag("catalog-load")) { Text("读取地址") }
                    onApkAddress?.let { download ->
                        OutlinedButton({ download(state.address) }, enabled = !busy && state.address.isNotBlank(),
                            shape = MaterialTheme.shapes.small, modifier = Modifier.heightIn(min = 48.dp)) { Text("下载 APK 地址") }
                    }
                    onScan?.let { scan -> OutlinedButton(scan, enabled = !busy, shape = MaterialTheme.shapes.small, modifier = Modifier.heightIn(min = 48.dp)) { Text("扫描二维码") } }
                    OutlinedButton({ recentOpen = !recentOpen }, enabled = !busy && state.recent.isNotEmpty(), shape = MaterialTheme.shapes.small, modifier = Modifier.heightIn(min = 48.dp)) { Text("最近列表（${state.recent.size}）") }
                }
                if (recentOpen) state.recent.forEach { url ->
                    Surface(color = RemoteColors.Surface, shape = MaterialTheme.shapes.small) {
                        Row(Modifier.fillMaxWidth()) {
                            TextButton({ recentOpen = false; onLoad(url) }, enabled = !busy, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) { Text(url) }
                            IconButton({ onRemoveRecent(url) }, enabled = !busy, modifier = Modifier.size(48.dp)) { Icon(ManagementIcons.Close, "移除列表 $url", Modifier.size(24.dp)) }
                        }
                    }
                }
                if (state.busy) {
                    val progress = if (state.bytes > 0) " · ${managementTransferProgress(state.bytes, state.total)}" else ""
                    CatalogTransferStatus(true, "正在读取地址$progress", null, "取消读取", onCancel)
                }
                state.error?.let { Text(it, color = RemoteColors.Warning) }
                statusMessage?.let { Text(it, color = RemoteColors.Secondary) }
            }
        }
        additionalContent()
        state.catalog?.let { catalog ->
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(catalog.name, style = MaterialTheme.typography.titleMedium)
                    Text("当前列表：${state.selectedUrl ?: "二维码内容"}", style = MaterialTheme.typography.bodySmall, color = RemoteColors.Secondary)
                    OutlinedTextField(query, { query = it }, label = { Text("搜索名称或包名") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(category == -1, { category = -1 }, { Text("全部") }, modifier = Modifier.heightIn(min = 48.dp))
                        catalog.categories.forEachIndexed { index, value -> FilterChip(category == index, { category = index }, { Text(value.name) }, modifier = Modifier.heightIn(min = 48.dp)) }
                    }
                }
            }
            val rows = catalog.categories.filterIndexed { index, _ -> category == -1 || category == index }
                .flatMap { group -> group.apps.map { group.name to it } }.filter { (_, app) -> app.name.contains(query, true) || app.packageName.contains(query, true) }
            if (rows.isEmpty()) item { Text("此分类暂无匹配的应用", color = RemoteColors.Secondary) }
            itemsIndexed(rows) { _, (group, app) ->
                Surface(color = RemoteColors.Surface, shape = MaterialTheme.shapes.small) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            icon(app.icon)
                            Column(Modifier.weight(1f)) {
                                Text(app.name, style = MaterialTheme.typography.titleMedium)
                                Text(app.packageName, style = MaterialTheme.typography.bodySmall, color = RemoteColors.Secondary)
                            }
                        }
                        Text("$group · ${app.versionName} (${app.versionCode}) · ${managementFileSize(app.sizeBytes)}", color = RemoteColors.Secondary)
                        Text(app.description, style = MaterialTheme.typography.bodyMedium)
                        Text("最低 Android API ${app.minSdk} · ${app.abis.joinToString()}", color = RemoteColors.Secondary)
                        if (onDownload != null) OutlinedButton({ onDownload(app) }, enabled = !busy,
                            shape = MaterialTheme.shapes.small, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("下载 ${app.name}") }
                    }
                }
            }
        }
        if (state.catalog == null && !state.busy) item { Text("添加一个符合应用库格式的列表地址，即可按分类浏览应用。", color = RemoteColors.Secondary) }
    }
}
