package ernest.airc

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File

class FileTaskNavigationUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun taskEntryAndNoticeShareResultsWithoutCreationFormsAndRestore() {
        var dark by mutableStateOf(false)
        var busy by mutableStateOf(false)
        var operationSection by mutableStateOf("download")
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.5f)) {
                RemoteTheme(dark) { Surface(Modifier.width(320.dp).height(640.dp)) {
                    FileBrowserPanel(FileBrowserState(loaded=true), true, {}, {}, {}, {}, {},
                        operationSection=operationSection, operationActive=busy,
                        taskFeedbacks = listOf(fileTaskFeedback(operationSection, "有文件任务结果可查看", "fixture")),
                        taskSections=listOf("download", "url"), transfer={ section ->
                            when(section) {
                                "task:download" -> FileTransferPanel(FileTransferState(operation="download",phase="completed",readyToSave=true),"inbox","",true,{error("select")},{error("upload")},{},{},tasksOnly=true)
                                "task:url" -> UrlDownloadPanel(UrlDownloadState(phase="completed"),true,true,{error("url")},{error("name")},{error("start")},{},{},tasksOnly=true) {}
                                else -> Text("操作表单:$section")
                            }
                        })
                } }
            }
        }
        for (mode in listOf(false,true)) {
            compose.runOnIdle { dark=mode }
            compose.onNodeWithTag("files-task-view").performClick()
            compose.onNodeWithText("文件任务").assertIsDisplayed()
            compose.onNodeWithText("保存已下载文件").assertIsDisplayed()
            compose.onNodeWithText("选择本地文件").assertDoesNotExist()
            compose.onNodeWithTag("url-download-address").assertDoesNotExist()
            compose.onNodeWithText("开始下载").assertDoesNotExist()
            compose.runOnIdle { busy=true }
            restoration.emulateSavedInstanceStateRestore()
            compose.onNodeWithText("文件任务").assertIsDisplayed()
            File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null),"file-tasks-${if(mode) "dark" else "light"}.png").outputStream().use {
                compose.onNodeWithTag("files-tools-dialog").captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG,100,it)
            }
            compose.onNodeWithTag("files-tools-dialog-close").performClick()
            compose.onNodeWithTag("files-overflow").performClick()
            compose.onNodeWithText("批量传输").assertDoesNotExist()
            compose.onNodeWithText("文件操作与任务").assertDoesNotExist()
            compose.onNodeWithText("文件任务").performClick()
            compose.onNodeWithText("保存已下载文件").assertIsDisplayed()
            compose.onNodeWithTag("files-tools-dialog-close").performClick()
            compose.runOnIdle { busy=false }
        }
        compose.runOnIdle { operationSection = "url" }
        compose.onNodeWithTag("files-task-view").performClick()
        compose.onNodeWithTag("file-task-tab-url").assertIsSelected()
        compose.onNodeWithText("保存已下载文件").assertDoesNotExist()
    }

    @Test fun switchingSessionsDismissesOldFileDialogsButHonorsNewFormRequests() {
        var session by mutableStateOf("first")
        var visible by mutableStateOf(true)
        var requestedForm by mutableStateOf<String?>(null)
        compose.setContent {
            RemoteTheme {
                val pages = rememberSaveableStateHolder()
                if (visible) pages.SaveableStateProvider("files") {
                    FileBrowserPanel(FileBrowserState(loaded = true, entries = listOf(TargetFileEntry("sample.txt", "file", 0))), true, {}, {}, {}, {}, {},
                        onCreateDirectory = { error("Unexpected directory creation") },
                        taskSections = listOf("upload"),
                        selectionDeviceKey = session,
                        requestedFileForm = requestedForm,
                        onFileFormOpened = { requestedForm = null },
                        transfer = { section -> Text("$session / $section") },
                    )
                }
            }
        }
        compose.onNodeWithTag("files-create-directory").performClick()
        compose.onNodeWithTag("files-directory-dialog").assertIsDisplayed()
        compose.runOnIdle { visible = false }
        compose.runOnIdle { session = "second"; visible = true }
        compose.onNodeWithTag("files-directory-dialog").assertDoesNotExist()
        compose.runOnIdle { requestedForm = "tasks" }
        compose.onNodeWithTag("files-tools-dialog").assertIsDisplayed()
        compose.runOnIdle { visible = false }
        compose.runOnIdle { session = "third"; visible = true }
        compose.onNodeWithTag("files-tools-dialog").assertDoesNotExist()
        compose.runOnIdle { session = "fourth"; requestedForm = "url" }
        compose.onNodeWithTag("files-tools-dialog").assertIsDisplayed()
        compose.onNodeWithText("fourth / url").assertIsDisplayed()
        compose.onNodeWithTag("files-tools-dialog-close").performClick()
        compose.onNodeWithTag("files-page").performScrollToNode(hasTestTag("file-more-sample.txt"))
        compose.onNodeWithTag("file-more-sample.txt").performClick()
        compose.onNodeWithText("查看属性").performClick()
        compose.onNodeWithTag("files-properties-dialog").assertIsDisplayed()
        compose.runOnIdle { visible = false }
        compose.runOnIdle { session = "fifth"; visible = true }
        compose.onNodeWithTag("files-properties-dialog").assertDoesNotExist()
    }

    @Test fun completedSingleMediaUploadOpensPlayerFormForUploadedPath() {
        val uploaded = FileTransferState(operation = "upload", phase = "completed",
            sourceName = "camera.png", root = "downloads", path = "Pictures/renamed.png")
        var transfer by mutableStateOf(uploaded.copy(phase = "uploading", running = true))
        var requestedForm by mutableStateOf<String?>(null)
        val choices = mutableListOf<Pair<String, String>>()
        compose.setContent {
            RemoteTheme {
                FileBrowserPanel(FileBrowserState(loaded = true, root = "inbox", path = "Other"), true,
                    {}, {}, {}, {}, {},
                    taskSections = listOf("upload"),
                    requestedFileForm = requestedForm,
                    onFileFormOpened = { requestedForm = null },
                    transfer = { section ->
                        when (section) {
                            "task:upload" -> CompletedUploadPlayerAction(transfer, true, false) { root, path ->
                                choices.add(root to path)
                                requestedForm = "media"
                            }
                            "media" -> Text("测试播放器选择")
                        }
                    })
            }
        }
        compose.onNodeWithTag("files-tools").performClick()
        compose.onNodeWithText("选择电视播放器").assertDoesNotExist()
        compose.runOnIdle { transfer = uploaded.copy(sourceName = null) }
        compose.onNodeWithText("选择电视播放器").assertDoesNotExist()
        compose.runOnIdle { transfer = uploaded.copy(path = "Pictures/notes.txt") }
        compose.onNodeWithText("选择电视播放器").assertDoesNotExist()
        compose.runOnIdle { transfer = uploaded }
        compose.onNodeWithText("选择电视播放器").assertIsEnabled()
        compose.runOnIdle { assertTrue(choices.isEmpty()) }
        compose.onNodeWithText("选择电视播放器").performClick()
        compose.onNodeWithText("测试播放器选择").assertIsDisplayed()
        compose.runOnIdle { assertEquals(listOf("downloads" to "Pictures/renamed.png"), choices) }
    }

    @Test fun fileTaskBackDeclinesOverwriteBeforeClosingTheTask() {
        val fileBack = mutableStateOf<(() -> Unit)?>(null)
        val proposal = FileActionProposal("fixture", "overwrite", "downloads", "nested/old.txt", exists = true)
        var transferState by mutableStateOf(FileTransferState(operation = "upload", proposal = proposal))
        val decisions = mutableListOf<Boolean>()
        compose.setContent {
            RemoteTheme {
                FileBrowserPanel(FileBrowserState(loaded = true, path = "nested"), true, {}, {}, {}, {}, {},
                    selectionBackHandler = { active, cancel -> BindFileSelectionBack(fileBack, active, cancel) },
                    transfer = { section ->
                        if (section == "upload") {
                            FileTransferPanel(transferState, "downloads", "nested", true, {}, {}, {}, {},
                                onConfirm = { accepted ->
                                    decisions.add(accepted)
                                    transferState = transferState.copy(proposal = null)
                                }, tasksOnly = true)
                        }
                    })
            }
        }
        compose.onNodeWithTag("files-upload").performClick()
        compose.onNodeWithText("确认覆盖").assertIsDisplayed()
        compose.runOnIdle { checkNotNull(fileBack.value).invoke() }
        compose.onNodeWithText("确认覆盖").assertDoesNotExist()
        compose.onNodeWithTag("files-tools-dialog").assertIsDisplayed()
        compose.runOnIdle { checkNotNull(fileBack.value).invoke() }
        compose.onNodeWithTag("files-tools-dialog").assertDoesNotExist()
        compose.onNodeWithText("nested").assertExists()
        compose.runOnIdle { assertEquals(listOf(false), decisions) }
    }

    @Test fun emptyTasksContainNoUploadOrDownloadSelection() {
        compose.setContent { RemoteTheme { FileBrowserPanel(FileBrowserState(loaded=true),true,{},{},{},{},{},transfer={ Text("unexpected form") }) } }
        compose.onNodeWithTag("files-tools").performClick()
        compose.onNodeWithText("暂无文件任务").assertIsDisplayed()
        compose.onNodeWithText("unexpected form").assertDoesNotExist()
        compose.onNodeWithTag("files-tools-dialog-close").performClick()
        compose.onNodeWithTag("files-upload").performClick()
        compose.onNodeWithText("unexpected form").assertIsDisplayed()
    }

    @Test fun multipleUploadUsesOnePickerAndTaskPanelHasNoSecondPicker() {
        var selects=0;var uploads=0
        val batch=BatchTransferState(names=listOf("one.txt","two.txt"),uploadSelection=true)
        compose.setContent { RemoteTheme { Column {
            BatchUploadPanel(batch,FileBrowserState(),true,{selects++},{uploads++})
            BatchTransferPanel(batch.copy(paused=true),true,{},{},{},{})
        } } }
        compose.onAllNodesWithText("选择本地文件").assertCountEquals(1)
        compose.onNodeWithText("选择本地文件").performClick()
        compose.onNodeWithText("上传选中的 2 个文件").performClick()
        compose.runOnIdle { assertEquals(1,selects);assertEquals(1,uploads) }
        compose.onNodeWithText("继续原设备上的传输").assertIsEnabled()
        compose.onNodeWithText("从当前目录选择要下载的文件").assertDoesNotExist()
    }
    @Test fun completedDownloadsDoNotDisableLocalSelectionOrLeakFeedbackToUpload() {
        var names by mutableStateOf(listOf("new.txt"))
        var transfer by mutableStateOf(FileTransferState(operation = "download", readyToSave = true))
        var batch by mutableStateOf(BatchTransferState())
        var available by mutableStateOf(true)
        var selected=0
        val restoration=StateRestorationTester(compose)
        restoration.setContent { RemoteTheme { Column {
            UploadFilesPanel(names,1,FileBrowserState(),available,uploadSubmissionBlocked(transfer,batch),{selected++},{_,_->error("blocked upload")},{error("blocked batch")})
            FileOperationFeedback("upload",null,"文件已分别保存，同名文件已自动改名","文件已保存")
        } } }
        compose.onNodeWithText("选择本地文件").assertIsEnabled().performClick()
        compose.onNodeWithText("推送选中文件").assertIsNotEnabled()
        compose.onNodeWithText("文件已分别保存，同名文件已自动改名").assertDoesNotExist()
        compose.onNodeWithText("文件已保存").assertDoesNotExist()
        compose.runOnIdle {
            transfer = transfer.copy(readyToSave = false)
            batch = batch.copy(paused = true)
        }
        compose.onNodeWithText("选择本地文件").assertIsEnabled()
        compose.onNodeWithText("推送选中文件").assertIsNotEnabled()
        compose.runOnIdle { names=listOf("one.txt","two.txt");available=false }
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("选择本地文件").assertIsEnabled().performClick()
        compose.onNodeWithText("上传选中的 2 个文件").assertIsNotEnabled()
        compose.runOnIdle { assertEquals(2,selected);batch=batch.copy(paused=false);available=true }
        compose.onNodeWithText("选择本地文件").assertIsEnabled()
        compose.onNodeWithText("上传选中的 2 个文件").assertIsEnabled()
    }

}
