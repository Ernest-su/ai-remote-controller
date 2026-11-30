package ernest.airc

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import org.junit.Rule
import org.junit.Test

class ScreenshotDecodeUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun replacingAndClearingCaptureClearsItsDecodeError() {
        var bytes by mutableStateOf<ByteArray?>(byteArrayOf(0))
        val message = "截图无法解码，请重新获取。"
        compose.setContent {
            val result = rememberScreenshotImage(bytes) {
                if (it[0] == 1.toByte()) ImageBitmap(10, 10) else null
            }
            RemoteTheme {
                ScreenshotPanel(
                    result?.getOrNull(), loading = false, available = true,
                    error = message.takeIf { result?.isFailure == true },
                    onCapture = {}, onSave = null,
                )
            }
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithText(message).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("screenshot-preview").assertDoesNotExist()

        compose.runOnIdle { bytes = byteArrayOf(1) }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("screenshot-preview").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(message).assertDoesNotExist()

        compose.runOnIdle { bytes = null }
        compose.onNodeWithTag("screenshot-preview").assertDoesNotExist()
        compose.onNodeWithText(message).assertDoesNotExist()
    }

    @Test fun exportButtonsAreDisabledTogetherWhileSavingOrPreparingShare() {
        var saving by mutableStateOf(false)
        var sharing by mutableStateOf(false)
        val image = ImageBitmap(10, 10)
        compose.setContent {
            RemoteTheme {
                ScreenshotPanel(
                    image, loading = false, available = true, error = null,
                    onCapture = {}, onSave = {}, onShare = {}, saving = saving, sharing = sharing,
                )
            }
        }
        compose.runOnIdle { saving = true }
        compose.onNodeWithText("正在保存…").assertIsNotEnabled()
        compose.onNodeWithText("分享截图").assertIsNotEnabled()
        compose.runOnIdle { saving = false; sharing = true }
        compose.onNodeWithText("保存 PNG").assertIsNotEnabled()
        compose.onNodeWithText("正在准备分享…").assertIsNotEnabled()
        compose.runOnIdle { sharing = false }
        compose.onNodeWithText("保存 PNG").assertIsEnabled()
        compose.onNodeWithText("分享截图").assertIsEnabled()
    }
}
