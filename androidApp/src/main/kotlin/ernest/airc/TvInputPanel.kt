package ernest.airc

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import android.view.WindowManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController

@Composable
internal fun TvInputPanel(state: RemoteUiState, model: RemoteViewModel, requestEditorFocus: Boolean = false) {
    val input by model.tvInput.state.collectAsState()
    val view = LocalView.current
    // This editor lives in its own Dialog window; the Activity's adjustResize does not apply.
    DisposableEffect(view) {
        val window = (view.parent as? DialogWindowProvider)?.window
        val previous = window?.attributes?.softInputMode
        onDispose { if (previous != null) window?.setSoftInputMode(previous) }
    }
    SideEffect {
        (view.parent as? DialogWindowProvider)?.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    }
    val clipboard = LocalClipboardManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    LaunchedEffect(state.selected, state.connected) {
        model.tvInput.selectTarget(state.selected)
        if (state.connected) model.tvInput.refresh(true)
    }
    LaunchedEffect(input.message) {
        if (input.message != null && input.draft.isEmpty()) { focus.clearFocus(); keyboard?.hide() }
    }
    TvInputContent(input, state.history.find { it.id == state.selected }?.visibleName ?: "尚未选择电视", state.connected,
        model.tvInput::edit, model.tvInput::mode, { model.tvInput.send(state.connected) },
        { clipboard.getText()?.text?.let(model.tvInput::edit) }, { model.key("delete") }, { model.key("enter") },
        { model.tvInput.enable(state.connected) }, { model.tvInput.refresh(state.connected) },
        { model.tvInput.restore(state.connected) }, model.tvInput::cancel,
        direction = model::key, requestEditorFocus = requestEditorFocus)
}

@Composable
internal fun TvInputContent(input: TvInputState, targetName: String, connected: Boolean,
    edit: (String) -> Unit, mode: (TvInputMode) -> Unit, send: () -> Unit, pastePhone: () -> Unit,
    delete: () -> Unit, enter: () -> Unit, enable: () -> Unit, refresh: () -> Unit, restore: () -> Unit, cancel: () -> Unit, direction: (String) -> Unit = {}, requestEditorFocus: Boolean = false) {
    TvInputTarget(targetName, connected)
    TvInputMethodPanel(
        useIme = input.mode == TvInputMode.IME,
        fallbackTitle = TvInputMode.PASTE.title,
        fallbackDescription = "无需安装输入法，应用需允许粘贴",
        onUseIme = { mode(if (it) TvInputMode.IME else TvInputMode.PASTE) },
        busy = input.busy, connected = connected, imeAvailable = connected, status = input.ime,
        enable = enable, refresh = refresh, restore = restore,
    )
    TvTextDraftPanel(
        input.draft, connected, input.busy, edit, send, cancel,
        feedback = input.message ?: if (input.mode == TvInputMode.PASTE)
            "发送会替换电视剪贴板，不会自动同步两端内容。" else "仅提交文字；搜索或确认请使用下方回车。",
        error = input.error,
        progress = input.progress,
        invalid = "文字过长，请缩短后发送（最多 64 KB UTF-8）。".takeIf { input.draft.toByteArray().size > 65536 },
        modeReady = input.mode == TvInputMode.PASTE || input.ime?.let { it.aligned && it.selected } == true,
        requestEditorFocus = requestEditorFocus,
        onPaste = pastePhone,
    )
    TvTextEditingKeys(connected && !input.busy) { key ->
        when (key) {
            "delete" -> delete()
            "enter" -> enter()
            else -> direction(key)
        }
    }
    TvInputFocusHelp()
    Text("无需模型，需要可用的 ADB 连接。草稿只在本次 App 进程中保留，不保存输入历史。",
        style = MaterialTheme.typography.bodySmall, color = RemoteColors.Secondary)
}
