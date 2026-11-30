package ernest.airc

import kotlinx.coroutines.CoroutineScope

fun FileMediaController(scope: CoroutineScope, runtime: RuntimeConnection): FileMediaController =
    FileMediaController(scope, { runtimeFileBrowserConnection(runtime).fileBrowserTarget()::request }) { tool, args ->
        runtime.request("tool", tool, args)
    }
