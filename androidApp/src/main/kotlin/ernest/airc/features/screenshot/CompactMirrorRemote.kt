package ernest.airc

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier

@Composable
internal fun CompactMirrorRemote(state: RemoteUiState, model: RemoteViewModel, modifier: Modifier) {
    RemoteKeyLifecycle(model.remoteKeys)
    CompositionLocalProvider(LocalRemoteKeySender provides model.remoteKeys) {
        CompactMirrorControls(state.connected, { model.key(it) }, modifier)
    }
}
