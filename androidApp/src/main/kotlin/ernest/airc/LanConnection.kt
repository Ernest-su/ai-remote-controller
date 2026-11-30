package ernest.airc

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

data class ManualConnectionTarget(val host: String, val adbPort: Int, val runtimePort: Int)

/** Only an explicit connection action may fall back from the LAN service to ADB deployment. */
internal suspend fun connectLanOrDeploy(
    target: ManualConnectionTarget,
    connectRuntime: suspend () -> Unit,
    deploy: suspend () -> Unit,
    onDeploying: (String) -> Unit,
    onDeploymentFailed: (ManualConnectionTarget) -> Unit,
) {
    var alignmentRequired = false
    try {
        connectRuntime()
        return
    } catch (e: Exception) {
        currentCoroutineContext().ensureActive()
        if (e is RuntimeDeviceChanged) throw e
        alignmentRequired = e is RuntimeAlignmentRequired
    }
    onDeploying((if (alignmentRequired) "被控端程序与当前 App 不一致，正在升级配套版本；" else "遥控服务连接失败，") + "正在尝试通过 ADB ${target.host}:${target.adbPort} 自动部署，请在目标设备上允许授权…")
    try {
        deploy()
    } catch (e: Exception) {
        currentCoroutineContext().ensureActive()
        if (e is RuntimeDeviceChanged) throw e
        onDeploymentFailed(target)
        throw IllegalStateException("自动部署失败（${target.host}:${target.adbPort}）：${e.message ?: "连接失败"}。已填入目标设备 IP，请检查 ADB 端口与授权后重试，或使用无线调试配对。", e)
    }
}


/** Try other ports only if establishing the ADB session itself failed. */
internal suspend fun <T> connectTcpRecovery(ports: List<Int>, connect: suspend (Int) -> T): T {
    for ((index, port) in ports.withIndex()) {
        try {
            return connect(port)
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            if ((error is CancellationException && error !is TimeoutCancellationException) ||
                index == ports.lastIndex
            ) throw error
        }
    }
    error("未配置 ADB 连接端口")
}
