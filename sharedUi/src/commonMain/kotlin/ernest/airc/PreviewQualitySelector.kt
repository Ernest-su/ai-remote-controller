package ernest.airc

import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PreviewQualitySelector(selected: PreviewQuality, onSelect: (PreviewQuality) -> Unit, enabled: Boolean = true) {
    FlowRow {
        PreviewQuality.entries.forEach { value ->
            FilterChip(
                selected == value, { onSelect(value) },
                modifier = Modifier.heightIn(min = 48.dp).padding(end = 8.dp),
                enabled = enabled, label = { Text(value.title) },
            )
        }
    }
}
