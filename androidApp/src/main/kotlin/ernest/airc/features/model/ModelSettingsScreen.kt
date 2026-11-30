package ernest.airc

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

@Composable
internal fun ModelSettings(state: RemoteUiState, model: RemoteViewModel) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val lifecycleState by lifecycle.currentStateFlow.collectAsState()
    var backgroundGeneration by remember(lifecycle) { mutableLongStateOf(0L) }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) backgroundGeneration++
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    ModelProfileEditor(
        model.profiles, state.connected, state.modelConfigured, model::syncModelProfile, model::clearTargetModel,
        targetBusy = state.busy || state.submitting,
        foreground = lifecycleState.isAtLeast(Lifecycle.State.RESUMED),
        backgroundGeneration = backgroundGeneration,
    )
}
