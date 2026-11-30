package ernest.airc

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

@Composable
fun TvInputFocusPrompt(visible: Boolean, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    if (!visible) return
    Surface(onClick = onOpen, modifier = modifier.widthIn(max = RemoteDimensions.Width).fillMaxWidth()
        .heightIn(min = 48.dp).testTag("tv-input-focus-prompt"),
        shape = MaterialTheme.shapes.small, color = RemoteColors.Surface,
        border = androidx.compose.foundation.BorderStroke(0.5.dp, MaterialTheme.colorScheme.outline)) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            CompositionLocalProvider(LocalContentColor provides RemoteColors.Action) {
                Box(Modifier.size(24.dp)) { RemoteCommonFeatureIcon(RemotePage.KEYPAD) }
            }
            Column(Modifier.weight(1f)) {
                Text("输入文字", style = MaterialTheme.typography.bodyLarge, color = RemoteColors.Action)
                Text("电视输入框已就绪", style = MaterialTheme.typography.bodySmall, color = RemoteColors.Secondary)
            }
            Icon(ManagementIcons.Next, null, Modifier.size(24.dp), tint = RemoteColors.Secondary)
        }
    }
}

@Composable
fun TvInputTarget(targetName: String, connected: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(ManagementIcons.Device, null, Modifier.size(RemoteDimensions.DeviceIcon))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(targetName, style = MaterialTheme.typography.titleMedium)
            Text(if (connected) "先在电视上选中输入框，再发送文字" else "连接电视后即可发送，草稿会保留",
                style = MaterialTheme.typography.bodyMedium, color = RemoteColors.Secondary)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TvInputMethodPanel(
    useIme: Boolean,
    fallbackTitle: String,
    fallbackDescription: String,
    onUseIme: (Boolean) -> Unit,
    busy: Boolean,
    connected: Boolean,
    imeAvailable: Boolean,
    status: TvImeStatus?,
    enable: () -> Unit,
    refresh: () -> Unit,
    restore: () -> Unit,
) {
    val canManage = imeAvailable && !busy
    Panel {
        SectionTitle("输入方式")
        Column(Modifier.selectableGroup()) {
            TvInputMethodRow(fallbackTitle, fallbackDescription, !useIme, !busy, "paste",
                { onUseIme(false) }) { Icon(ManagementIcons.Clipboard, null, Modifier.size(RemoteDimensions.DeviceIcon)) }
            HorizontalDivider(thickness = 0.5.dp, color = RemoteColors.Divider)
            TvInputMethodRow("输入法提交", "直接提交中文，不改电视剪贴板", useIme, !busy, "ime",
                { onUseIme(true) }) {
                Box(Modifier.size(RemoteDimensions.DeviceIcon)) { RemoteCommonFeatureIcon(RemotePage.KEYPAD) }
            }
        }
        if (useIme) {
            HorizontalDivider(thickness = 0.5.dp, color = RemoteColors.Divider)
            Text(when {
                !connected -> "连接后可安装并启用 AIRC 电视输入法。"
                !imeAvailable -> "需要可用的 ADB 连接。"
                status == null -> "检查输入法状态，或安装并启用后使用。"
                !status.installed -> "首次使用需在电视安装 AIRC 输入法。"
                !status.aligned -> "电视输入法需要更新至当前配套版本。"
                !status.selected -> "AIRC 输入法已安装，启用后即可提交。"
                !status.ready -> "AIRC 输入法已启用，请在电视重新选中输入框。"
                else -> "输入法已就绪，可以发送文字。"
            }, style = MaterialTheme.typography.bodyMedium, color = RemoteColors.Secondary,
                modifier = Modifier.testTag("tv-input-ime-status"))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(enable, enabled = canManage, shape = MaterialTheme.shapes.small,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("tv-input-enable")) {
                    Icon(ManagementIcons.Service, null, Modifier.size(RemoteDimensions.DeviceIcon))
                    Spacer(Modifier.width(8.dp))
                    Text(when {
                        status?.selected == true -> "重新启用"
                        status?.installed == true && !status.aligned -> "更新并启用"
                        status?.aligned == true -> "启用输入法"
                        else -> "安装并启用"
                    })
                }
                TextButton(refresh, enabled = canManage, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(ManagementIcons.Refresh, null, Modifier.size(RemoteDimensions.DeviceIcon))
                    Spacer(Modifier.width(8.dp))
                    Text("检查状态")
                }
            }
            Text("启用会切换电视当前输入法，可随时恢复。目标输入框需支持系统输入法。",
                style = MaterialTheme.typography.bodySmall, color = RemoteColors.Secondary)
        }
        if (status?.previous != null) {
            TextButton(restore, enabled = canManage, modifier = Modifier.heightIn(min = 48.dp)) {
                Icon(ManagementIcons.Clock, null, Modifier.size(RemoteDimensions.DeviceIcon))
                Spacer(Modifier.width(8.dp))
                Text("恢复电视原输入法")
            }
        }
    }
}

