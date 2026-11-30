package ernest.airc

import kotlinx.coroutines.CoroutineScope
import kotlinx.serialization.json.JsonObject

class AppInstallationController(scope: CoroutineScope, private val runtime: RuntimeConnection) :
    TargetAppInstallationController(scope, { bindInstallation(runtime, runtime.transferTarget()) }) {
    internal fun prepareCatalog(apk: TargetApkInfo, update: Boolean, target: RuntimeTransferTarget) =
        prepareCatalogApk(apk, update) {
            check(target == runtime.transferTarget()) { "目标连接已改变，请重新推送" }
            bindInstallation(runtime, target)
        }
}

private fun bindInstallation(runtime: RuntimeConnection, target: RuntimeTransferTarget) = object : AppInstallationTarget {
    override fun checkCurrent() = runtime.checkTransferTarget(target)

    override suspend fun request(tool: String, args: JsonObject): String =
        runtime.requestAt(target, tool, args)

    override suspend fun approveInstall(arguments: JsonObject): String = runtime.approveInstallAt(target, arguments)
}
