package ernest.airc

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

@Composable
fun TextCommandsPage(
    draft: String,
    onDraftChange: (String) -> Unit,
    connected: Boolean,
    configured: Boolean,
    submitting: Boolean,
    output: String,
    feedback: String,
    feedbackError: Boolean,
    onSubmit: (observe: Boolean) -> Unit,
    onStop: (() -> Unit)? = null,
    supportsObserve: Boolean = true,
    modifier: Modifier = Modifier,
) {
    var observe by rememberSaveable { mutableStateOf(false) }
    PageContent(modifier.testTag("text-page")) {
        Panel {
            SectionTitle("告诉设备要做什么", "文字任务需要先在目标设备上配置模型。")
            OutlinedTextField(
                draft, onDraftChange, label = { Text("文字指令") },
                modifier = Modifier.fillMaxWidth().heightIn(min = 144.dp).testTag("text-command-input"),
                minLines = 4, maxLines = 8,
            )
            if (supportsObserve) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(!observe, { observe = false }, enabled = !submitting, label = { Text("文字任务") }, modifier = Modifier.heightIn(min = 48.dp))
                    FilterChip(observe, { observe = true }, enabled = !submitting, label = { Text("看图操作") }, modifier = Modifier.heightIn(min = 48.dp))
                }
                if (observe) Text(
                    "此步骤需要读取电视画面并发送给已配置的模型服务。需要支持图片与工具调用，可能增加费用；最多8轮操作，执行后重新观察。",
                    style = MaterialTheme.typography.bodySmall, color = RemoteColors.Secondary,
                )
            }
            if (submitting && onStop != null) {
                OutlinedButton(onStop, modifier = Modifier.heightIn(min = 48.dp)) { Text("停止任务") }
            }
            TextSubmissionHint(connected, configured, submitting)
            ActionButton("发送指令", connected && configured && !submitting && draft.isNotBlank()) {
                onSubmit(supportsObserve && observe)
            }
        }
        if (feedback.isNotBlank()) Text(
            feedback, modifier = Modifier.testTag("text-execution-status"),
            style = MaterialTheme.typography.bodyMedium,
            color = if (feedbackError) RemoteColors.Warning else RemoteColors.Secondary,
        )
        OperationDetails(output)
    }
}