@Composable
private fun TvInputMethodRow(
    title: String,
    description: String,
    selected: Boolean,
    enabled: Boolean,
    tagSuffix: String,
    onSelect: () -> Unit,
    icon: @Composable () -> Unit,
) {
    Row(Modifier.fillMaxWidth().heightIn(min = RemoteDimensions.SettingRowHeight)
        .testTag("tv-input-mode-$tagSuffix")
        .selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onSelect)
        .padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        icon()
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(description, style = MaterialTheme.typography.bodyMedium, color = RemoteColors.Secondary)
        }
        RadioButton(selected, onClick = null, enabled = enabled)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TvTextDraftPanel(
    draft: String, connected: Boolean, busy: Boolean, onEdit: (String) -> Unit, onSend: () -> Unit,
    onCancel: () -> Unit, feedback: String, error: String? = null, progress: String? = null,
    invalid: String? = null, modeReady: Boolean = true, requestEditorFocus: Boolean = false,
    onPaste: () -> Unit,
) {
    val editorFocus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    var editorRequested by remember { mutableStateOf(false) }
    LaunchedEffect(requestEditorFocus, busy) {
        if (requestEditorFocus && !busy && !editorRequested) {
            withFrameNanos { }
            editorFocus.requestFocus()
            keyboard?.show()
            editorRequested = true
        }
    }
    Panel {
        OutlinedTextField(
            draft, onEdit, enabled = !busy, label = { Text("输入到电视") },
            placeholder = { Text("输入片名、网址或其他文字") },
            modifier = Modifier.fillMaxWidth().focusRequester(editorFocus).testTag("tv-input-draft"),
            minLines = 3, maxLines = 5, isError = invalid != null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text, autoCorrectEnabled = false),
        )
        invalid?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = RemoteColors.Warning) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onPaste, enabled = !busy, modifier = Modifier.heightIn(min = 48.dp)) {
                Icon(ManagementIcons.Clipboard, null, Modifier.size(RemoteDimensions.DeviceIcon))
                Spacer(Modifier.width(8.dp))
                Text("粘贴手机剪贴板")
            }
            TextButton({ onEdit("") }, enabled = !busy && draft.isNotEmpty(), modifier = Modifier.heightIn(min = 48.dp)) {
                Icon(ManagementIcons.Close, null, Modifier.size(RemoteDimensions.DeviceIcon))
                Spacer(Modifier.width(8.dp))
                Text("清空草稿")
            }
        }
        Button(
            onSend, enabled = connected && !busy && draft.isNotBlank() && invalid == null && modeReady,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("tv-input-send"), shape = MaterialTheme.shapes.small,
        ) {
            MobileRemoteControlIcon("send", null, size = RemoteDimensions.DeviceIcon)
            Spacer(Modifier.width(8.dp))
            Text("发送到电视")
        }
        Box(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("tv-input-feedback")) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (busy) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(progress ?: "正在处理…", style = MaterialTheme.typography.bodyMedium, color = RemoteColors.Secondary)
                    TextButton(onCancel, modifier = Modifier.heightIn(min = 48.dp)) { Text("取消操作") }
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
                        if (error != null) {
                            Icon(ManagementIcons.Error, null, Modifier.size(RemoteDimensions.DeviceIcon), tint = RemoteColors.Warning)
                        }
                        Text(error ?: feedback, style = MaterialTheme.typography.bodyMedium,
                            color = if (error != null) RemoteColors.Warning else RemoteColors.Secondary)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TvTextEditingKeys(enabled: Boolean, sendKey: (String) -> Unit) {
    @Composable fun Key(label: String, code: String) {
        TextButton({ sendKey(code) }, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp)) {
            MobileRemoteControlIcon(code, null, size = RemoteDimensions.DeviceIcon)
            Spacer(Modifier.width(8.dp))
            Text(label)
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Key("删除一字", "delete")
        Key("回车", "enter")
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Key("向左", "left")
        Key("向上", "up")
        Key("向下", "down")
        Key("向右", "right")
    }
}

@Composable
fun TvInputFocusHelp() {
    Text("焦点联动需先安装并启用 AIRC 输入法；检测到电视输入框后，遥控与预览页会显示输入入口。",
        style = MaterialTheme.typography.bodySmall, color = RemoteColors.Secondary)
}
