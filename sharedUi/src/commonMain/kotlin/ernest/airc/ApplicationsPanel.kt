package ernest.airc

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ApplicationsPanel(apps: List<InstalledApp>, connected: Boolean, loading: Boolean, error: String?, output: String,
    onRefresh: () -> Unit, onOpen: (String) -> Unit,
    onUninstall: ((String) -> Unit)? = null, onClearCache: ((String) -> Unit)? = null,
    management: @Composable ColumnScope.() -> Unit = {}, icon: @Composable (String) -> Unit = {},
    actionsBusy: Boolean = false, taskFeedbacks: List<AppTaskFeedback> = emptyList(), onDetails: ((String) -> Unit)? = null,
    favorites: List<String> = emptyList(), onFavorite: ((String) -> Unit)? = null, onReadSizes: (() -> Unit)? = null,
    sizing: Boolean = false, modifier: Modifier = Modifier, session: Any? = null,
) {
    var dismissedNoticeIds by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var packageName by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    var sortName by rememberSaveable { mutableStateOf(AppSort.DEFAULT.name) }
    var descending by rememberSaveable { mutableStateOf(false) }
    var sortMenu by remember { mutableStateOf(false) }
    val canSortBySize = onReadSizes != null || apps.any { it.sizeQueried }
    val sorts = if (canSortBySize) AppSort.entries else AppSort.entries.filterNot { it == AppSort.SIZE }
    val sort = sorts.firstOrNull { it.name == sortName } ?: AppSort.DEFAULT
    val sortDescending = sort.name == sortName && descending
    var category by rememberSaveable { mutableStateOf("all") }
    var visibleCount by rememberSaveable { mutableStateOf(30) }
    var showPackage by rememberSaveable { mutableStateOf(false) }
    var showManagement by rememberSaveable { mutableStateOf(false) }
    var showResult by rememberSaveable { mutableStateOf(false) }
    var selectedPackage by rememberSaveable { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf(false) }
    var launchName by rememberSaveable { mutableStateOf<String?>(null) }
    val drafts = rememberSaveableStateHolder()
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val enabled = connected && !loading && !actionsBusy
    val matches = sortInstalledApps(filterInstalledApps(apps, query).filter {
        when (category) { "user" -> it.system == false; "system" -> it.system == true; else -> true }
    }, sort, sortDescending, favorites)
    LaunchedEffect(session, connected) {
        if (session != null && connected && apps.isEmpty() && !loading && error == null) onRefresh()
    }
    LaunchedEffect(sort, connected, loading, apps, error, sizing, onReadSizes != null) {
        if (sort == AppSort.SIZE && connected && !loading && !sizing && error == null && apps.any { !it.sizeQueried }) onReadSizes?.invoke()
    }
    fun refreshApps() { if (sort == AppSort.SIZE && onReadSizes != null) onReadSizes() else onRefresh() }
    fun launchApp(app: String) { launchName = app; onOpen(app) }
    fun manage(app: String, action: (String) -> Unit) { selectedPackage = null; showManagement = true; action(app) }

    if (showPackage) ManagementDialog("按包名打开", "app-package-dialog", { showPackage = false }) {
        Text("输入目标设备上的完整应用包名。", style = MaterialTheme.typography.bodyMedium, color = RemoteColors.Secondary)
        OutlinedTextField(packageName, { packageName = it }, label = { Text("应用包名") }, singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("app-package-input"))
        ActionButton("打开应用", enabled && packageName.isNotBlank()) { showPackage = false; launchApp(packageName.trim()) }
    }
    if (showManagement) ManagementDialog("管理任务", "app-management-dialog", { showManagement = false }) { drafts.SaveableStateProvider("app-management") { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) { management() } } }
    if (showResult) ManagementDialog("操作结果", "app-result-dialog", { showResult = false }) { ResultPanel(output) }
    apps.firstOrNull { it.packageName == selectedPackage }?.let { app ->
        ManagementDialog(app.label ?: "应用", "app-detail-dialog", { selectedPackage = null }) {
            InfoRow("包名", app.packageName)
            InfoRow("类型", when (app.system) { true -> "系统应用"; false -> "用户应用"; null -> "类型未知" })
            ActionButton("启动应用", enabled) { selectedPackage = null; launchApp(app.packageName) }
        }
    }
    LazyColumn(modifier.fillMaxSize().testTag("apps-page"), state = list, contentPadding = PaddingValues(16.dp)) {
        item(key = "tools") {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("已安装应用", style = MaterialTheme.typography.titleMedium)
                        Text("${apps.size} 个应用 · 在目标设备上管理", style = MaterialTheme.typography.bodySmall, color = RemoteColors.Secondary)
                    }
                    ManagementIconButton(ManagementIcons.Refresh, "刷新应用列表", enabled && !(sort == AppSort.SIZE && sizing), "apps-refresh", ::refreshApps)
                    Box {
                        ManagementIconButton(ManagementIcons.More, "应用管理工具", tag = "apps-tools") { menu = true }
                        ManagementDropdownMenu(menu, { menu = false }) {
                            DropdownMenuItem(text = { Text("按包名打开") }, onClick = { menu = false; showPackage = true })
                            DropdownMenuItem(text = { Text("管理任务") }, onClick = { menu = false; showManagement = true })
                        }
                    }
                }
                OutlinedTextField(query, { query = it; visibleCount = 30 }, label = { Text("搜索应用") }, placeholder = { Text("名称或包名") }, singleLine = true,
                    leadingIcon = { Icon(ManagementIcons.Search, null, Modifier.size(24.dp)) },
                    trailingIcon = { if (query.isNotEmpty()) ManagementIconButton(ManagementIcons.Close, "清除应用搜索", tag = "apps-clear-search") { query = "" } },
                    modifier = Modifier.fillMaxWidth().testTag("apps-search"))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf("all" to "全部", "user" to "用户应用", "system" to "系统应用").forEach { (value, label) ->
                        FilterChip(category == value, { category = value; visibleCount = 30; scope.launch { list.scrollToItem(0) } },
                            label = { Text(label, style = MaterialTheme.typography.bodyMedium) }, modifier = Modifier.heightIn(min = 48.dp).testTag("apps-filter-$value"))
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Box {
                        OutlinedButton({ sortMenu = true }, modifier = Modifier.heightIn(min = 48.dp).testTag("apps-sort"), shape = MaterialTheme.shapes.small) { Text("排序：${sort.label}") }
                        ManagementDropdownMenu(sortMenu, { sortMenu = false }) {
                            sorts.forEach { option ->
                                DropdownMenuItem(text = { Text(option.label) }, modifier = Modifier.testTag("apps-sort-${option.name.lowercase()}"), onClick = {
                                    sortName = option.name; descending = option.descendingDefault; sortMenu = false; visibleCount = 30
                                    scope.launch { list.scrollToItem(0) }
                                })
                            }
                        }
                    }
                    if (sort != AppSort.DEFAULT) TextButton({ descending = !descending; visibleCount = 30; scope.launch { list.scrollToItem(0) } },
                        modifier = Modifier.heightIn(min = 48.dp).testTag("apps-sort-direction")) { Text(if (descending) "降序" else "升序") }
                }
                if (sort == AppSort.SIZE && sizing) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CircularProgressIndicator(Modifier.size(16.dp),strokeWidth=2.dp,color=RemoteColors.Action)
                    Text("正在统计应用大小，已获取 ${apps.count { it.sizeBytes != null }}/${apps.size}，可继续浏览",style=MaterialTheme.typography.bodySmall,color=RemoteColors.Secondary)
                }
                if (sort == AppSort.SIZE) Text("总占用空间（应用、数据和缓存）；未知大小排在末尾", style = MaterialTheme.typography.bodySmall, color = RemoteColors.Secondary)
                if (sort == AppSort.DEFAULT && favorites.isNotEmpty()) Text("收藏应用优先", style = MaterialTheme.typography.bodySmall, color = RemoteColors.Secondary)
                if (onFavorite != null && favorites.size >= 12) Text("收藏已满，取消一个收藏后可继续添加。", style = MaterialTheme.typography.bodySmall, color = RemoteColors.Secondary)
                if (!connected) ManagementMessage("设备未连接，可浏览已有列表；连接后即可刷新和管理应用。")
                if (loading) { LinearProgressIndicator(Modifier.fillMaxWidth()); Text("正在读取应用列表…", style = MaterialTheme.typography.bodySmall, color = RemoteColors.Secondary) }
                error?.let { message -> ManagementMessage(message, error = true, actionLabel = if (enabled) "重新加载" else null, action = ::refreshApps) }
                taskFeedbacks.firstOrNull { it.identity !in dismissedNoticeIds }?.let { feedback ->
                    TaskNotice(feedback.message, { showManagement = true },
                        { dismissedNoticeIds = (dismissedNoticeIds + feedback.identity).takeLast(32) },
                        "apps", "关闭应用任务提示")
                }
                launchName?.let { name -> ManagementMessage("已请求打开 $name，可查看操作反馈。", actionLabel = "查看操作结果") { showResult = true } }
                Text("${matches.size} 个${if (query.isNotBlank()) "匹配的" else ""}应用", style = MaterialTheme.typography.bodySmall, color = RemoteColors.Secondary)
                Spacer(Modifier.height(4.dp))
            }
        }
        if (matches.isEmpty() && !loading) item(key = "empty") {
            Surface(color = RemoteColors.Surface, shape = MaterialTheme.shapes.small) {
                ManagementEmpty(ManagementIcons.Apps,
                    if (query.isNotBlank() || category != "all") "没有匹配的应用" else if (error != null) "暂时无法读取应用" else "暂无应用列表",
                    if (query.isNotBlank() || category != "all") "试试其他关键词，或查看全部应用。" else if (connected) "刷新后显示目标设备上已安装的应用。" else "连接设备后，将在这里显示应用。",
                    if (query.isNotBlank() || category != "all") "清除筛选" else null) { query = ""; category = "all" }
            }
        }
        items(matches.take(visibleCount), key = { it.packageName }) { app ->
            ApplicationManagementRow(app, enabled, { if (onDetails != null) onDetails(app.packageName) else selectedPackage = app.packageName }, { launchApp(app.packageName) },
                if (app.system == false) onClearCache?.let { action -> { manage(app.packageName, action) } } else null,
                if (app.system == false) onUninstall?.let { action -> { manage(app.packageName, action) } } else null,
                { icon(app.packageName) },
                metadata = when (sort) {
                    AppSort.SIZE -> app.sizeBytes?.let(::managementFileSize) ?: "大小未知"
                    AppSort.INSTALLED -> app.firstInstallTime?.let(::formatAppInstallTime) ?: "安装时间未知"
                    else -> null
                },
                favorite = onFavorite?.let { { AppFavoriteButton(app, app.packageName in favorites, app.packageName in favorites || favorites.size < 12) { it(app.packageName) } } })
        }
        if (matches.size > visibleCount) item(key = "more") {
            TextButton({ visibleCount += 30 }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("显示更多应用") }
        }
        item(key = "footer") { Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
private fun ApplicationManagementRow(app: InstalledApp, enabled: Boolean, onDetail: () -> Unit, onOpen: () -> Unit,
    onCache: (() -> Unit)?, onUninstall: (() -> Unit)?, icon: @Composable () -> Unit, metadata: String? = null, favorite: (@Composable () -> Unit)? = null) {
    var menu by remember { mutableStateOf(false) }
    ApplicationListRow(app, onDetail, icon, clickLabel = "查看应用", metadata = metadata) {
        if (favorite == null) ManagementIconButton(ManagementIcons.Play, "启动 ${app.label ?: app.packageName}", enabled, "app-open-${app.packageName}", onOpen)
        favorite?.invoke()
        Box {
            ManagementIconButton(ManagementIcons.More, "更多 ${app.label ?: app.packageName}", tag = "app-more-${app.packageName}") { menu = true }
            ManagementDropdownMenu(menu, { menu = false }) {
                if (favorite != null) DropdownMenuItem(text = { Text("启动应用") }, enabled = enabled, onClick = { menu = false; onOpen() })
                DropdownMenuItem(text = { Text("应用详情") }, onClick = { menu = false; onDetail() })
                onCache?.let { DropdownMenuItem(text = { Text("清理缓存") }, enabled = enabled, onClick = { menu = false; it() }) }
                onUninstall?.let { DropdownMenuItem(text = { Text("卸载", color = RemoteColors.Warning) }, enabled = enabled, onClick = { menu = false; it() }) }
            }
        }
    }
}

data class AppTaskFeedback(val identity: String, val message: String)

fun appTaskFeedbacks(
    management: AppManagementState,
    cache: AppCacheState,
    vararg installations: AppInstallationState,
): List<AppTaskFeedback> = buildList<Pair<Int, AppTaskFeedback>> {
    fun task(id: String?, name: String, pending: Boolean, busy: Boolean, error: String?, result: String?) {
        val identity = "$name:${id ?: "current"}"
        when {
            pending -> add(0 to AppTaskFeedback(identity, "$name 等待确认"))
            busy -> add(1 to AppTaskFeedback(identity, "正在处理$name"))
            error != null -> add(2 to AppTaskFeedback(identity, "$name 遇到问题，请查看详情"))
            result != null -> add(3 to AppTaskFeedback(identity, "可查看${name}结果"))
        }
    }
    task(management.noticeId, "应用卸载", management.proposal != null, management.busy, management.error, management.message)
    task(cache.noticeId, "缓存清理", cache.proposal != null, cache.busy, cache.error, cache.message)
    installations.forEach { installation ->
        task(installation.noticeId, "应用安装", installation.proposal != null, installation.busy, installation.error, installation.message)
    }
}.sortedBy { it.first }.map { it.second }
