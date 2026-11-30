package ernest.airc

import kotlinx.coroutines.CoroutineScope

fun RemoteVolumeController(scope: CoroutineScope, runtime: RuntimeConnection, onError: (String) -> Unit): RemoteVolumeController =
    RemoteVolumeController(scope, runtime.homeControlTargets("media.volume"), onError)
