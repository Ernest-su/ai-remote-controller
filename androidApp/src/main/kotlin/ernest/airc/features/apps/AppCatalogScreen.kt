package ernest.airc

import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AppCatalogScreen(remote: RemoteUiState, model: RemoteViewModel) {
    DisposableEffect(model) {
        onDispose {
            model.appCatalog.cancel()
            model.catalogDelivery.dismissPending()
        }
    }
    val state by model.appCatalog.state.collectAsState()
    val delivery by model.catalogDelivery.state.collectAsState()
    val session by model.runtimeSession.collectAsState()
    val installation by model.appInstallation.state.collectAsState()
    val management by model.appManagement.state.collectAsState()
    val cache by model.appCache.state.collectAsState()
    val busy = state.busy || delivery.busy || installation.busy
    var scanner by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) scanner = true else model.appCatalog.error("需要相机权限才能扫码；也可直接输入地址。")
    }
    if (scanner) CatalogQrScanner({ scanner = false }, { value ->
        scanner = false
        if (!busy) model.appCatalog.scan(value)
    })
    val imageClient = remember { OkHttpClient() }
    DisposableEffect(imageClient) { onDispose { imageClient.dispatcher.cancelAll(); imageClient.connectionPool.evictAll(); imageClient.dispatcher.executorService.shutdown() } }
    val available = remote.connected && !remote.busy && !remote.submitting && !management.busy && !cache.busy &&
        setOf("apps.install", "apps.apk_info", "apps.open", "task.start").all { it in remote.tools }
    CatalogBrowserPanel(
        CatalogBrowserState(state.address, state.catalog, state.selectedUrl, state.recent, state.busy, state.bytes, state.total, state.error),
        busy, model.appCatalog::address, { model.appCatalog.load(it) }, model.appCatalog::removeRecent,
        model.appCatalog::cancel, onScan = { permission.launch(android.Manifest.permission.CAMERA) },
        onDownload = { app -> model.appCatalog.load(app.url, app) },
        statusMessage = when {
            !remote.connected -> "设备离线，可读取应用库和下载；连接电视后可安装运行。"
            !available -> "设备暂不能安装，请等待其他任务完成，或在服务管理中更新服务。"
            else -> null
        },
        contentIdentity = state.apk?.sha256, icon = { CatalogIcon(it, imageClient) },
    ) {
        state.apk?.let { apk -> item(key = "catalog-apk") {
            Surface(color = RemoteColors.Surface, shape = MaterialTheme.shapes.small) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("已解析 APK：${apk.name}", style = MaterialTheme.typography.titleMedium)
                    ApkMetadataRows(apk.packageName, apk.versionName, apk.versionCode, apk.minSdk, apk.abis, apk.file.length(), apk.sha256)
                    CatalogInstallPreparation(apk.sha256, available, busy,
                        connectionKey = session?.let { "${it.deviceId}:${it.generation}" },
                    ) { replace ->
                        if (session == null || session != model.runtimeSession.value) return@CatalogInstallPreparation
                        model.catalogDelivery.push(apk.file, apk.sha256, apk.packageName, apk.versionCode, replace, available)
                    }
                }
            }
        } }
        if (delivery.message != null || delivery.error != null || delivery.busy || installation.phase != "idle") item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                CatalogTransferStatus(
                    delivery.busy,
                    delivery.message.takeIf { delivery.busy || installation.phase == "idle" },
                    delivery.error,
                    "取消推送",
                    model.catalogDelivery::cancel,
                )
                AppInstallationPanel(installation, null, remote.connected, {}, model.appInstallation::confirm, model.appInstallation::cancel, tasksOnly = true)
            }
        }
    }
}

@Composable
private fun CatalogIcon(url: String, client: OkHttpClient) {
    val bitmap by produceState<ImageBitmap?>(null, url) {
        value = try {
            val bytes = execute(client.newCall(Request.Builder().url(url).build())) { response ->
                check(response.isSuccessful)
                val source = checkNotNull(response.body).source()
                source.request(512 * 1024L + 1)
                check(source.buffer.size <= 512 * 1024)
                source.buffer.readByteArray()
            }
            withContext(Dispatchers.IO) {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                check(bounds.outWidth in 1..8192 && bounds.outHeight in 1..8192)
                val options = BitmapFactory.Options().apply { inSampleSize = (maxOf(bounds.outWidth, bounds.outHeight) / 96).coerceAtLeast(1) }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.asImageBitmap()
            }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { null }
    }
    if (bitmap != null) Image(bitmap!!, null, Modifier.size(48.dp))
    else Icon(painterResource(R.drawable.ic_apps), null, Modifier.size(48.dp), tint = RemoteColors.Secondary)
}
