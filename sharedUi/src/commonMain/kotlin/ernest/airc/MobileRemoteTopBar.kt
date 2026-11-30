package ernest.airc

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
fun MobileRemoteTopBar(
    page: RemotePage,
    onNavigateTo: (RemotePage) -> Unit,
    onBack: () -> Unit,
    connection: @Composable (compact: Boolean) -> Unit,
    title: String = page.title,
    contentModifier: Modifier = Modifier,
    menuLabel: String = "打开功能菜单",
    openShare: (() -> Unit)? = null,
    gamepadActions: @Composable RowScope.() -> Unit = {},
    homeActions: @Composable RowScope.() -> Unit = {},
) {
    val home = page == RemotePage.REMOTE
    val gamepad = page == RemotePage.GAMEPAD
    Surface(color = RemoteColors.Header) {
        Row(
            contentModifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                { if (home) onNavigateTo(RemotePage.MENU) else onBack() },
                Modifier.size(48.dp).testTag(if (home) "open-menu" else "navigate-back"),
            ) {
                Icon(if (home) ManagementIcons.FeatureGrid else ManagementIcons.Back, if (home) menuLabel else "返回",
                    Modifier.size(24.dp))
            }
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f, fill = false).padding(start = 4.dp),
                    style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (gamepad) gamepadActions()
            }
            openShare?.let { PendingShareButton(it) }
            if (page in remoteTypePages) {
                IconButton(
                    { onNavigateTo(RemotePage.REMOTE_TYPES) },
                    Modifier.size(48.dp).testTag("open-remote-types"),
                ) {
                    Box(Modifier.size(24.dp).semantics { contentDescription = "切换遥控器类型" }) {
                        RemoteCommonFeatureIcon(RemotePage.REMOTE)
                    }
                }
            }
            connection(gamepad)
            if (home) homeActions()
        }
    }
}
