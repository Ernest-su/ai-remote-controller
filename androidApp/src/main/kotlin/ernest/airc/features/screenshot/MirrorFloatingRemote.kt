package ernest.airc

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp

/** The same overlay survives inline/fullscreen changes; only its viewport bounds change. */
@Composable
internal fun BoxScope.MirrorFloatingRemote(state: RemoteUiState, model: RemoteViewModel, onClose: () -> Unit, onResults: () -> Unit, fullscreen: Boolean = false) {
    val configuration=LocalConfiguration.current
    val screenWidth=configuration.screenWidthDp.dp
    val screenHeight=configuration.screenHeightDp.dp
    val layouts = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    val compact = rememberSaveable { mutableStateOf(true) }
    val position = rememberMirrorRemoteOffset()
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val lifecycleState by lifecycle.currentStateFlow.collectAsState()
    MirrorOverlayTheme(fullscreen) {
        FloatingMirrorRemoteLayout(
            position, compact, state.floatingRemoteTransparency,
            active = lifecycleState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED),
            releaseKeys = model.remoteKeys::cancelAll, onClose = onClose,
            color = if (fullscreen) RemoteColors.Background else RemoteColors.Surface,
            viewportWidth = screenWidth, viewportHeight = screenHeight,
            border = BorderStroke(RemoteDimensions.MirrorRemoteBorderWidth, RemoteColors.FloatingBorder),
            layoutIcon = { isCompact ->
                Icon(painterResource(if (isCompact) R.drawable.ic_remote_full else R.drawable.ic_remote_compact), null)
            },
            compactRemote = { CompactMirrorRemote(state, model, it) },
            fullRemote = { layouts.SaveableStateProvider("full") { RemoteControls(state, model, showResults = onResults) } },
        )
    }
}
