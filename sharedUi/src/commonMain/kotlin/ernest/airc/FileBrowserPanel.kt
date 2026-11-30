package ernest.airc

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun BindFileSelectionBack(handler: MutableState<(() -> Unit)?>, active: Boolean, cancel: () -> Unit) {
    val currentCancel by rememberUpdatedState(cancel)
    DisposableEffect(handler, active) {
        handler.value = if (active) ({ currentCancel() }) else null
        onDispose { handler.value = null }
    }
}

private val LocalFileTaskBack = staticCompositionLocalOf<MutableState<List<() -> Unit>>?> { null }

@Composable
internal fun FileTaskBackHandler(active: Boolean, dismiss: () -> Unit) {
    val handlers = LocalFileTaskBack.current
    val currentDismiss by rememberUpdatedState(dismiss)
    DisposableEffect(handlers, active) {
        if (!active || handlers == null) return@DisposableEffect onDispose {}
        val action: () -> Unit = { currentDismiss() }
        handlers.value = handlers.value + action
        onDispose { handlers.value = handlers.value - action }
    }
}

@Composable
fun FileBrowserPanel(state: FileBrowserState, available: Boolean, onRefresh: () -> Unit, onParent: () -> Unit,
    onMore: () -> Unit, onEnter: (TargetFileEntry) -> Unit, onInspect: (TargetFileEntry) -> Unit,
    onRoot: ((String) -> Unit)? = null, onDelete: ((TargetFileEntry) -> Unit)? = null,
    onMedia: ((TargetFileEntry) -> Unit)? = null, onDownload: ((TargetFileEntry) -> Unit)? = null,
    onApk: ((TargetFileEntry) -> Unit)? = null, onCreateDirectory: ((String) -> Unit)? = null,
    apkInstallationAvailable: Boolean = false, onText: ((TargetFileEntry) -> Unit)? = null, onRename: ((TargetFileEntry, String) -> Unit)? = null,
    directoryAvailable: Boolean = available, onNavigate: ((String) -> Unit)? = null,
    unavailableMessage: String = "请连接支持文件工具的目标服务。",
    operationSection: String = "upload", operationActive: Boolean = false,
    thumbnail: (@Composable (TargetFileEntry, Modifier) -> Unit)? = null,
    previewContent: (@Composable (TargetFileEntry) -> Unit)? = null,
    onSelectDirectory: (() -> Unit)? = null,
    taskSections: List<String> = emptyList(),
    taskGroups: List<FileTaskGroup> = groupFileTaskSections(taskSections),
    onDownloadSelected: ((List<String>, BatchDownloadMode) -> Unit)? = null,
    batchDownloadEnabled: Boolean = available,
    batchFolderExport: Boolean = true,
    selectionDeviceKey: String? = null,
    selectionBackHandler: @Composable (Boolean, () -> Unit) -> Unit = { _, _ -> },
    taskTools: Set<String> = setOf("upload", "url", "tasks", "storage", "apk"),
    taskFeedbacks: List<FileTaskFeedback> = emptyList(),
    requestedFileForm: String? = null, onFileFormOpened: () -> Unit = {},
    transfer: @Composable ColumnScope.(String) -> Unit = {}) {
    var dismissedNoticeIds by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var renameOriginal by rememberSaveable(state.root, state.path, selectionDeviceKey) { mutableStateOf<String?>(null) }
    var renameDraft by rememberSaveable(state.root, state.path, selectionDeviceKey) { mutableStateOf("") }
    var pickingApk by rememberSaveable(selectionDeviceKey) { mutableStateOf(false) }
    var previewName by rememberSaveable(state.root, state.path, selectionDeviceKey) { mutableStateOf<String?>(null) }
    fun canPreview(entry: TargetFileEntry): Boolean = previewContent != null && filePreviewKind(entry) != null
    fun openPreview(entry: TargetFileEntry) { previewName = entry.name }
    var fullConfirmation by remember(selectionDeviceKey) { mutableStateOf(false) }
    var query by rememberSaveable(state.root, state.path) { mutableStateOf("") }
    var sort by rememberSaveable { mutableStateOf("name") }
    var grid by rememberSaveable { mutableStateOf(false) }
    var categoryName by rememberSaveable(state.root,state.path) { mutableStateOf(FileCategory.ALL.name) }
    val category=FileCategory.valueOf(categoryName)
    var showHidden by rememberSaveable { mutableStateOf(false) }
    var filterMenu by remember { mutableStateOf(false) }
    val selectionScope = listOf(selectionDeviceKey, state.root, state.path)
    var selectionOwner by rememberSaveable { mutableStateOf(selectionScope) }
    var multiSelect by rememberSaveable(selectionDeviceKey, state.root, state.path) { mutableStateOf(false) }
    var chosenDownloads by rememberSaveable(selectionDeviceKey, state.root, state.path) { mutableStateOf(emptyList<String>()) }
    var downloadChoice by rememberSaveable(selectionDeviceKey, state.root, state.path) { mutableStateOf(false) }
    var pendingDownloads by rememberSaveable(selectionDeviceKey, state.root, state.path) { mutableStateOf(emptyList<String>()) }
    fun selectableDownload(entry: TargetFileEntry) = entry.kind == "file" && !entry.isSymbolicLink && validBatchArchiveName(entry.name)
    val selectedDownloads = (if (selectionOwner == selectionScope) chosenDownloads else emptyList()).filter { name -> state.entries.any { it.name == name && selectableDownload(it) } }
    fun toggleDownload(entry: TargetFileEntry) {
        if (!selectableDownload(entry)) return
        chosenDownloads = if (entry.name in chosenDownloads) chosenDownloads - entry.name else (chosenDownloads + entry.name).take(32)
    }
    fun exitSelection() { multiSelect = false; chosenDownloads = emptyList() }
    var selectedName by rememberSaveable(state.root, state.path, selectionDeviceKey) { mutableStateOf<String?>(null) }
    var sortMenu by remember { mutableStateOf(false) }
    var showDirectory by rememberSaveable(state.root, state.path) { mutableStateOf(false) }
    var showTools by rememberSaveable { mutableStateOf(false) }
    val taskBackHandlers = remember { mutableStateOf(emptyList<() -> Unit>()) }
    var toolSection by rememberSaveable { mutableStateOf(operationSection) }
    var selectedTaskType by rememberSaveable { mutableStateOf(FileTaskType.UPLOAD.name) }
    val activeTaskType=taskGroups.firstOrNull {it.type.name==selectedTaskType && it.count>0}?.type
        ?: taskGroups.firstOrNull {it.count>0}?.type ?: FileTaskType.UPLOAD
    LaunchedEffect(activeTaskType) { selectedTaskType=activeTaskType.name }
    var inspectedName by rememberSaveable(state.root, state.path, selectionDeviceKey) { mutableStateOf<String?>(null) }
    val sameDirectory = selectionOwner == selectionScope
    val sameSession = selectionOwner.firstOrNull() == selectionDeviceKey
    val inspectedEntryName = inspectedName?.takeIf { sameDirectory }
    val directoryOpen = sameDirectory && showDirectory
    val toolsOpen = sameSession && showTools
    LaunchedEffect(selectionScope, requestedFileForm) {
        if (!sameDirectory) {
            multiSelect = false
            chosenDownloads = emptyList()
            downloadChoice = false
            pendingDownloads = emptyList()
            showDirectory = false
            if (!sameSession) {
                pickingApk = false
                showTools = false
                toolSection = operationSection
            }
            renameOriginal = null
            renameDraft = ""
            previewName = null
            selectedName = null
            inspectedName = null
            selectionOwner = selectionScope
        }
        if (requestedFileForm != null) {
            toolSection = requestedFileForm
            showTools = true
            onFileFormOpened()
        }
    }
    LaunchedEffect(operationSection, operationActive) { if (operationActive && toolSection != "tasks") toolSection = operationSection }
    val choosingDownloadMode = downloadChoice && selectionOwner == selectionScope
    val renaming = renameOriginal?.takeIf { selectionOwner == selectionScope }
    val previewEntry = state.entries.firstOrNull { it.name == previewName }
        ?.takeIf { selectionOwner == selectionScope && canPreview(it) }
    val dismissBrowserLayer: (() -> Unit)? = when {
        inspectedEntryName != null -> ({ inspectedName = null })
        toolsOpen -> ({
            val taskBack = taskBackHandlers.value.lastOrNull()
            if (taskBack != null) taskBack() else showTools = false
        })
        directoryOpen -> ({ showDirectory = false })
        fullConfirmation -> ({ fullConfirmation = false })
        previewEntry != null -> ({ previewName = null })
        renaming != null -> ({ renameOriginal = null })
        choosingDownloadMode -> ({ downloadChoice = false })
        pickingApk -> ({ pickingApk = false })
        multiSelect -> ::exitSelection
        else -> null
    }
    selectionBackHandler(dismissBrowserLayer != null) { dismissBrowserLayer?.invoke() }
    LaunchedEffect(state.entries, state.loading, state.loaded) {
        if (!state.loading && state.loaded) chosenDownloads = selectedDownloads
    }
    val drafts = rememberSaveableStateHolder()
    val enabled = available && !state.loading
    val entries = remember(state.entries, query, sort,category,showHidden,onSelectDirectory,pickingApk) {
        state.entries.filter { (onSelectDirectory == null || it.kind == "directory" && !it.isSymbolicLink) && it.name.contains(query.trim(), ignoreCase = true) &&
            (showHidden || !it.name.startsWith(".")) && (if (pickingApk) !it.isSymbolicLink && (it.kind == "directory" || it.kind == "file" && it.name.endsWith(".apk", true)) else category==FileCategory.ALL || fileCategory(it)==category) }
            .sortedWith(compareBy<TargetFileEntry> { it.kind != "directory" }
                .thenBy { if (sort == "size") -(it.sizeBytes ?: -1) else 0L }
                .thenBy { if(sort=="type") fileCategory(it).title else "" }
                .thenBy { it.name.lowercase() }.thenBy { it.name })
    }
    val list = rememberLazyListState()
    LaunchedEffect(state.root, state.path, query, sort,category,showHidden,grid,pickingApk) { list.scrollToItem(0) }
    fun tools(section: String, action: () -> Unit = {}) { toolSection = section; showTools = true; action() }
    if (choosingDownloadMode) BatchDownloadChoiceDialog(pendingDownloads.size,
        available && batchDownloadEnabled && !state.loading && selectionOwner == selectionScope && pendingDownloads.isNotEmpty() && pendingDownloads.all { name -> state.entries.any { it.name == name && selectableDownload(it) } },
        { mode -> downloadChoice = false; tools("batch") { onDownloadSelected?.invoke(pendingDownloads.toList(), mode) } }, { downloadChoice = false }, folderExport = batchFolderExport)
    fun inspect(entry: TargetFileEntry) { inspectedName = entry.name; onInspect(entry) }

    LaunchedEffect(state.entries, state.loading, state.loaded) {
        if (!state.loading && state.loaded && renameOriginal != null && state.entries.none { it.name == renameOriginal }) renameOriginal = null
    }
    renaming?.let { original ->
        val entry = state.entries.firstOrNull { it.name == original }
        val valid = validTargetFileName(renameDraft) && renameDraft != original
        val collision = state.entries.any { it.name == renameDraft && it.name != original }
        ManagementDialog("重命名", "files-rename-dialog", { renameOriginal = null }) {
            InfoRow("原名称", original)
            Text("仅修改当前目录内的名称，不覆盖已有文件或目录。", style = MaterialTheme.typography.bodyMedium, color = RemoteColors.Secondary)
            OutlinedTextField(renameDraft, { renameDraft = it }, singleLine = true, enabled = !state.loading,
                label = { Text("新名称") }, isError = !validTargetFileName(renameDraft) || collision,
                modifier = Modifier.fillMaxWidth().testTag("files-rename-name"))
            if (collision) ManagementMessage("同名文件或目录已存在，请更换名称。", error = true)
            else if (!validTargetFileName(renameDraft)) ManagementMessage("名称不能为空，不能使用 /、控制字符、. 或 ..。", error = true)
            state.error?.let { ManagementMessage(it, error = true) }
            if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            ActionButton("重命名", enabled && !state.readOnly && valid && !collision && entry != null && onRename != null) {
                entry?.let { onRename?.invoke(it, renameDraft) }
            }
        }
    }
    if (previewEntry != null && previewContent != null) {
        ManagementDialog("文件预览", "files-preview-dialog", { previewName = null }) {
            Text(previewEntry.name, style = MaterialTheme.typography.bodyLarge)
            if (filePreviewKind(previewEntry) in listOf(FilePreviewKind.VIDEO, FilePreviewKind.AUDIO)) {
                Text("在主控设备播放", style = MaterialTheme.typography.titleMedium)
                onMedia?.takeUnless { previewEntry.isSymbolicLink || state.readOnly }?.let { target ->
                    ActionButton("改为在被控设备播放", enabled) { previewName = null; tools("media") { target(previewEntry) } }
                }
            }
            if (available) previewContent(previewEntry) else ManagementMessage("设备未连接或正在执行操作，恢复后可重新打开预览。")
        }
    }
    if (fullConfirmation) ManagementAlertDialog(onDismissRequest = { fullConfirmation = false }, title = { Text("进入全盘浏览") },
        text = { Text("从 / 浏览目标文件系统。可访问和修改的范围取决于服务当前权限，系统保护目录可能拒绝访问。删除目录不可恢复，请逐项核对目标。") },
        confirmButton = { TextButton({ fullConfirmation = false; onRoot?.invoke("full") }, Modifier.heightIn(min = 48.dp)) { Text("进入") } },
        dismissButton = { TextButton({ fullConfirmation = false }, Modifier.heightIn(min = 48.dp)) { Text("取消") } })
    if (directoryOpen) ManagementDialog("新建目录", "files-directory-dialog", { showDirectory = false }) {
        Text("创建位置：${fileRootTitle(state.root)}/${state.path}", style = MaterialTheme.typography.bodyMedium, color = RemoteColors.Secondary)
        drafts.SaveableStateProvider("directory:${state.root}/${state.path}") {
            onCreateDirectory?.let { create -> FileDirectoryForm(state.root, state.path, directoryAvailable && !state.loading) { create(it); showDirectory = false } }
        }
    }
    if (toolsOpen) ManagementDialog(when (toolSection) {
        "tasks" -> "文件任务"; "batch" -> "文件传输任务"; "url" -> "网址下载"; "download" -> "下载文件"; "delete" -> "删除文件"; "media" -> "在被控设备播放"; "apk" -> "APK 信息与安装"; "storage" -> "存储分析"; else -> "上传文件"
    }, "files-tools-dialog", { showTools = false }, header={ if(toolSection=="tasks") FileTaskTabs(taskGroups,activeTaskType) {selectedTaskType=it.name} }) {
        CompositionLocalProvider(LocalFileTaskBack provides taskBackHandlers) {
            drafts.SaveableStateProvider("tools:$toolSection:${if(toolSection=="tasks") activeTaskType.name else ""}") { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (toolSection == "tasks") {
                    if (taskGroups.none {it.count>0}) Text("暂无文件任务", color = RemoteColors.Secondary)
                    taskGroups.firstOrNull {it.type==activeTaskType}?.sections.orEmpty().forEach { section ->
                        Text(fileTaskTitle(section), style = MaterialTheme.typography.titleMedium)
                        key(section) { transfer("task:$section") }
                        HorizontalDivider(color = RemoteColors.Divider)
                    }
                } else transfer(toolSection)
            } }
        }
    }
    inspectedEntryName?.let { name ->
        ManagementDialog("文件属性", "files-properties-dialog", { inspectedName = null }) {
            InfoRow("名称", name)
            InfoRow("位置", "${fileRootTitle(state.root)}/${listOf(state.path, name).filter { it.isNotEmpty() }.joinToString("/")}")
            val selected = state.selected?.takeIf { it.root == state.root && it.path == listOf(state.path, name).filter { it.isNotEmpty() }.joinToString("/") }
            state.entries.firstOrNull { it.name == name && it.isSymbolicLink }?.takeIf { selected == null }?.let { entry ->
                entry.linkTarget?.let { InfoRow("链接目标", it) }
                entry.linkError?.let { ManagementMessage(fileLinkError(it), error = true) }
            }
            if (state.loading) { LinearProgressIndicator(Modifier.fillMaxWidth()); Text("正在读取属性…") }
            selected?.let { file ->
                InfoRow("类型", if (file.symlink || file.kind == "symlink") "符号链接" else if (file.kind == "directory") "目录" else "文件")
                file.linkTarget?.let { InfoRow("链接目标", it) }
                file.linkError?.let { ManagementMessage(fileLinkError(it), error = true) }
                file.sizeBytes?.let { InfoRow("大小", managementFileSize(it)) }
            }
            state.error?.let { ManagementMessage(it, error = true) }
            if (selected == null && !state.loading) ActionButton("重新读取属性", enabled) { state.entries.firstOrNull { it.name == name }?.let(onInspect) }
        }
    }
    val selected=state.entries.firstOrNull { it.name==selectedName }
    LaunchedEffect(state.entries) { if(selectedName!=null && selected==null) selectedName=null }
    Column(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("files-page"), state = list, contentPadding = PaddingValues(16.dp)) {
        item(key = "tools") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (pickingApk) Text("选择被控设备上的 APK 文件，读取信息后确认安装。", modifier = Modifier.testTag("files-apk-selection"), style = MaterialTheme.typography.bodyMedium, color = RemoteColors.Secondary)
                onRoot?.let { select -> FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                    listOf("downloads", "inbox", "full").forEach { root ->
                        FilterChip(state.root == root, { if (root == "full" && state.root != "full") fullConfirmation = true else select(root) },
                            enabled = !state.loading, label = { Text(fileRootTitle(root), style = MaterialTheme.typography.bodyMedium) },
                            modifier = Modifier.heightIn(min = 48.dp).testTag("files-root-$root"))
                    }
                } }
                Surface(color = RemoteColors.Surface, shape = MaterialTheme.shapes.small) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        ManagementIconButton(ManagementIcons.Up, "上一级", enabled && state.path.isNotEmpty(), "files-parent", onParent)
                        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                            val segments = state.path.split('/').filter { it.isNotEmpty() }
                            TextButton({ onNavigate?.invoke("") }, enabled = enabled && segments.isNotEmpty() && onNavigate != null,
                                colors = ButtonDefaults.textButtonColors(disabledContentColor = RemoteColors.Text),
                                modifier = Modifier.heightIn(min = 48.dp).testTag("files-path-root")) { Text(fileRootTitle(state.root), style = MaterialTheme.typography.bodyMedium, maxLines = 1, softWrap = false) }
                            segments.forEachIndexed { index, segment ->
                                Icon(ManagementIcons.Next, null, Modifier.height(48.dp).width(16.dp), tint = RemoteColors.Secondary)
                                TextButton({ onNavigate?.invoke(segments.take(index + 1).joinToString("/")) },
                                    enabled = enabled && index != segments.lastIndex && onNavigate != null,
                                    colors = ButtonDefaults.textButtonColors(disabledContentColor = RemoteColors.Text),
                                    modifier = Modifier.heightIn(min = 48.dp).testTag("files-path-$index")) { Text(segment, style = MaterialTheme.typography.bodyMedium, maxLines = 1, softWrap = false) }
                            }
                        }
                    }
                }
                OutlinedTextField(query, { query = it }, label = { Text("搜索当前目录") }, singleLine = true,
                    leadingIcon = { Icon(ManagementIcons.Search, null, Modifier.size(24.dp)) },
                    trailingIcon = { if (query.isNotEmpty()) ManagementIconButton(ManagementIcons.Close, "清除文件搜索", tag = "files-clear-search") { query = "" } },
                    modifier = Modifier.fillMaxWidth().testTag("files-search"))
                if (!available) ManagementMessage(unavailableMessage)
                if (state.readOnly) ManagementMessage("当前目录通过符号链接访问，仅支持浏览、预览和下载；写入、删除与递归扫描不可用。")
                if (state.loading) { LinearProgressIndicator(Modifier.fillMaxWidth()); Text("正在读取…", style = MaterialTheme.typography.bodySmall, color = RemoteColors.Secondary) }
                state.error?.let { ManagementMessage(it, error = true, actionLabel = if (enabled) "重新加载" else null, action = onRefresh) }
                val feedback = taskFeedbacks.firstOrNull { it.identity !in dismissedNoticeIds }
                if (feedback != null) {
                    FileTaskNotice(feedback.message, {
                        taskGroups.firstOrNull { feedback.section in it.sections }?.let { selectedTaskType = it.type.name }
                        tools("tasks")
                    }, { dismissedNoticeIds = (dismissedNoticeIds + feedback.identity).takeLast(32) })
                }
                if (multiSelect) Text("最多选择32个普通文件，可打包为 ZIP 或逐个下载；不包含文件夹和链接。", style = MaterialTheme.typography.bodySmall, color = RemoteColors.Secondary)
                if (state.nextCursor != null) Text("仅搜索和排序已加载项目，加载下一页可查看更多。", style = MaterialTheme.typography.bodySmall, color = RemoteColors.Secondary)
                FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp),verticalArrangement=Arrangement.spacedBy(4.dp),itemVerticalAlignment=Alignment.CenterVertically) {
                    Text(if (!pickingApk && query.isBlank() && category==FileCategory.ALL && showHidden) "${state.entries.size} 项${if (state.nextCursor != null) " · 已加载" else ""}" else "${entries.size} / ${state.entries.size} 项", style = MaterialTheme.typography.bodySmall, color = RemoteColors.Secondary)
                    Box {
                        TextButton({filterMenu=true},Modifier.heightIn(min=48.dp).testTag("files-category")) { Text(if (pickingApk) "APK 文件" else category.title,style=MaterialTheme.typography.bodyMedium) }
                        ManagementDropdownMenu(filterMenu,{filterMenu=false}) {
                            FileCategory.entries.filter { !pickingApk }.forEach { value -> DropdownMenuItem(text={Text(value.title)},onClick={categoryName=value.name;filterMenu=false},modifier=Modifier.testTag("files-category-${value.name.lowercase()}")) }
                            HorizontalDivider(color=RemoteColors.Divider)
                            DropdownMenuItem(text={Text(if(showHidden) "隐藏点开头文件" else "显示隐藏文件")},onClick={showHidden=!showHidden;filterMenu=false})
                        }
                    }
                    Box {
                        TextButton({ sortMenu = true }, Modifier.heightIn(min = 48.dp).testTag("files-sort")) { Text(when(sort) { "size" -> "大小优先"; "type" -> "类型排序"; else -> "名称排序" }, style = MaterialTheme.typography.bodyMedium) }
                        ManagementDropdownMenu(sortMenu, { sortMenu = false }) {
                            DropdownMenuItem(text = { Text("名称 A–Z") }, onClick = { sort = "name"; sortMenu = false })
                            DropdownMenuItem(text = { Text("大小从大到小") }, onClick = { sort = "size"; sortMenu = false })
                            DropdownMenuItem(text = { Text("文件类型") }, onClick = { sort = "type"; sortMenu = false })
                        }
                    }
                }
            }
        }
        if (entries.isEmpty() && !state.loading) item(key = "empty") {
            Surface(color = RemoteColors.Surface, shape = MaterialTheme.shapes.small) {
                ManagementEmpty(ManagementIcons.Folder,
                    when { query.isNotBlank() || category!=FileCategory.ALL -> "没有匹配的文件"; state.error != null -> "暂时无法读取目录"; !state.loaded -> "尚未读取目录"; pickingApk -> "此目录没有可选择的 APK"; state.entries.isNotEmpty() -> "没有可显示的文件"; else -> "目录为空" },
                    when { query.isNotBlank() -> "试试其他关键词${if (state.nextCursor != null) "，或继续加载下一页" else ""}。"; !state.loaded -> "连接设备后刷新，即可查看此位置的文件。"; pickingApk -> "可进入其他目录、切换位置或继续加载下一页。"; state.entries.isNotEmpty() -> "可从分类菜单显示隐藏文件，或切换为全部文件。"; else -> if ("upload" in taskTools) "可以新建目录，或从操作与任务中推送文件。" else "此位置尚无文件。" },
                    if (query.isNotBlank() || category!=FileCategory.ALL) "清除筛选" else null) { query = "";categoryName=FileCategory.ALL.name }
            }
        }
        items(if(grid) entries.chunked(2) else entries.map { listOf(it) },key={it.first().name}) { row ->
            Row(Modifier.fillMaxWidth().then(if(grid) Modifier.height(IntrinsicSize.Min) else Modifier),horizontalArrangement=Arrangement.spacedBy(if(grid) 8.dp else 0.dp)) {
                row.forEach { entry ->
                    Box(Modifier.weight(1f).then(if(grid) Modifier.fillMaxHeight() else Modifier)) {
                        val selectionEnabled = selectableDownload(entry) && (entry.name in chosenDownloads || chosenDownloads.size < 32)
                        FileManagementRow(entry, if (pickingApk) enabled && (entry.kind == "directory" || apkInstallationAvailable && !state.readOnly && onApk != null) else if (multiSelect) selectionEnabled else enabled,
                            { if(pickingApk) { if(entry.kind == "directory") onEnter(entry) else if(apkInstallationAvailable && !state.readOnly) { pickingApk = false; tools("apk") { onApk?.invoke(entry) } } } else if(multiSelect) toggleDownload(entry) else if(selectedName!=null) selectedName=if(selectedName==entry.name) null else entry.name else if(entry.kind=="directory") onEnter(entry) else if(entry.name.endsWith(".apk",true) && onApk != null && !entry.isSymbolicLink && !state.readOnly) tools("apk") {onApk(entry)} else if(onText != null && filePreviewKind(entry) == FilePreviewKind.TEXT) onText(entry) else if(canPreview(entry)) openPreview(entry) else inspect(entry) },
                            { inspect(entry) },onDownload?.let { { tools("download") { it(entry) } } },
                            onMedia?.takeUnless { entry.isSymbolicLink || state.readOnly }?.let { { tools("media") { it(entry) } } },onApk?.takeUnless { entry.isSymbolicLink || state.readOnly }?.let { { tools("apk") { it(entry) } } },
                            onDelete?.takeUnless { state.readOnly }?.let { { tools("delete") { it(entry) } } },
                            onText=onText?.takeIf { entry.kind == "file" }?.let { { it(entry) } },
                            onRename=onRename?.takeUnless { state.readOnly }?.let { { renameOriginal = entry.name; renameDraft = entry.name } },
                            pickingFile=pickingApk, grid=grid,selected=if (multiSelect) entry.name in chosenDownloads else selectedName==entry.name,
                            selectionMode=multiSelect, canMultiSelect=onDownloadSelected != null && selectableDownload(entry),
                            onSelect={ if (pickingApk) Unit else if (onDownloadSelected != null && selectableDownload(entry)) { if (!multiSelect) { multiSelect = true; selectedName = null }; toggleDownload(entry) } else selectedName=entry.name },
                            thumbnail=thumbnail?.takeUnless { (entry.isSymbolicLink || state.readOnly) && entry.name.endsWith(".apk", true) }, onPreview=if(canPreview(entry) && !(onText != null && filePreviewKind(entry) == FilePreviewKind.TEXT)) ({openPreview(entry)}) else null)
                    }
                }
                if(grid && row.size==1) Spacer(Modifier.weight(1f))
            }
            if(grid) Spacer(Modifier.height(8.dp))
        }
        if (state.nextCursor != null) item(key = "more") { ActionButton("加载下一页", enabled, onMore) }
        item(key = "footer") { Spacer(Modifier.height(16.dp)) }
        }
        Surface(color=RemoteColors.Surface,shadowElevation=0.dp) {
            Column(Modifier.fillMaxWidth().padding(horizontal=8.dp)) {
                HorizontalDivider(color=RemoteColors.Divider,thickness=0.5.dp)
                if(onSelectDirectory != null) {
                    FileActionBar(listOf(FileBarAction("刷新目录", ManagementIcons.Refresh, "files-refresh", enabled, action = onRefresh)))
                    ActionButton("选择此目录", enabled && state.loaded && state.error == null && !state.readOnly, onSelectDirectory)
                } else if (pickingApk) {
                    FileActionBar(listOf(
                        FileBarAction("刷新目录", ManagementIcons.Refresh, "files-refresh", enabled, action = onRefresh),
                        FileBarAction("取消选择 APK", ManagementIcons.Close, "files-apk-cancel") { pickingApk = false },
                    ))
                } else if (multiSelect) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("已选择 ${selectedDownloads.size} / 32 个文件", Modifier.weight(1f).padding(8.dp).testTag("files-multi-count"), style = MaterialTheme.typography.bodyMedium)
                        ManagementIconButton(ManagementIcons.Close, "取消多选", tag = "files-multi-cancel") { exitSelection() }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton({ chosenDownloads = (chosenDownloads + entries.filter(::selectableDownload).map { it.name }).distinct().take(32) },
                            enabled = chosenDownloads.size < 32 && entries.any(::selectableDownload), modifier = Modifier.heightIn(min = 48.dp).testTag("files-multi-select-visible")) { Text("选择当前可见") }
                        TextButton({ chosenDownloads = emptyList() }, enabled = chosenDownloads.isNotEmpty(), modifier = Modifier.heightIn(min = 48.dp).testTag("files-multi-clear")) { Text("清空") }
                    }
                    Button({ pendingDownloads = selectedDownloads.toList(); downloadChoice = true },
                        enabled = enabled && batchDownloadEnabled && selectedDownloads.isNotEmpty() && onDownloadSelected != null,
                        shape = MaterialTheme.shapes.small, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("files-multi-download")) { Text("下载选中的 ${selectedDownloads.size} 个文件") }
                    if (!batchDownloadEnabled && available) TextButton({ tools("tasks") }, modifier = Modifier.heightIn(min = 48.dp)) { Text("查看文件任务") }
                } else if(selected!=null) {
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Text(selected.name,Modifier.weight(1f).padding(8.dp),maxLines=1,overflow=TextOverflow.Ellipsis,style=MaterialTheme.typography.bodyMedium)
                        ManagementIconButton(ManagementIcons.Close,"取消选择",tag="files-clear-selection") {selectedName=null}
                    }
                    FileActionBar(buildList {
                        if (canPreview(selected)) add(FileBarAction(if (onText != null && filePreviewKind(selected) == FilePreviewKind.TEXT) "查看 / 编辑文本" else "在主控设备预览 / 播放", ManagementIcons.Play, "files-preview", enabled) { if (onText != null && filePreviewKind(selected) == FilePreviewKind.TEXT) onText(selected) else openPreview(selected) })
                        add(FileBarAction("文件属性", ManagementIcons.File, "files-properties", enabled) { inspect(selected) })
                        if (selected.kind == "file") onDownload?.let { action -> add(FileBarAction("下载文件", LibraryIcons.Down, "files-download", enabled) { tools("download") { action(selected) } }) }
                        if (!selected.isSymbolicLink && !state.readOnly && isTargetMedia(selected.name)) onMedia?.let { action -> add(FileBarAction("在被控设备播放", ManagementIcons.Play, "files-play-target", enabled) { tools("media") { action(selected) } }) }
                        if (!selected.isSymbolicLink && !state.readOnly && selected.name.endsWith(".apk", true)) onApk?.let { action -> add(FileBarAction("APK 信息", ManagementIcons.Apps, "files-apk", enabled) { tools("apk") { action(selected) } }) }
                        onDelete?.takeUnless { state.readOnly }?.let { action -> add(FileBarAction(if (selected.isSymbolicLink) "删除链接" else "删除", ManagementIcons.Trash, "files-delete", enabled, danger = true) { tools("delete") { action(selected) } }) }
                    })
                } else FileActionBar(buildList {
                    if (onDownloadSelected != null) add(FileBarAction("多选", LibraryIcons.Check, "files-multi-select") { multiSelect = true; selectedName = null; chosenDownloads = emptyList() })
                    if ("upload" in taskTools) add(FileBarAction("上传文件", ManagementIcons.Upload, "files-upload", !state.readOnly) { tools("upload") })
                    if ("url" in taskTools) add(FileBarAction("网址下载", LibraryIcons.Down, "files-url") { tools("url") })
                    onCreateDirectory?.let { add(FileBarAction("新建目录", ManagementIcons.AddFolder, "files-create-directory", directoryAvailable && !state.loading && !state.readOnly) { showDirectory = true }) }
                    add(FileBarAction("刷新目录", ManagementIcons.Refresh, "files-refresh", enabled, action = onRefresh))
                    add(FileBarAction(if (grid) "切换列表视图" else "切换网格视图", if (grid) ManagementIcons.List else ManagementIcons.Apps, "files-view") { grid = !grid })
                    if ("apk" in taskTools) add(FileBarAction("安装 APK", ManagementIcons.Apps, "files-install-apk", enabled && apkInstallationAvailable && onApk != null && !state.readOnly) {
                        query = ""; categoryName = FileCategory.ALL.name; pickingApk = true
                    })
                    if ("tasks" in taskTools) add(FileBarAction("文件任务", ManagementIcons.Transfer, "files-tools") { tools("tasks") })
                    if ("storage" in taskTools) add(FileBarAction("存储分析", ManagementIcons.Storage, "files-storage", !state.readOnly) { tools("storage") })
                })
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileManagementRow(
    entry: TargetFileEntry, enabled: Boolean, onOpen: () -> Unit, onInspect: () -> Unit,
    onDownload: (() -> Unit)?, onMedia: (() -> Unit)?, onApk: (() -> Unit)?, onDelete: (() -> Unit)?,
    onText: (() -> Unit)? = null, onRename: (() -> Unit)? = null, pickingFile: Boolean = false, grid: Boolean = false, selected: Boolean = false, selectionMode: Boolean = false, canMultiSelect: Boolean = false, onSelect: () -> Unit = {},
    thumbnail: (@Composable (TargetFileEntry, Modifier) -> Unit)? = null, onPreview: (() -> Unit)? = null,
) {
    var menu by remember(entry.name) { mutableStateOf(false) }
    val supported = entry.kind in listOf("directory", "file", "symlink") && validTargetFileName(entry.name)
    val interaction = Modifier.combinedClickable(enabled = enabled && supported, role = if (selectionMode) Role.Checkbox else Role.Button,
        onClickLabel = if (selectionMode) "选择或取消选择文件" else if (entry.kind == "directory") "进入目录" else if(pickingFile) "选择此 APK" else if(onPreview != null) "预览文件" else "查看属性",
        onLongClickLabel = "选择文件", onLongClick = onSelect, onClick = onOpen)
        .semantics { this.selected = selected }
    @Composable fun FileIcon() {
        if (thumbnail != null && (filePreviewKind(entry) != null || (entry.kind=="file" && entry.name.endsWith(".apk",true)))) {
            thumbnail(entry, Modifier.size(if(grid) RemoteDimensions.FileGridThumbnail else RemoteDimensions.ManagementFileIcon))
            return
        }
        Box(Modifier.size(RemoteDimensions.ManagementFileIcon).background(RemoteColors.Fill, MaterialTheme.shapes.small), contentAlignment = Alignment.Center) {
            Icon(when(fileCategory(entry)) {
                FileCategory.FOLDER -> ManagementIcons.Folder
                FileCategory.IMAGE -> ManagementIcons.Image
                FileCategory.VIDEO, FileCategory.AUDIO -> ManagementIcons.Play
                FileCategory.APK -> ManagementIcons.Apps
                else -> ManagementIcons.File
            }, null, Modifier.size(24.dp), tint = if (entry.kind == "directory") RemoteColors.Action else RemoteColors.Secondary)
        }
    }
    @Composable fun FileLabels() {
        Text(entry.name, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(if (entry.isSymbolicLink) {
            if (entry.linkError != null || entry.kind == "symlink") "符号链接 · ${fileLinkError(entry.linkError)}"
            else "符号链接 · ${if (entry.kind == "directory") "文件夹" else "文件"}"
        } else when (entry.kind) {
            "directory" -> "文件夹"
            "file" -> listOf(entry.name.substringAfterLast('.', "").uppercase().take(8),entry.sizeBytes?.let(::managementFileSize).orEmpty()).filter {it.isNotEmpty()}.joinToString(" · ").ifEmpty {"文件"}
            "symlink" -> "符号链接 · 不可访问"
            else -> "特殊文件 · 不可访问"
        }, style = MaterialTheme.typography.bodyMedium, color = RemoteColors.Secondary)
        entry.linkTarget?.let { Text("指向：$it", style = MaterialTheme.typography.bodySmall, color = RemoteColors.Secondary, maxLines = 2, overflow = TextOverflow.Ellipsis) }
    }
    @Composable fun MoreMenu() {
        if (pickingFile) return
        if (selectionMode) {
            Checkbox(selected, { onSelect() }, enabled = enabled, modifier = Modifier.size(48.dp).testTag("file-check-${entry.name}").semantics { contentDescription = "选择 ${entry.name}" })
            return
        }
        if (supported) Box {
            ManagementIconButton(ManagementIcons.More, "更多 ${entry.name}", tag = "file-more-${entry.name}") { menu = true }
            ManagementDropdownMenu(menu, { menu = false }) {
                DropdownMenuItem(text = { Text(if (canMultiSelect) "多选下载" else "选择文件") }, onClick = { menu = false; onSelect() })
                DropdownMenuItem(text = { Text("查看属性") }, enabled = enabled, onClick = { menu = false; onInspect() })
                if (entry.kind == "file") {
                    onPreview?.let { DropdownMenuItem(text = { Text("在主控设备预览 / 播放") }, enabled = enabled, onClick = { menu = false; it() }) }
                    onDownload?.let { DropdownMenuItem(text = { Text("下载文件") }, enabled = enabled, onClick = { menu = false; it() }) }
                    if (isTargetMedia(entry.name)) onMedia?.let { DropdownMenuItem(text = { Text("在被控设备播放") }, enabled = enabled, onClick = { menu = false; it() }) }
                    if (entry.name.endsWith(".apk", true)) onApk?.let { DropdownMenuItem(text = { Text("APK 信息") }, enabled = enabled, onClick = { menu = false; it() }) }
                }
                onText?.let { DropdownMenuItem(text = { Text("以文本方式打开") }, enabled = enabled, onClick = { menu = false; it() }) }
                onRename?.let { DropdownMenuItem(text = { Text("重命名") }, enabled = enabled, onClick = { menu = false; it() }) }
                onDelete?.let { DropdownMenuItem(text = { Text(if (entry.isSymbolicLink) "删除链接" else "删除", color = RemoteColors.Warning) }, enabled = enabled, onClick = { menu = false; it() }) }
            }
        }
    }
    Surface(modifier=if(grid) Modifier.fillMaxHeight() else Modifier,color = if (selected) RemoteColors.ActionContainer else RemoteColors.Surface, shape = MaterialTheme.shapes.small) {
        Column {
            if (grid) Box(Modifier.fillMaxWidth().heightIn(min = RemoteDimensions.FileGridHeight).testTag("file-row-${entry.name}")) {
                Column(Modifier.fillMaxWidth().then(interaction).padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    FileIcon()
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) { FileLabels() }
                }
                Box(Modifier.align(Alignment.TopEnd)) { MoreMenu() }
            } else {
                Row(Modifier.fillMaxWidth().heightIn(min = RemoteDimensions.ManagementRowHeight).testTag("file-row-${entry.name}"), verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f).then(interaction).padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        FileIcon()
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) { FileLabels() }
                    }
                    MoreMenu()
                }
                HorizontalDivider(Modifier.padding(start = 68.dp), color = RemoteColors.Divider, thickness = 0.5.dp)
            }
        }
    }
}
