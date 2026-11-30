package ernest.airc

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner

@Composable
internal fun ConnectionBadge(connected: Boolean, connecting: Boolean, deviceName: String, compact: Boolean = false, onClick: () -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val state by lifecycle.currentStateFlow.collectAsState()
    RemoteConnectionBadge(connected, connecting, deviceName, state.isAtLeast(Lifecycle.State.STARTED), compact, onClick)
}
