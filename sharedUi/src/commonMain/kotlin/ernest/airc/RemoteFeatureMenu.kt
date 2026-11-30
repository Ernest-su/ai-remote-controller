package ernest.airc

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

val remoteFeaturePages = listOf(
    RemotePage.APPS, RemotePage.TEXT, RemotePage.MODEL,
    RemotePage.SERVICE, RemotePage.PERMISSIONS, RemotePage.DEVICE_INFO,
    RemotePage.RESULTS, RemotePage.HELP, RemotePage.SCREENSHOT,
    RemotePage.FILES, RemotePage.SCHEDULES, RemotePage.SETTINGS,
    RemotePage.ABOUT, RemotePage.APP_CATALOG,
)

@Composable
fun RemoteFeatureMenu(navigate: (RemotePage) -> Unit) {
    RemoteFeatureMenu(remoteFeaturePages, navigate) { RemoteCommonFeatureIcon(it) }
}

@Composable
fun RemoteFeatureMenu(
    pages: List<RemotePage>,
    navigate: (RemotePage) -> Unit,
    icon: @Composable (RemotePage) -> Unit,
) {
    PageContent(Modifier.testTag("feature-menu")) {
        Surface(shape = MaterialTheme.shapes.small, color = RemoteColors.Surface) {
            Column {
                pages.chunked(3).forEachIndexed { rowIndex, row ->
                    if (rowIndex > 0) HorizontalDivider(color = RemoteColors.Divider, thickness = 0.5.dp)
                    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), verticalAlignment = Alignment.CenterVertically) {
                        row.forEachIndexed { columnIndex, page ->
                            if (columnIndex > 0) Box(Modifier.width(0.5.dp).fillMaxHeight().background(RemoteColors.Divider))
                            Column(
                                Modifier.weight(1f).fillMaxHeight().heightIn(min = 104.dp).testTag("feature-${page.name.lowercase()}")
                                    .clickable(role = Role.Button) { navigate(page) }.padding(horizontal = 8.dp, vertical = 20.dp),
                                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                CompositionLocalProvider(LocalContentColor provides RemoteColors.Action) {
                                    Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) { icon(page) }
                                }
                                Text(page.title, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
                            }
                        }
                        repeat(3 - row.size) {
                            Box(Modifier.width(0.5.dp).fillMaxHeight().background(RemoteColors.Divider))
                            Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun RemoteResultsPage(output: String) {
    PageContent(Modifier.testTag("results-page")) { ResultPanel(output) }
}


@Composable
fun RemoteCommonFeatureIcon(page: RemotePage, fallback: @Composable () -> Unit = {}) {
    val pathData = when (page) {
        RemotePage.APPS, RemotePage.APP_CATALOG -> "M4,4h6v6H4z M14,4h6v6h-6z M4,14h6v6H4z M14,14h6v6h-6z"
        RemotePage.TEXT -> "M4,4h16v12H9l-5,4z M7,8h10 M7,12h7"
        RemotePage.KEYPAD -> "M5,4 H19 V20 H5 Z M8,8 H9 M12,8 H13 M16,8 H17 M8,12 H9 M12,12 H13 M16,12 H17 M8,16 H9 M12,16 H13 M16,16 H17"
        RemotePage.MODEL -> "M5,4h14v12h-6l-5,4v-4H5z M8,8h8 M8,12h5"
        RemotePage.SERVICE -> "M4,3h16v7H4z M4,14h16v7H4z M7,6h1 M7,17h1 M11,6h6 M11,17h6"
        RemotePage.PERMISSIONS -> "M12,2l8,3v6c0,5 -4,8 -8,11c-4,-3 -8,-6 -8,-11V5z M8,12l3,3l5,-6"
        RemotePage.DEVICE_INFO -> "M7,2h10v20H7z M10,5h4 M11,18h2"
        RemotePage.SETTINGS -> "M4,7 L20,7 M4,17 L20,17 M9,4 L9,10 M15,14 L15,20"
        RemotePage.ABOUT -> "M12,2a10,10 0,1 0,0 20a10,10 0,1 0,0 -20 M12,10v7 M12,7h0.01"
        RemotePage.MEDIA_CONTROL -> "M12,2a10,10 0,1 0,0 20a10,10 0,1 0,0 -20 M10,7v10l7,-5z"
        RemotePage.REMOTE -> "M4,5H20V19H4ZM8,9H8.1M8,13H8.1M12,9H16M12,13H16M8,17H16"
        RemotePage.GAMEPAD -> "M8,6H16C19,6 20,9 21,15C21.6,19 19,20 16,16H8C5,20 2.4,19 3,15C4,9 5,6 8,6ZM6,11H10M8,9V13M15,10H15.1M18,12H18.1"
        RemotePage.SCHEDULES -> "M12,3 A9,9 0,1 1,12,21 A9,9 0,1 1,12,3 M12,7 L12,12 L16,14"
        RemotePage.MOUSE -> "M12,2 C8.1,2 5,5.1 5,9 V15 C5,18.9 8.1,22 12,22 C15.9,22 19,18.9 19,15 V9 C19,5.1 15.9,2 12,2 Z M12,2 V10 M5,10 H19 M12,5 V7"
        RemotePage.FILES -> "M3,5 L9,5 L11,8 L21,8 L21,20 L3,20 Z M3,10 L21,10"
        RemotePage.SCREENSHOT -> "M8,5 L10,2 L14,2 L16,5 L21,5 L21,21 L3,21 L3,5 Z M12,9 A4,4 0,1 0,12 17 A4,4 0,1 0,12 9"
        RemotePage.TOUCHPAD -> "M4,5 H20 V19 H4 Z M8,12 H16 M12,8 V16"
        RemotePage.HELP -> "M12,2a10,10 0,1 0,0 20a10,10 0,1 0,0 -20 M9,8c0,-4 7,-4 6,0c0,2 -3,2 -3,5 M12,17h0.01"
        RemotePage.RESULTS -> "M6,2h9l4,4v16H6z M15,2v5h4 M9,11h7 M9,15h7 M9,19h4"
        else -> null
    }
    if (pathData == null) {
        fallback()
        return
    }
    val path = remember(pathData) { PathParser().parsePathString(pathData).toPath() }
    val color = LocalContentColor.current
    Canvas(Modifier.fillMaxSize()) {
        scale(size.width / 24f, size.height / 24f, pivot = androidx.compose.ui.geometry.Offset.Zero) {
            drawPath(path, color, style = Stroke(1.7f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

@Composable
fun RemoteTypePicker(selected: RemotePage, navigate: (RemotePage) -> Unit) {
    RemoteTypePicker(remoteTypePages.toList(), selected, navigate) { RemoteCommonFeatureIcon(it) }
}

@Composable
fun RemoteTypePicker(
    pages: List<RemotePage>,
    selected: RemotePage,
    navigate: (RemotePage) -> Unit,
    icon: @Composable (RemotePage) -> Unit,
) {
    PageContent(Modifier.testTag("remote-types-page")) {
        Text("选择适合当前操作的遥控器", style = MaterialTheme.typography.bodyMedium, color = RemoteColors.Secondary)
        Surface(color = RemoteColors.Surface, shape = MaterialTheme.shapes.small) {
            Column {
                pages.forEachIndexed { index, page ->
                    if (index > 0) HorizontalDivider(color = RemoteColors.Divider, thickness = 0.5.dp)
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 64.dp).testTag("remote-type-${page.name.lowercase()}")
                            .clickable(role = Role.Button) { navigate(page) }.padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        CompositionLocalProvider(LocalContentColor provides RemoteColors.Action) {
                            Box(Modifier.size(24.dp)) { icon(page) }
                        }
                        Text(
                            if (page == RemotePage.REMOTE) "标准遥控器" else page.title,
                            Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge,
                        )
                        if (page == selected) Text("当前", style = MaterialTheme.typography.bodySmall, color = RemoteColors.Action)
                        RemoteTypeChevron()
                    }
                }
            }
        }
    }
}

@Composable
private fun RemoteTypeChevron() {
    val color = RemoteColors.Secondary
    Canvas(Modifier.size(24.dp)) {
        val center = androidx.compose.ui.geometry.Offset(size.width * .65f, size.height * .5f)
        val start = androidx.compose.ui.geometry.Offset(size.width * .35f, size.height * .2f)
        val end = androidx.compose.ui.geometry.Offset(size.width * .35f, size.height * .8f)
        drawLine(color, start, center, 1.7.dp.toPx(), StrokeCap.Round)
        drawLine(color, center, end, 1.7.dp.toPx(), StrokeCap.Round)
    }
}

val remoteTypePages = setOf(
    RemotePage.REMOTE, RemotePage.TOUCHPAD, RemotePage.MOUSE,
    RemotePage.KEYPAD, RemotePage.MEDIA_CONTROL, RemotePage.GAMEPAD,
)
