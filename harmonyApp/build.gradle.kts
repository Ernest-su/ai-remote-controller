plugins {
    kotlin("multiplatform") version "2.2.21-1.0.0"
    kotlin("plugin.serialization") version "2.2.21-1.0.0"
    kotlin("plugin.compose") version "2.2.21-1.0.0"
    id("org.jetbrains.compose") version "1.9.2-1.0.0"
}

val composeExport = "org.jetbrains.compose.export:export:1.9.2-1.0.0"

kotlin {
    val targets = mapOf(ohosArm64() to "arm64-v8a", ohosX64() to "x86_64")
    val requestedAbi = providers.gradleProperty("harmonyAbi")
    val publish = tasks.register("publishHarmonyLibraries") {
        group = "build"
    }
    targets.forEach { (target, abi) ->
        target.compilerOptions.freeCompilerArgs.add("-Xbinary=smallBinary=true")
        target.binaries.sharedLib(listOf(org.jetbrains.kotlin.gradle.plugin.mpp.NativeBuildType.RELEASE)) {
            baseName = "airc"
            optimized = true
            export(composeExport)
            linkerOpts("-lz")
        }
        if (!requestedAbi.isPresent || requestedAbi.get() == abi) {
            val copyLibrary = tasks.register<Copy>("publish${target.name.replaceFirstChar(Char::uppercaseChar)}Library") {
                dependsOn("linkReleaseShared${target.name.replaceFirstChar(Char::uppercaseChar)}")
                from(layout.buildDirectory.dir("bin/${target.name}/releaseShared"))
                include("libairc.so")
                into(layout.projectDirectory.dir("entry/libs/$abi"))
            }
            publish.configure { dependsOn(copyLibrary) }
        }
    }

    sourceSets {
        val commonMain by getting {
            kotlin.srcDir("../shared/src/commonMain/kotlin")
            dependencies {
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2-1.0.0")
                implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.1-1.0.0")
                implementation(compose.runtime)
                implementation(compose.foundation)
                implementation(compose.material3)
                implementation(compose.ui)
            }
        }
        val ohosMain by creating {
            dependsOn(commonMain)
            dependencies { api(composeExport) }
        }
        getByName("ohosArm64Main").dependsOn(ohosMain)
        getByName("ohosX64Main").dependsOn(ohosMain)
    }
}

