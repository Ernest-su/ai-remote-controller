package ernest.airc

import kotlinx.coroutines.delay
import kotlinx.serialization.json.*

private val downloadJson = Json { ignoreUnknownKeys = true }

fun TransferProgress.requireDataPath() {
    check(id.matches(Regex("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}")) &&
        dataPath == "/transfers/$id/data" && sizeBytes >= 0) { "无效传输任务描述" }
}

suspend fun FileBrowserTarget.prepareDownload(
    root: String,
    path: String,
    onProgress: (TransferProgress) -> Unit,
): TransferProgress {
    val expectedName = path.substringAfterLast('/')
    fun validate(task: TransferProgress, expectedId: String?) {
        task.requireDataPath()
        check(expectedId == null || task.id == expectedId) { "传输任务 ID 不匹配" }
        check(task.root == root && task.direction == "download" &&
            validTargetFileName(task.name) && task.name == expectedName) { "下载任务与目标文件不匹配" }
        checkCurrent()
    }

    var task = downloadJson.decodeFromString<TransferProgress>(
        request("task.start", buildJsonObject {
            put("root", root)
            put("direction", "download")
            put("path", path)
        }),
    )
    validate(task, null)
    onProgress(task)
    val id = task.id
    while (task.phase == "hashing") {
        delay(500)
        task = downloadJson.decodeFromString(request("task.progress", buildJsonObject { put("id", id) }))
        validate(task, id)
        onProgress(task)
    }
    check(task.phase == "ready" && task.sha256?.matches(Regex("[a-f0-9]{64}")) == true) {
        task.error ?: "下载任务尚未就绪"
    }
    return task
}
