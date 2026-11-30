package ernest.airc

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

@Composable
fun ApplicationDetailsPage(
    packageName: String,
    session: Any?,
    connected: Boolean,
    tools: List<String>,
    control: AppControlController,
    state: AppControlState,
    cache: AppCacheController,
    cacheState: AppCacheState,
    management: AppManagementController,
    managementState: AppManagementState,
    otherBusy: Boolean,
    canConfirmCache: Boolean,
    canConfirmManagement: Boolean,
    onOpen: () -> Unit,
    onCache: () -> Unit,
    onUninstall: () -> Unit,
    onReloadApps: () -> Unit,
) {
    val canInspect = connected && "apps.control_info" in tools
    LaunchedEffect(packageName, session, canInspect) {
        control.inspect(packageName, canInspect)
    }
    DisposableEffect(packageName, control, cache, management) {
        onDispose {
            control.dismissPending()
            cache.dismissPending()
            management.dismissPending()
        }
    }
    AppDetailsPanel(
        packageName, state, connected, tools, otherBusy,
        onRefresh = { control.inspect(packageName, canInspect && !otherBusy) },
        onAction = { action, permission -> control.prepare(action, permission, connected && !otherBusy, onReloadApps) },
        onConfirm = control::confirm,
        onOpen = onOpen,
        onCache = onCache,
        onUninstall = onUninstall,
    ) {
        AppCachePanel(cacheState, canConfirmCache, cache::confirm)
        AppManagementPanel(managementState, canConfirmManagement, management::confirm)
    }
}

