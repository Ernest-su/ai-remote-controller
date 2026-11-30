package ernest.airc

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp

@Composable
internal actual fun PlatformFileTextInput(documentKey: String, value: String, onValueChange: (String) -> Unit,
    enabled: Boolean, modifier: Modifier) {
    var selectionStart by rememberSaveable(documentKey) { mutableIntStateOf(0) }
    var selectionEnd by rememberSaveable(documentKey) { mutableIntStateOf(0) }
    var input by remember(documentKey) {
        mutableStateOf(TextFieldValue(value, TextRange(selectionStart, selectionEnd)))
    }
    if (input.text != value) input = input.copy(text = value)
    val verticalScroll = rememberScrollState()
    val horizontalScroll = rememberScrollState()
    BoxWithConstraints(modifier.background(RemoteColors.Surface), propagateMinConstraints = true) {
        BasicTextField(
            input, {
                input = it
                selectionStart = it.selection.start
                selectionEnd = it.selection.end
                if (it.text != value) onValueChange(it.text)
            }, enabled = enabled,
            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, color = RemoteColors.Text),
            cursorBrush = SolidColor(RemoteColors.Action),
            modifier = Modifier.verticalScroll(verticalScroll).horizontalScroll(horizontalScroll)
                .widthIn(min = maxWidth).padding(12.dp)
                .semantics { contentDescription = "文本内容" },
        )
    }
}

@Composable
internal actual fun FileTextBackHandler(onBack: () -> Unit) = Unit
