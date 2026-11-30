package ernest.airc

import kotlinx.coroutines.CoroutineScope

fun ScreenPowerController(scope: CoroutineScope, runtime: RuntimeConnection, onError: (String) -> Unit): ScreenPowerController =
    ScreenPowerController(scope, runtime.homeControlTargets("screen.power"), onError)
