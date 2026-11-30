package ernest.airc

fun fileTaskSections(batch: BatchTransferState, transfer: FileTransferState, download: UrlDownloadState,
    storage: StorageAnalysisState, apk: ApkInspectionState, installation: AppInstallationState, media: FileMediaState,
    vararg otherTransfers: FileTransferState): List<String> = buildList {
    if (batch.noticeId != null || batch.running || batch.paused || batch.readyToSave || batch.error != null) add("batch")
    for (task in listOf(transfer, *otherTransfers)) {
        if (task.noticeId != null || task.phase != "idle" || task.running || task.readyToSave || task.proposal != null || task.error != null) {
            add(task.operation)
        }
    }
    if (download.noticeId != null || download.phase != "idle" || download.error != null) add("url")
    if (storage.noticeId != null || storage.busy || storage.report != null || storage.error != null) add("storage")
    if (apk.noticeId != null || installation.noticeId != null || apk.busy || apk.info != null || apk.error != null || installation.busy || installation.message != null || installation.error != null) add("apk")
    if (media.noticeId != null || media.busy || media.message != null || media.error != null || media.resourceId != null || media.publicationId != null || media.retainedCopies.isNotEmpty()) add("media")
}.distinct()

fun fileTaskTitle(section: String): String = when (section) {
    "batch" -> "文件传输"
    "upload" -> "文件上传"
    "download" -> "文件下载"
    "delete" -> "文件删除"
    "url" -> "网址下载"
    "storage" -> "存储分析"
    "apk" -> "APK 信息与安装"
    "media" -> "被控设备播放"
    else -> "文件任务"
}

enum class FileTaskType(val title: String) {
    UPLOAD("上传"), DOWNLOAD("下载"), URL("网址下载"), DELETE("删除"), STORAGE("存储分析"), APK("应用"), MEDIA("播放")
}
data class FileTaskGroup(val type: FileTaskType, val sections: List<String>, val count: Int)
fun groupFileTaskSections(sections: List<String>, batchUpload: Boolean = false, apkCount: Int = 1): List<FileTaskGroup> =
    FileTaskType.entries.map { type ->
        val matching=sections.distinct().filter { section -> when(section) {
            "upload" -> FileTaskType.UPLOAD
            "download" -> FileTaskType.DOWNLOAD
            "batch" -> if(batchUpload) FileTaskType.UPLOAD else FileTaskType.DOWNLOAD
            "url" -> FileTaskType.URL
            "delete" -> FileTaskType.DELETE
            "storage" -> FileTaskType.STORAGE
            "apk" -> FileTaskType.APK
            else -> FileTaskType.MEDIA
        } == type }
        FileTaskGroup(type,matching,matching.sumOf { if(it=="apk") apkCount else 1 })
    }.sortedBy { it.count == 0 }
fun fileTaskGroups(batch: BatchTransferState, transfer: FileTransferState, download: UrlDownloadState,
    storage: StorageAnalysisState, apk: ApkInspectionState, installation: AppInstallationState, media: FileMediaState,
    vararg otherTransfers: FileTransferState): List<FileTaskGroup> {
    val apkPresent=apk.noticeId!=null || apk.busy || apk.info!=null || apk.error!=null
    val installationPresent=installation.noticeId!=null || installation.busy || installation.message!=null || installation.error!=null
    return groupFileTaskSections(fileTaskSections(batch,transfer,download,storage,apk,installation,media,*otherTransfers),batch.uploadSelection,
        (if(apkPresent) 1 else 0)+(if(installationPresent) 1 else 0))
}

data class FileTaskFeedback(val section: String, val message: String, val identity: String)

fun fileTaskFeedback(section: String, message: String, noticeId: String?): FileTaskFeedback =
    FileTaskFeedback(section, message, "$section:${noticeId ?: "current"}")

fun fileTaskFeedbacks(
    batch: BatchTransferState,
    transfer: FileTransferState,
    download: UrlDownloadState,
    storage: StorageAnalysisState,
    apk: ApkInspectionState,
    installation: AppInstallationState,
    media: FileMediaState,
    vararg otherTransfers: FileTransferState,
): List<FileTaskFeedback> = buildList {
    val transfers = listOf(transfer, *otherTransfers)
    if (batch.running || batch.paused || batch.readyToSave) add(fileTaskFeedback("batch", "批量传输任务可查看", batch.noticeId))
    for (task in transfers.filter { it.proposal != null }) {
        add(fileTaskFeedback(task.operation, "有文件操作等待确认", task.noticeId))
    }
    if (installation.proposal != null) add(fileTaskFeedback("apk", "有 APK 安装等待确认", installation.noticeId))
    for (task in transfers.filter { it.running && it.proposal == null }) {
        add(fileTaskFeedback(task.operation, "文件任务正在进行，可查看进度", task.noticeId))
    }
    if (installation.busy || apk.busy) add(fileTaskFeedback("apk", "APK 操作正在进行", installation.noticeId ?: apk.noticeId))
    if (download.busy) add(fileTaskFeedback("url", "正在处理网址下载", download.noticeId))
    if (media.busy) add(fileTaskFeedback("media", "正在准备播放", media.noticeId))
    if (storage.busy) add(fileTaskFeedback("storage", "正在分析存储", storage.noticeId))
    for (task in transfers.filter { it.readyToSave }) {
        add(fileTaskFeedback(task.operation, "文件已下载，可保存到本机", task.noticeId))
    }

    for (section in fileTaskSections(batch, transfer, download, storage, apk, installation, media, *otherTransfers)) {
        if (any { it.section == section }) continue
        val id = when (section) {
            "batch" -> batch.noticeId
            "url" -> download.noticeId
            "storage" -> storage.noticeId
            "apk" -> installation.noticeId ?: apk.noticeId
            "media" -> media.noticeId
            else -> transfers.firstOrNull { it.operation == section }?.noticeId
        }
        add(fileTaskFeedback(section, "可查看${fileTaskTitle(section)}结果", id))
    }
}
