package ernest.airc

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** UI fixtures only: callbacks do not modify any target device. */
class ManagementUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val entries = listOf(TargetFileEntry("notes.txt", "file", 24), TargetFileEntry("Photos", "directory"),
        TargetFileEntry("movie.mp4", "file", 7_340_032), TargetFileEntry("shortcut", "symlink"))
    private val apps = listOf(InstalledApp("example.music", "音乐", false), InstalledApp("example.settings", "设置", true))
    private fun screenshot(name: String, export: Boolean = false) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = if(export) checkNotNull(context.getExternalFilesDir(null)) else context.filesDir
        val file = java.io.File(directory, "$name.png")
        file.outputStream().use { compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun urlDownloadDraftDirectorySelectionAndOfflineSubmission() {
        val restoration = StateRestorationTester(compose)
        var state by mutableStateOf(UrlDownloadState())
        var available by mutableStateOf(true)
        var submissions = 0
        restoration.setContent { RemoteTheme {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                UrlDownloadPanel(state, available, state.url.startsWith("https://"),
                    { state = state.copy(url = it) }, { state = state.copy(name = it) }, { submissions++ }, {},
                    { state = state.copy(root = "downloads", directory = "") }) { selected ->
                    FileBrowserPanel(FileBrowserState(entries = entries, loaded = true), available, {}, {}, {}, {}, {},
                        onSelectDirectory = { state = state.copy(directory = "Photos"); selected() })
                }
            }
        } }
        compose.onNodeWithTag("url-download-address").performTextInput("https://example.org/file.bin")
        compose.onNodeWithTag("url-download-name").performTextInput("custom.bin")
        compose.onNodeWithText("选择保存目录").performScrollTo().performClick()
        compose.onNodeWithTag("file-row-notes.txt").assertDoesNotExist()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("选择此目录").performScrollTo().performClick()
        compose.onNodeWithTag("url-download-name").assertTextContains("custom.bin")
        compose.onNodeWithText("Downloads/Photos").assertExists()
        compose.onNodeWithText("开始下载").performScrollTo().performClick()
        assertEquals(1, submissions)
        compose.runOnIdle { available = false }
        compose.onNodeWithText("开始下载").assertIsNotEnabled()
    }

    @Test fun urlDownloadProgressAndFailureUseTextInNarrowDarkLayout() {
        var state by mutableStateOf(UrlDownloadState(phase = "downloading", busy = true, bytes = 25, total = 100, destination = "Downloads/file.bin"))
        compose.setContent { RemoteTheme(darkTheme = true) {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 1.5f)) {
                Surface(Modifier.width(320.dp).fillMaxHeight(), color = RemoteColors.Background) {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
                        UrlDownloadPanel(state, true, true, {}, {}, {}, {}, {}) { }
                    }
                }
            }
        } }
        compose.onNodeWithTag("url-download-status").performScrollTo().assertTextEquals("正在下载")
        compose.onNodeWithText("25% · 25 B / 100 B").assertExists()
        compose.onNodeWithText("取消下载").performScrollTo().assertIsEnabled()
        screenshot("url-download-dark-large", export = true)
        compose.runOnIdle { state = state.copy(phase = "failed", busy = false, error = "下载地址返回 HTTP 404") }
        compose.onNodeWithText("重试下载").performScrollTo().assertIsEnabled()
        compose.onNodeWithText("下载地址返回 HTTP 404").performScrollTo().assertIsDisplayed()
    }

    @Test fun previewRestoresAndSeparatesControllerPlaybackFromTargetAndApkInstall() {
        val restoration=StateRestorationTester(compose)
        var target="";var inspectedApk=""
        restoration.setContent {RemoteTheme {FileBrowserPanel(FileBrowserState(entries=entries+TargetFileEntry("sample.apk","file",100),loaded=true),true,{},{},{},{},{},
            onMedia={target=it.name},onApk={inspectedApk=it.name},previewContent={FileTextPreview("literal preview", "UTF-8", false)})}}
        compose.onNodeWithTag("files-page").performScrollToNode(hasText("movie.mp4"))
        compose.onNodeWithText("movie.mp4").performClick()
        compose.onNodeWithText("在主控设备播放").assertExists()
        assertEquals("",target)
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithTag("file-text-preview").assertExists()
        compose.onNodeWithText("改为在被控设备播放").performClick()
        assertEquals("movie.mp4",target)
        compose.onNodeWithTag("files-tools-dialog-close").performClick()
        compose.onNodeWithTag("files-page").performScrollToNode(hasText("sample.apk"))
        compose.onNodeWithText("sample.apk").performClick()
        assertEquals("sample.apk",inspectedApk)
        compose.onNodeWithText("APK 信息与安装").assertExists()
    }

    @Test fun gridAndCategoryFilterOnlyLoadedEntriesWithoutRequests() {
        var requests=0
        compose.setContent { RemoteTheme { FileBrowserPanel(FileBrowserState(entries=entries,loaded=true,nextCursor="shortcut"),true,
            {requests++},{},{requests++},{},{}) } }
        compose.onNodeWithTag("files-view").performClick()
        compose.onNodeWithTag("files-page").performScrollToNode(hasTestTag("files-category"))
        compose.onNodeWithTag("files-category").performClick()
        compose.onNodeWithTag("files-category-video").performClick()
        compose.onNodeWithTag("files-page").performScrollToNode(hasTestTag("file-row-movie.mp4"))
        compose.onNodeWithTag("file-row-movie.mp4").assertIsDisplayed()
        compose.onNodeWithTag("file-row-Photos").assertDoesNotExist()
        compose.onNodeWithTag("files-view").assertContentDescriptionEquals("切换列表视图")
        assertEquals(0,requests)
        compose.onNodeWithTag("files-page").performScrollToNode(hasText("加载下一页"))
        compose.onNodeWithText("加载下一页").performClick()
        assertEquals(1,requests)
    }

    @Test fun longPressSelectsWithoutSubmittingAndContextActionTargetsSelectedFile() {
        var deleted="";var inspected=""
        compose.setContent { RemoteTheme { FileBrowserPanel(FileBrowserState(entries=entries,loaded=true),true,{},{},{},{},{inspected=it.name},onDelete={deleted=it.name}) } }
        compose.onNodeWithTag("files-page").performScrollToNode(hasTestTag("file-row-notes.txt"))
        compose.onNodeWithText("notes.txt").performTouchInput { longClick() }
        compose.onNodeWithTag("files-clear-selection").assertIsDisplayed()
        assertEquals("",deleted);assertEquals("",inspected)
        compose.onNodeWithTag("files-delete").performClick()
        assertEquals("notes.txt",deleted)
        compose.onNodeWithTag("files-tools-dialog-close").performClick()
        compose.onNodeWithTag("files-clear-selection").performClick()
        compose.onNodeWithContentDescription("上传文件").assertIsDisplayed()
    }

    @Test fun hiddenFilesAndGridPreferenceSurviveRestoration() {
        val restoration=StateRestorationTester(compose)
        restoration.setContent { RemoteTheme { FileBrowserPanel(FileBrowserState(entries=entries+TargetFileEntry(".config","file",10),loaded=true),true,{},{},{},{},{}) } }
        compose.onNodeWithTag("file-row-.config").assertDoesNotExist()
        compose.onNodeWithTag("files-view").performClick()
        compose.onNodeWithTag("files-page").performScrollToNode(hasTestTag("files-category"))
        compose.onNodeWithTag("files-category").performClick()
        compose.onNodeWithText("显示隐藏文件").performScrollTo().performClick()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithTag("files-view").assertContentDescriptionEquals("切换列表视图")
        compose.onNodeWithTag("files-page").performScrollToNode(hasTestTag("file-row-.config"))
        compose.onNodeWithTag("file-row-.config").assertIsDisplayed()
    }

    @Test fun fileListPrioritizesFoldersAndKeepsActionsInMenu() {
        var entered = ""; var deleted = ""
        compose.setContent { RemoteTheme { Surface(color = RemoteColors.Background) {
            FileBrowserPanel(FileBrowserState(entries = entries, loaded = true), true, {}, {}, {}, { entered = it.name }, {},
                onDelete = { deleted = it.name })
        } } }
        compose.onNodeWithTag("files-page").performScrollToNode(hasTestTag("file-row-Photos"))
        val folder = compose.onNodeWithTag("file-row-Photos").fetchSemanticsNode().positionInRoot.y
        val movie = compose.onNodeWithTag("file-row-movie.mp4").fetchSemanticsNode().positionInRoot.y
        assertTrue(folder < movie)
        compose.onNodeWithText("Photos").performClick(); assertEquals("Photos", entered)
        compose.onNodeWithText("删除").assertDoesNotExist()
        compose.onNodeWithTag("file-more-shortcut").assertExists()
        compose.onNodeWithTag("file-more-movie.mp4").performClick()
        assertEquals("", deleted)
        compose.onNodeWithText("删除").performClick(); assertEquals("movie.mp4", deleted)
        compose.onNodeWithTag("files-tools-dialog").assertIsDisplayed()
    }

    @Test fun fileSearchAndSortDoNotFetchOrLosePaging() {
        var requests = 0
        compose.setContent { RemoteTheme { FileBrowserPanel(FileBrowserState(entries = entries, loaded = true, nextCursor = "shortcut"), true,
            { requests++ }, {}, { requests++ }, {}, {}) } }
        compose.onNodeWithTag("files-search").performTextInput("movie")
        compose.onNodeWithTag("files-page").performScrollToNode(hasTestTag("file-row-movie.mp4"))
        compose.onNodeWithTag("file-row-Photos").assertDoesNotExist()
        compose.onNodeWithTag("files-page").performScrollToNode(hasTestTag("files-sort"))
        compose.onNodeWithTag("files-sort").performClick()
        compose.onNodeWithText("大小从大到小").performClick()
        assertEquals(0, requests)
        compose.onNodeWithTag("files-page").performScrollToNode(hasText("加载下一页"))
        compose.onNodeWithText("加载下一页").performClick(); assertEquals(1, requests)
    }

    @Test fun directoryDraftSurvivesClosingAndStateRestoration() {
        val restoration = StateRestorationTester(compose)
        var created = ""
        restoration.setContent { RemoteTheme { FileBrowserPanel(FileBrowserState(loaded = true), true, {}, {}, {}, {}, {}, onCreateDirectory = { created = it }) } }
        compose.onNodeWithTag("files-create-directory").performClick()
        compose.onNodeWithTag("directory-name").performTextInput("New Folder")
        compose.onNodeWithTag("files-directory-dialog-close").performClick()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithTag("files-create-directory").performClick()
        compose.onNodeWithTag("directory-name").assertTextContains("New Folder")
        compose.onNodeWithText("创建目录").performClick()
        assertEquals("New Folder", created)
        compose.onNodeWithTag("files-directory-dialog").assertDoesNotExist()
    }

    @Test fun breadcrumbAndFullRootRequireExplicitActions() {
        var path = "unset"; var root = "downloads"
        var location by mutableStateOf("one/two")
        compose.setContent { RemoteTheme { Box(Modifier.width(320.dp)) {
            FileBrowserPanel(FileBrowserState(path = location, loaded = true), true, {}, {}, {}, {}, {},
                onRoot = { root = it }, onNavigate = { path = it })
        } } }
        compose.onNodeWithTag("files-path-0").performClick(); assertEquals("one", path)
        compose.onNodeWithTag("files-root-full").performClick(); assertEquals("downloads", root)
        compose.onNodeWithText("取消").performClick(); assertEquals("downloads", root)
        compose.onNodeWithTag("files-root-full").performClick()
        compose.onNodeWithText("进入").performClick(); assertEquals("full", root)
        compose.runOnIdle { location="one/long-folder-name/two/another-long-folder/current" }
        compose.onNodeWithTag("files-path-4").performScrollTo().assertIsDisplayed()
        val last=compose.onNodeWithTag("files-path-4").getUnclippedBoundsInRoot()
        compose.onNodeWithTag("files-path-0").performScrollTo().assertIsDisplayed().performClick()
        val first=compose.onNodeWithTag("files-path-0").getUnclippedBoundsInRoot()
        assertEquals(first.top.value,last.top.value,1f)
        assertEquals((first.bottom-first.top).value,(last.bottom-last.top).value,1f)
        assertEquals("one",path)
    }

    @Test fun offlineFileActionsAreDisabledAndCachedRowsRemainReadable() {
        var calls = 0
        compose.setContent { RemoteTheme { FileBrowserPanel(FileBrowserState(entries = entries, loaded = true), false, { calls++ }, {}, {}, { calls++ }, { calls++ }, onDelete = { calls++ }) } }
        compose.onNodeWithTag("files-refresh").assertIsNotEnabled()
        compose.onNodeWithTag("files-page").performScrollToNode(hasTestTag("file-row-movie.mp4"))
        compose.onNodeWithTag("file-more-movie.mp4").performClick()
        compose.onNodeWithText("删除").assertIsNotEnabled()
        compose.onNodeWithText("查看属性").assertIsNotEnabled()
        assertEquals(0, calls)
    }

    @Test fun applicationSearchIncludesUnexpandedItemsAndRestoresFilter() {
        val restoration = StateRestorationTester(compose)
        val many = (1..65).map { InstalledApp("example.app$it", "应用 $it", it == 65) }
        restoration.setContent { RemoteTheme { ApplicationsPanel(many, true, false, null, "", {}, {}) } }
        compose.onNodeWithTag("apps-search").performTextInput("app65")
        compose.onNodeWithTag("app-row-example.app65").assertIsDisplayed()
        compose.onNodeWithTag("apps-filter-user").performClick()
        compose.onNodeWithText("没有匹配的应用").assertIsDisplayed()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithTag("apps-search").assertTextContains("app65")
        compose.onNodeWithTag("apps-filter-user").assertIsSelected()
        compose.onNodeWithText("清除筛选").performClick()
        compose.onNodeWithTag("app-row-example.app1").assertIsDisplayed()
    }

    @Test fun layoutApplicationPickerRestoresOnlyForTheSameDevice() {
        var device by mutableStateOf("first")
        var visible by mutableStateOf(true)
        compose.setContent {
            val pages = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
            RemoteTheme {
                if (visible) pages.SaveableStateProvider("layout") {
                    RemoteLayoutEditorPanel(
                        device, device, RemoteLayout(), emptyList(), false, false, null, {},
                        saveLayout = { error("Unexpected layout update") }, close = {},
                    )
                }
            }
        }
        compose.onNodeWithText("添加应用快捷键").performScrollTo().performClick()
        compose.onNodeWithText("选择应用").assertIsDisplayed()
        compose.runOnIdle { visible = false }
        compose.onNodeWithText("选择应用").assertDoesNotExist()
        compose.runOnIdle { visible = true }
        compose.onNodeWithText("选择应用").assertIsDisplayed()
        compose.runOnIdle { visible = false }
        compose.onNodeWithText("选择应用").assertDoesNotExist()
        compose.runOnIdle { device = "second"; visible = true }
        compose.onNodeWithText("选择应用").assertDoesNotExist()
        compose.onNodeWithText("添加应用快捷键").performScrollTo().assertIsDisplayed()
    }

    @Test fun replacementChoiceDoesNotFollowTheSameApkToAnotherConnection() {
        val session = mutableStateOf("first")
        val restoration = StateRestorationTester(compose)
        val choices = mutableListOf<Boolean>()
        restoration.setContent {
            RemoteTheme {
                Column(Modifier.safeDrawingPadding()) {
                    CatalogInstallPreparation("same-apk", true, false, connectionKey = session.value) {
                        choices += it
                    }
                }
            }
        }
        val replace = compose.onNode(hasText("允许覆盖安装现有应用") and hasClickAction())
        replace.performClick().assertIsOn()
        restoration.emulateSavedInstanceStateRestore()
        replace.assertIsOn()
        compose.runOnIdle { session.value = "second" }
        replace.assertIsOff()
        compose.onNodeWithTag("catalog-install").performClick()
        compose.runOnIdle { assertEquals(listOf(false), choices) }
    }

    @Test fun applicationListLoadsWhenTheConnectedSessionChanges() {
        var session by mutableStateOf("first")
        var calls = 0
        var error by mutableStateOf<String?>(null)
        compose.setContent {
            RemoteTheme {
                ApplicationsPanel(emptyList(), true, false, error, "", { calls++ }, {}, session = session)
            }
        }
        compose.onNodeWithTag("apps-search").performTextInput("sample")
        compose.runOnIdle {
            assertEquals(1, calls)
            session = "second"
        }
        compose.onNodeWithTag("apps-search").assertTextContains("sample")
        compose.runOnIdle {
            assertEquals(2, calls)
            error = "fixture error"
        }
        compose.onNodeWithText("fixture error").assertIsDisplayed()
        compose.runOnIdle { assertEquals(2, calls) }
    }

    @Test fun appMenusRespectSystemBoundaryAndOfflineState() {
        var removed = ""; var launched = ""
        val connected = mutableStateOf(true)
        compose.setContent { RemoteTheme { ApplicationsPanel(apps, connected.value, false, null, "", {}, { launched = it }, onUninstall = { removed = it }) } }
        compose.onNodeWithTag("app-open-example.music").performClick(); assertEquals("example.music", launched)
        compose.onNodeWithTag("apps-page").performScrollToNode(hasTestTag("app-more-example.settings"))
        compose.onNodeWithTag("app-more-example.settings").performClick()
        compose.onNodeWithText("卸载").assertDoesNotExist()
        compose.onNodeWithText("应用详情").performClick()
        compose.onNodeWithTag("app-detail-dialog-close").performClick()
        compose.onNodeWithTag("app-more-example.music").performClick()
        assertEquals("", removed)
        compose.onNodeWithText("卸载").performClick(); assertEquals("example.music", removed)
        compose.onNodeWithTag("app-management-dialog-close").performClick()
        compose.runOnIdle { connected.value = false }
        compose.onNodeWithTag("apps-page").performScrollToNode(hasTestTag("app-open-example.music"))
        compose.onNodeWithTag("app-open-example.music").assertIsNotEnabled()
        compose.onNodeWithTag("app-more-example.music").performClick()
        compose.onNodeWithText("卸载").assertIsNotEnabled()
    }

    @Test fun closeToolsRetainsTransferDraftAndTaskEntry() {
        val restoration = StateRestorationTester(compose)
        restoration.setContent { RemoteTheme {
            FileBrowserPanel(FileBrowserState(loaded = true), true, {}, {}, {}, {}, {}, taskFeedbacks = listOf(fileTaskFeedback("download", "文件已下载，可保存到本机", "fixture")), transfer = {
                FileTransferPanel(FileTransferState(sourceName = "source.txt"), "downloads", "", true, {}, {}, {}, {})
            })
        } }
        compose.onNodeWithTag("files-upload").performClick()
        compose.onNodeWithText("目标文件名").performScrollTo().performTextReplacement("renamed.txt")
        compose.onNodeWithTag("files-tools-dialog-close").performClick()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithTag("files-upload").performClick()
        compose.onNodeWithText("目标文件名").performScrollTo().assertTextContains("renamed.txt")
    }

    @Test fun managementScreenshotsAndLargeTextRemainUsable() {
        val dark = mutableStateOf(false)
        val files = mutableStateOf(false)
        val large = mutableStateOf(false)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, if (large.value) 1.6f else 1f)) {
                RemoteTheme(dark.value) { Surface(color = RemoteColors.Background, modifier = Modifier.fillMaxSize()) {
                    Column(Modifier.widthIn(max = if (large.value) 320.dp else 360.dp)) {
                        Text(if (files.value) "文件管理" else "应用管理", Modifier.padding(16.dp), style = MaterialTheme.typography.titleLarge)
                        if (files.value) FileBrowserPanel(FileBrowserState(entries = entries, loaded = true), true, {}, {}, {}, {}, {}, onRoot = {}, onCreateDirectory = {})
                        else ApplicationsPanel(apps, true, false, null, "", {}, {})
                    }
                } }
            }
        }
        screenshot("management-apps")
        compose.runOnIdle { large.value = true }
        compose.onNodeWithTag("apps-page").performScrollToNode(hasTestTag("app-more-example.music"))
        compose.onNodeWithTag("app-more-example.music").performClick()
        compose.onNodeWithText("应用详情").assertIsDisplayed().performClick()
        compose.onNodeWithTag("app-detail-dialog-close").assertIsDisplayed().performClick()
        screenshot("management-apps-large")
        compose.runOnIdle { files.value = true; large.value = false }
        screenshot("management-files")
        compose.runOnIdle { large.value = true }
        compose.onNodeWithTag("files-page").performScrollToNode(hasTestTag("file-row-movie.mp4"))
        compose.onNodeWithTag("file-more-movie.mp4").performClick()
        compose.onNodeWithText("查看属性").assertIsDisplayed().performClick()
        compose.onNodeWithTag("files-properties-dialog-close").assertIsDisplayed().performClick()
        screenshot("management-files-large")
        compose.onNodeWithTag("files-view").performClick()
        compose.onNodeWithTag("files-page").performScrollToNode(hasTestTag("file-row-movie.mp4"))
        screenshot("management-files-grid-large")
        compose.runOnIdle { dark.value=true }
        screenshot("management-files-grid-large-dark")
    }
}
