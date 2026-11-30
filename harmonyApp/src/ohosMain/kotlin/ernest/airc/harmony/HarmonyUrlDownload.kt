package ernest.airc.harmony

import androidx.compose.runtime.*
import ernest.airc.*

private val downloadAddress = Regex(
    """https?://(?:\[[0-9a-f:.]+\]|[a-z0-9.-]+)(?::([0-9]{1,5}))?(?:[/?#].*)?""",
    RegexOption.IGNORE_CASE,
)

internal fun parseHarmonyDownloadAddress(value: String): DownloadAddress? {
    if (value.length > 8192) return null
    val address = value.trim()
    if (address.any { it.isWhitespace() || it.isISOControl() || it == '\\' }) return null
    val match = downloadAddress.matchEntire(address) ?: return null
    val port = match.groupValues[1]
    if (port.isNotEmpty() && port.toIntOrNull()?.let { it in 1..65535 } != true) return null
    val path = address.substringAfter("://").substringBefore('?').substringBefore('#')
    val name = path.substringAfterLast('/', "")
    return DownloadAddress(name.takeIf { '%' !in it && validTargetFileName(it) }.orEmpty())
}

@Composable
internal fun HarmonyUrlDownload(
    controller: UrlDownloadController,
    state: UrlDownloadState,
    available: Boolean,
    metadataAvailable: Boolean,
    session: String?,
    tasksOnly: Boolean,
) {
    val scope = rememberCoroutineScope()
    LaunchedEffect(state.url, metadataAvailable, tasksOnly) {
        if (!tasksOnly) controller.inspect(metadataAvailable)
    }
    DisposableEffect(controller) { onDispose { controller.confirmOverwrite(false) } }
    UrlDownloadPanel(
        state, available, controller.validUrl(state.url), controller::editUrl, controller::editName,
        onStart = { controller.start(available) }, onCancel = controller::cancel,
        onDefaultDirectory = { controller.directory("downloads", "") },
        conflictActions = UrlDownloadConflictActions(
            rename = { controller.renameConflict(it, available) },
            overwrite = { controller.start(available, overwrite = true) },
            dismiss = controller::dismissConflict,
            confirmOverwrite = controller::confirmOverwrite,
        ),
        tasksOnly = tasksOnly,
    ) { done ->
        val picker = remember(scope, session) {
            FileBrowserController(scope, HarmonyTransport) { _, _ -> error("No file browser target") }.also {
                it.selectRoot(state.root)
            }
        }
        val directory by picker.state.collectAsState()
        val canBrowse = available && session != null
        LaunchedEffect(canBrowse, directory.root) { if (canBrowse) picker.refresh(true) }
        DisposableEffect(picker) { onDispose { picker.clear() } }
        FileBrowserPanel(
            directory, canBrowse,
            onRefresh = { picker.refresh(canBrowse) },
            onParent = { picker.parent(canBrowse) },
            onMore = { picker.more(canBrowse) },
            onEnter = { picker.enter(it, canBrowse) },
            onInspect = {},
            onRoot = picker::selectRoot,
            onNavigate = { picker.ancestor(it, canBrowse) },
            onSelectDirectory = {
                controller.directory(directory.root, directory.path)
                done()
            },
            selectionDeviceKey = session,
            taskTools = emptySet(),
        )
    }
}