@Composable
fun AppDetailsPanel(packageName: String, state: AppControlState, connected: Boolean, tools: List<String>,
    otherBusy: Boolean, onRefresh: () -> Unit, onAction: (String, String?) -> Unit, onConfirm: (Boolean) -> Unit,
    onOpen: () -> Unit, onCache: (() -> Unit)?, onUninstall: (() -> Unit)?, tasks: @Composable ColumnScope.() -> Unit = {}) {
    val details = state.details?.takeIf { it.app.packageName == packageName && state.packageName == packageName }
    val canReadDetails = "apps.control_info" in tools
    val idle = connected && !state.busy && !otherBusy
    val canUseDetails = idle && canReadDetails && details != null
    val canPrepare = "apps.prepare_control" in tools
    val canManage = canUseDetails && canPrepare
    val proposal = state.proposal?.takeIf { it.app.packageName == packageName }
    proposal?.let { p ->
        ManagementAlertDialog(onDismissRequest = { onConfirm(false) }, title = { Text("确认${appControlLabel(p.action)}") },
            text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(p.app.packageName)
                Text("版本 ${p.app.versionName ?: p.app.versionCode} · Android 用户 ${p.app.userId}")
                p.permission?.let { Text(it) }
                Text(appControlImpact(p.action))
                Text("确认后提交，提交后不能取消。")
            } },
            confirmButton = { TextButton({ onConfirm(true) }, enabled = connected && !otherBusy && canReadDetails && canPrepare, modifier = Modifier.heightIn(min = 48.dp).testTag("app-control-confirm")) {
                Text("确认${appControlLabel(p.action)}", color = if (p.action in listOf("clear_data", "disable", "revoke")) RemoteColors.Warning else RemoteColors.Action)
            } },
            dismissButton = { TextButton({ onConfirm(false) }, Modifier.heightIn(min = 48.dp)) { Text("取消") } })
    }
    PageContent(Modifier.testTag("app-details-page")) {
        Panel {
            Text("应用信息", style = MaterialTheme.typography.titleMedium)
            InfoRow("包名", packageName)
            details?.let { d ->
                InfoRow("当前安装版本", "${d.app.versionName ?: "未提供版本名"} (${d.app.versionCode})")
                InfoRow("安装路径", d.app.codePath)
                if (d.app.system) {
                    d.app.builtInVersion?.let { version ->
                        InfoRow("系统内置版本", "${version.versionName ?: "未提供版本名"} (${version.versionCode})")
                        InfoRow("内置路径", version.codePath)
                    } ?: InfoRow("系统内置版本", "未能读取")
                }
                InfoRow("Android 用户", d.app.userId.toString())
                InfoRow("类型", if (d.app.system) "系统应用" else "用户应用")
                InfoRow("状态", if (d.state.enabled) "已启用" else "已停用")
                InfoRow("停止标记", if (d.state.stopped) "已停止" else "未标记停止（不表示正在运行）")
            }
            if (!connected) Text("设备未连接，连接后可刷新并管理应用。", color = RemoteColors.Secondary)
            else if (!canReadDetails) Text("当前目标未提供应用详情接口，请更新配套服务。", color = RemoteColors.Secondary)
            else if (!canPrepare) Text("当前目标未提供应用状态和权限修改接口。", color = RemoteColors.Secondary)
            if (state.busy) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(if (state.committing) "正在提交应用操作，提交后不能取消" else if (state.proposal != null) "等待确认" else "正在读取应用状态…")
            }
            state.error?.let { Text(it, color = RemoteColors.Warning) }
            state.message?.let { Text(it, color = RemoteColors.Secondary) }
            AppDetailAction("刷新应用详情", idle && canReadDetails, action = onRefresh)
        }
        details?.let { d ->
            val userApp = !d.app.system && d.app.appId >= 10000
            Panel {
                Text("运行管理", style = MaterialTheme.typography.titleMedium)
                ActionButton("启动应用", canUseDetails && "apps.open" in tools && d.state.enabled, onOpen)
                AppDetailAction("强行停止", canManage && d.state.capabilities.forceStop) { onAction("force_stop", null) }
                AppDetailAction(if (d.state.enabled) "停用应用" else "启用应用", canManage && d.state.capabilities.setEnabled) { onAction(if (d.state.enabled) "disable" else "enable", null) }
                if (!userApp) Text("系统及特权应用仅供查看。", color = RemoteColors.Secondary)
                else if (!d.state.capabilities.forceStop || !d.state.capabilities.setEnabled) Text("部分运行操作不可用，服务缺少系统授权。", color = RemoteColors.Secondary)
            }
            Panel {
                Text("存储管理", style = MaterialTheme.typography.titleMedium)
                Text("清理缓存可能需要重新下载内容；清除全部数据还会删除登录状态、设置和应用私有文件。", color = RemoteColors.Secondary)
                if (onCache != null) AppDetailAction("清理缓存", canUseDetails && userApp && "apps.clear_cache" in tools, action = onCache)
                AppDetailAction("清除全部数据", canManage && d.state.capabilities.clearData, destructive = true) { onAction("clear_data", null) }
                if (onUninstall != null) AppDetailAction("卸载应用", canUseDetails && userApp && "apps.uninstall" in tools, destructive = true, action = onUninstall)
                if (userApp && !d.state.capabilities.clearData) Text("服务缺少清除应用数据的系统授权。", color = RemoteColors.Secondary)
            }
            Panel {
                Text("权限管理", style = MaterialTheme.typography.titleMedium)
                Text("显示目标实际授权状态。特殊访问和安装时权限仅供查看；特殊访问的开关状态需在目标系统设置中核对。", color = RemoteColors.Secondary)
                if (d.state.permissions.isEmpty()) Text("此应用未声明权限。", color = RemoteColors.Secondary)
                d.state.permissions.sortedByDescending { it.runtime && it.mutable }.forEach { permission ->
                    val rowModifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).let {
                        if (permission.runtime && permission.mutable) it.toggleable(value = permission.granted, enabled = canManage, role = Role.Switch,
                            onValueChange = { granted -> onAction(if (granted) "grant" else "revoke", permission.name) }).testTag("app-permission-${permission.name}") else it
                    }
                    Row(rowModifier, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(permission.label, style = MaterialTheme.typography.bodyLarge)
                            Text(permission.name, style = MaterialTheme.typography.bodySmall, color = RemoteColors.Secondary)
                            Text(if (permission.granted) "权限已授予" else "权限未授予", style = MaterialTheme.typography.bodySmall, color = RemoteColors.Secondary)
                            if (!permission.mutable) Text(permission.reason, style = MaterialTheme.typography.bodySmall, color = RemoteColors.Secondary)
                        }
                        if (permission.runtime && permission.mutable) Switch(checked = permission.granted, enabled = canManage,
                            onCheckedChange = null,
                            modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp))
                    }
                    HorizontalDivider(color = RemoteColors.Divider, thickness = 0.5.dp)
                }
            }
        }
        tasks()
    }
}

@Composable
private fun AppDetailAction(label: String, enabled: Boolean, destructive: Boolean = false, action: () -> Unit) {
    OutlinedButton(onClick = action, enabled = enabled, shape = MaterialTheme.shapes.small, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = if (destructive) RemoteColors.Warning else RemoteColors.Text)) {
        Text(label, style = MaterialTheme.typography.bodyLarge)
    }
}
