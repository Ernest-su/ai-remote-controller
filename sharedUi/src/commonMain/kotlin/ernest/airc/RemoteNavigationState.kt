package ernest.airc

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue

class RemoteNavigationState(
    initialPage: RemotePage = RemotePage.REMOTE,
    initialDeviceOrigin: RemotePage = RemotePage.REMOTE,
    initialSelectedRemoteType: RemotePage = RemotePage.REMOTE,
    initialResultOrigin: RemotePage = RemotePage.MENU,
    initialRemoteTypeOrigin: RemotePage = RemotePage.REMOTE_TYPES,
) {
    var page by mutableStateOf(initialPage)
        private set

    var selectedRemoteType by mutableStateOf(initialSelectedRemoteType)
        private set

    private var deviceOrigin = initialDeviceOrigin
    private var resultOrigin = initialResultOrigin
    private var remoteTypeOrigin = initialRemoteTypeOrigin

    fun navigate(next: RemotePage) {
        if (next == page) return
        if (next == RemotePage.RESULTS && !(page == RemotePage.DEVICES && deviceOrigin == next)) {
            resultOrigin = page
        }
        if (next == RemotePage.DEVICES) deviceOrigin = page
        if (next in remoteTypePages) {
            if (next != RemotePage.REMOTE &&
                !(page == RemotePage.DEVICES && deviceOrigin == next) &&
                !(page == RemotePage.RESULTS && resultOrigin == next)) {
                remoteTypeOrigin = if (page == RemotePage.MENU) RemotePage.MENU else RemotePage.REMOTE_TYPES
            }
            selectedRemoteType = next
        }
        page = next
    }

    fun backDestination(): RemotePage = when {
        page == RemotePage.RESULTS -> resultOrigin
        page != RemotePage.REMOTE && page in remoteTypePages -> remoteTypeOrigin
        else -> page.backDestination(deviceOrigin)
    }

    fun back() = navigate(backDestination())

    companion object {
        internal val Saver = listSaver(
            save = { state: RemoteNavigationState ->
                listOf(state.page.name, state.deviceOrigin.name, state.selectedRemoteType.name,
                    state.resultOrigin.name, state.remoteTypeOrigin.name)
            },
            restore = { names ->
                RemoteNavigationState(
                    RemotePage.valueOf(names[0]), RemotePage.valueOf(names[1]),
                    RemotePage.valueOf(names[2]),
                    names.getOrNull(3)?.let(RemotePage::valueOf) ?: RemotePage.MENU,
                    names.getOrNull(4)?.let(RemotePage::valueOf) ?: RemotePage.REMOTE_TYPES,
                )
            },
        )
    }
}

@Composable
fun rememberRemoteNavigationState(): RemoteNavigationState =
    rememberSaveable(saver = RemoteNavigationState.Saver) { RemoteNavigationState() }

fun remoteScreenShouldStayOn(page: RemotePage, enabled: Boolean, connected: Boolean, foreground: Boolean): Boolean =
    enabled && connected && foreground && (page in remoteTypePages || page == RemotePage.SCREENSHOT)
