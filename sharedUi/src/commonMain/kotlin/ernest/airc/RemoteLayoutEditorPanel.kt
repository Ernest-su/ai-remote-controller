package ernest.airc

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RemoteLayoutEditorPanel(
    deviceId: String?, deviceName: String?, layout: RemoteLayout, apps: List<InstalledApp>,
    connected: Boolean, appsLoading: Boolean, appsError: String?, refreshApps: () -> Unit,
    saveLayout: (RemoteLayout) -> Unit, close: () -> Unit, backRequest: Int = 0,
) {
    fun add(shortcut: RemoteShortcut) {
        val updated = layout.copy(shortcuts = layout.shortcuts + shortcut)
        if (deviceId != null && updated.valid()) saveLayout(updated)
    }
    var choosingForDevice by rememberSaveable { mutableStateOf<String?>(null) }
    val choosingApp = choosingForDevice != null && choosingForDevice == deviceId
    LaunchedEffect(deviceId) {
        if (choosingForDevice != deviceId) choosingForDevice = null
    }
    fun back() {
        if (choosingApp) choosingForDevice = null else close()
    }
    var handledBack by rememberSaveable { mutableIntStateOf(backRequest) }
    LaunchedEffect(backRequest) {
        if (handledBack != backRequest) {
            handledBack = backRequest
            back()
        }
    }
    LaunchedEffect(connected, deviceId) {
        if (connected && apps.isEmpty()) refreshApps()
    }
    LibraryDialog(if (choosingApp) "选择应用" else "自定义遥控按键", "remote-layout-editor", { back() }, subtitle = deviceName) {
        if(choosingApp) ApplicationLibraryPanel(apps, emptyList(),connected,appsLoading,appsError,refreshApps,
            {app ->add(RemoteShortcut("app",app.packageName,(app.label ?: app.packageName).take(40)));choosingForDevice=null},selectionAvailable=deviceId!=null)
        else Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
            Text("为这台电视添加常用按键与应用入口，按保存顺序显示在标准遥控器中。最多8项；基础遥控按键保持可用。",color=RemoteColors.Secondary)
            if(deviceId==null)Text("请先选择一台电视",color=RemoteColors.Secondary)
            layout.shortcuts.forEachIndexed {index,item ->
                Surface(color=RemoteColors.Surface) {
                    Column(Modifier.fillMaxWidth().padding(12.dp)) {
                        Text(item.label,style=MaterialTheme.typography.bodyLarge)
                        Row {
                            IconButton({saveLayout(layout.move(index,-1))},enabled=index>0,modifier=Modifier.size(48.dp)){Icon(ManagementIcons.Up,"上移 ${item.label}")}
                            IconButton({saveLayout(layout.move(index,1))},enabled=index<layout.shortcuts.lastIndex,modifier=Modifier.size(48.dp)){Icon(LibraryIcons.Down,"下移 ${item.label}")}
                            TextButton({saveLayout(layout.copy(shortcuts=layout.shortcuts.filterIndexed {i,_->i!=index}))},modifier=Modifier.heightIn(min=48.dp)){Text("移除",color=RemoteColors.Warning)}
                        }
                    }
                }
            }
            OutlinedButton({choosingForDevice=deviceId},enabled=deviceId!=null&&layout.shortcuts.size<8,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)){Text("添加应用快捷键")}
            FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                configurableRemoteKeys.forEach {key ->
                    FilterChip(layout.shortcuts.any {it.kind=="key"&&it.value==key}, {add(RemoteShortcut("key",key,configurableKeyLabel(key)))},
                        enabled=deviceId!=null&&layout.shortcuts.size<8&&layout.shortcuts.none {it.kind=="key"&&it.value==key},
                        label={Text(configurableKeyLabel(key))},modifier=Modifier.heightIn(min=48.dp))
                }
            }
        }
    }
}

@Composable
fun RemoteShortcutKeys(layout: RemoteLayout, connected: Boolean, onKey: (String) -> Unit, onApp: (String) -> Unit) {
    layout.shortcuts.chunked(3).forEach {row ->
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            row.forEach {item ->
                OutlinedButton({if(item.kind=="app")onApp(item.value)else onKey(item.value)},enabled=connected,
                    modifier=Modifier.weight(1f).heightIn(min=48.dp),shape=MaterialTheme.shapes.small) {
                    Icon(if(item.kind=="app") ManagementIcons.Apps else ManagementIcons.Remote,null,Modifier.size(20.dp))
                    Spacer(Modifier.width(4.dp));Text(item.label,maxLines=2,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                }
            }
            repeat(3-row.size){Spacer(Modifier.weight(1f))}
        }
    }
}
