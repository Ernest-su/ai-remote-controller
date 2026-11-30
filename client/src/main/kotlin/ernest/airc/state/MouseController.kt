package ernest.airc

import kotlinx.coroutines.CoroutineScope

fun MouseController(scope: CoroutineScope, runtime: RuntimeConnection): MouseController =
    MouseController(scope, runtime::toolWriter)