// Compile the same theme and reusable panels used by Android and desktop.
tasks.register<Sync>("collectSharedComposeSources") {
    from("../sharedUi/src/commonMain/kotlin") {
        include("**/ConnectionStatusSummary.kt", "**/RemoteVoiceInput.kt")
        include("**/SystemObservationPanel.kt")
        include("**/SystemActionPanel.kt")
        include("**/RemoteTheme.kt", "**/RemoteKeyInput.kt", "**/RemoteHaptics.kt", "**/RemoteHapticPlayback.kt", "**/RemoteHapticSettings.kt", "**/KeypadPanel.kt", "**/RemoteDirectionPad.kt", "**/RemoteFeatureMenu.kt", "**/MobileRemoteTopBar.kt", "**/RemoteQuickMenu.kt", "**/RemotePage.kt", "**/RemoteNavigationState.kt", "**/RemoteConnectionBadge.kt", "**/RemoteHomePage.kt", "**/TvTextDraftPanel.kt", "**/RemoteLayoutEditorPanel.kt", "**/RemoteVolumeSlider.kt", "**/TextCommandsPage.kt", "**/ProjectInformation.kt", "**/DevicesPage.kt", "**/ModelProfileEditor.kt", "**/ServiceManagementPage.kt", "**/DeviceInformationPage.kt", "**/TouchpadPanel.kt", "**/MousePanel.kt", "**/ScreenshotPanel.kt",
            "**/DeviceNameEditor.kt", "**/NetworkDiagnosticsPanel.kt",
            "**/IncomingShareDialog.kt", "**/FileBrowserPanel.kt", "**/FileBrowserPresentation.kt", "**/FileDirectoryForm.kt",
            "**/FileActionBar.kt", "**/FileTransferPanel.kt", "**/StorageAnalysisPanel.kt", "**/FilePreviewPanel.kt", "**/FileTextEditor.kt", "**/FileMediaPanel.kt", "**/ApkInspectionPanel.kt", "**/AppInstallationPanel.kt", "**/UrlDownloadPanel.kt", "**/UrlDownloadConflictDialogs.kt", "**/BatchDownloadChoiceDialog.kt", "**/BatchTransferPanel.kt", "**/UploadFilesPanel.kt", "**/FileTaskTabs.kt", "**/FileTasks.kt", "**/ScreenPreviewPanel.kt",
            "**/GamepadPanel.kt", "**/GamepadSessionButton.kt", "**/VirtualGamepadPanel.kt", "**/TouchpadGestures.kt",
            "**/CompactMirrorControls.kt", "**/MobileRemoteControlKey.kt", "**/MirrorOverlay.kt", "**/MirrorRemoteDrag.kt", "**/MirrorRemoteAppearance.kt", "**/PreviewQualitySelector.kt", "**/RemoteComfortControls.kt",
            "**/ApplicationsPanel.kt", "**/ApplicationIcon.kt", "**/CatalogBrowserPanel.kt", "**/AppDetailsPanel.kt", "**/AppCachePanel.kt", "**/AppManagementPanel.kt", "**/AppInstallTime.kt", "**/ManagementComponents.kt", "**/MediaControlPanel.kt",
            "**/SchedulePanel.kt", "**/SchedulePickers.kt", "**/ApplicationLibraryPanel.kt",
            "**/LibraryComponents.kt", "**/QuickRoutineLibrary.kt", "**/RoutineLibraryViews.kt", "**/RoutineComponents.kt", "**/RoutineExecutionDetails.kt", "**/RoutineStepEditor.kt", "**/FileTaskNotice.kt",
        )
    }
    from("../client/src/main/kotlin/ernest/airc/deployment") {
        include("RuntimeAlignment.kt", "RuntimeDeployment.kt", "RuntimePrivilege.kt")
    }
    from("../client/src/main/kotlin/ernest/airc/state") { include("GyroMouseMapper.kt") }
    into(layout.buildDirectory.dir("generated/sharedCompose"))
}
kotlin.sourceSets.commonMain {
    kotlin.srcDir(tasks.named("collectSharedComposeSources"))
}

// Package the same ABI manifest and device binaries built by :androidApp:bundleRuntime.
val runtimeAssets = layout.projectDirectory.dir("../androidApp/src/main/assets/runtime")
val tvImeApk = layout.projectDirectory.file("../tvInputMethod/build/outputs/apk/debug/tvInputMethod-debug.apk")
val scrcpyServer = layout.projectDirectory.file("../androidApp/build/generated/scrcpyAssets/scrcpy-server-v4.0")
val validateHarmonyRuntime by tasks.registering {
    doLast {
        require(runtimeAssets.file("manifest.json").asFile.isFile) {
            "先从仓库根目录运行 ./gradlew :androidApp:bundleRuntime"
        }
        require(tvImeApk.asFile.isFile) {
            "先从仓库根目录运行 ./gradlew :tvInputMethod:assembleDebug"
        }
        require(scrcpyServer.asFile.isFile) {
            "先从仓库根目录运行 ./gradlew :androidApp:prepareScrcpyServer"
        }
    }
}
tasks.register<Sync>("prepareHarmonyRuntime") {
    dependsOn(validateHarmonyRuntime)
    from(runtimeAssets) { include("manifest.json", "airc-runtime-*") }
    from(tvImeApk) { rename { "airc-input-method.apk" } }
    from(scrcpyServer)
    into(layout.projectDirectory.dir("entry/src/main/resources/rawfile/runtime"))
}
