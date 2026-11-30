package ernest.airc

import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle

@Composable
internal fun MediaControls(state: RemoteUiState, model: RemoteViewModel) {
    val control by model.mediaControl.state.collectAsState()
    val session by model.runtimeSession.collectAsState()
    val volume by model.remoteVolume.state.collectAsState()
    val volumeSetting by model.remoteVolume.setting.collectAsState()
    RemoteKeyLifecycle(model.remoteKeys)
    ObserveMediaPlayback(state, model)
    CompositionLocalProvider(LocalRemoteKeySender provides model.remoteKeys) {
        MediaControlPage(model.mediaControl, control, state.connected, state.tools,
            connectionKey = session?.let { "${it.deviceId}:${it.generation}" },
        ) {
            PlaybackVolumeControls(
                volume, state.connected, volumeSetting,
                model.remoteVolume::setFraction, model::key,
                keysAvailable = "remote.key" in state.tools, sliderAvailable = "media.volume" in state.tools,
            )
        }
    }
}


@Composable
internal fun ObserveMediaPlayback(state: RemoteUiState, model: RemoteViewModel) {
    val available = state.connected && "media.status" in state.tools
    val session by model.runtimeSession.collectAsState()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(available, session, lifecycle) {
        if (available && session != null) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { model.mediaControl.observe() }
        }
    }
}
