package ernest.airc

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.geometry.Offset
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp

/** Only the visible control gets a backing; hit targets and glyph alpha stay intact. */
@Composable
fun Modifier.mirrorControlBacking(shape: Shape = CircleShape): Modifier =
    if (LocalMirrorOverlay.current) background(RemoteColors.Surface, shape).border(0.5.dp, RemoteColors.Divider, shape)
    else this

@Composable
fun MirrorToolbarAction(
    label: String,
    tag: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
    icon: @Composable () -> Unit,
) {
    IconButton(onClick, enabled = enabled, modifier = Modifier.size(48.dp).mirrorControlBacking().testTag(tag)) {
        CompositionLocalProvider(LocalContentColor provides if (enabled) RemoteColors.Action else RemoteColors.Disabled) {
            Box(Modifier.size(24.dp).semantics { contentDescription = label }) { icon() }
        }
    }
}

@Composable
fun MirrorInlineToolbar(
    title: String,
    fullscreenLabel: String,
    fullscreenEnabled: Boolean,
    onFullscreen: () -> Unit,
    onTvInput: () -> Unit,
    tvInputEnabled: Boolean = true,
    additionalAction: @Composable () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().testTag("mirror-toolbar"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        MirrorToolbarAction("电视输入", "mirror-tv-input-open", tvInputEnabled, onTvInput) {
            RemoteCommonFeatureIcon(RemotePage.TEXT)
        }
        additionalAction()
        MirrorToolbarAction(fullscreenLabel, "mirror-fullscreen", fullscreenEnabled, onFullscreen) {
            Icon(ManagementIcons.Fullscreen, null)
        }
    }
}

@Composable
fun MirrorFullscreenActions(
    remoteVisible: Boolean,
    onRemote: () -> Unit,
    onExit: () -> Unit,
    onTvInput: () -> Unit,
    modifier: Modifier = Modifier,
    tvInputEnabled: Boolean = true,
    remoteEnabled: Boolean = true,
    exitStopsMirror: Boolean = false,
    status: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier.padding(8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (status != null) Box(Modifier.weight(1f)) { status() }
        MirrorToolbarAction("电视输入", "mirror-tv-input-open", tvInputEnabled, onTvInput) {
            RemoteCommonFeatureIcon(RemotePage.TEXT)
        }
        MirrorToolbarAction(
            if (remoteVisible) "收起悬浮遥控" else "悬浮遥控",
            "mirror-toggle-remote", remoteVisible || remoteEnabled, onRemote,
        ) { RemoteCommonFeatureIcon(RemotePage.REMOTE) }
        MirrorToolbarAction(
            if (exitStopsMirror) "退出镜像" else "退出全屏",
            "mirror-exit-fullscreen", onClick = onExit,
        ) { Icon(if (exitStopsMirror) ManagementIcons.Close else ManagementIcons.ExitFullscreen, null) }
    }
}

@Composable
fun MirrorFloatingRemoteHeader(
    compact: Boolean,
    dragHandle: Modifier,
    moveByStep: (Offset) -> Unit,
    onToggle: () -> Unit,
    onClose: () -> Unit,
    releaseKeys: () -> Unit,
    layoutIcon: @Composable () -> Unit,
) {
    var positionMenu by remember { mutableStateOf(false) }
    val height = RemoteDimensions.MirrorRemoteHeaderHeight
    Row(Modifier.fillMaxWidth().height(height), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.weight(1f).fillMaxHeight().testTag("mirror-remote-drag")
                .then(dragHandle)
                .clickable(role = Role.Button, onClickLabel = "移动悬浮遥控") { positionMenu = true }
                .semantics { contentDescription = "拖动悬浮遥控" },
            contentAlignment = Alignment.CenterStart,
        ) {
            Box(Modifier.size(height).mirrorControlBacking(), contentAlignment = Alignment.Center) {
                Icon(ManagementIcons.Drag, null, Modifier.size(24.dp), tint = RemoteColors.Action)
            }
            ManagementDropdownMenu(positionMenu, onDismiss = { positionMenu = false }) {
                listOf(
                    "向上移动" to Offset(0f, -1f), "向下移动" to Offset(0f, 1f),
                    "向左移动" to Offset(-1f, 0f), "向右移动" to Offset(1f, 0f),
                ).forEach { (label, direction) ->
                    DropdownMenuItem(text = { Text(label) }, onClick = {
                        positionMenu = false
                        moveByStep(direction)
                    })
                }
            }
        }
        MirrorToolbarAction(
            if (compact) "切换为完整遥控" else "切换为紧凑遥控",
            "mirror-remote-layout", onClick = {
                releaseKeys()
                onToggle()
            }, icon = layoutIcon,
        )
        MirrorToolbarAction("收起悬浮遥控", "mirror-close-remote", onClick = {
            releaseKeys()
            onClose()
        }) {
            Icon(ManagementIcons.Close, null)
        }
    }
}

fun mirrorFloatingRemoteWidth(width: Dp, height: Dp): Dp =
    if (width <= height) width * RemoteDimensions.MirrorRemotePortraitFraction
    else height * RemoteDimensions.MirrorRemoteLandscapeFraction

data class MirrorRemoteBounds(
    val width: Dp,
    val height: Dp,
    val controlsHeight: Dp,
    val offsetLimit: Offset,
)

@Composable
fun BoxWithConstraintsScope.mirrorRemoteBounds(
    compact: Boolean,
    viewportWidth: Dp = maxWidth,
    viewportHeight: Dp = maxHeight,
): MirrorRemoteBounds {
    val width = minOf(maxWidth, if (compact) RemoteDimensions.CompactRemoteWidth else
        mirrorFloatingRemoteWidth(viewportWidth, viewportHeight).coerceAtLeast(RemoteDimensions.MirrorRemoteMinimumWidth))
    val headerHeight = RemoteDimensions.MirrorRemoteHeaderHeight
    val controlsHeight = minOf(
        (maxHeight - headerHeight).coerceAtLeast(0.dp),
        if (compact) RemoteDimensions.CompactRemoteHeight else
            RemoteDimensions.MirrorRemoteSourceHeight * (width / RemoteDimensions.Width),
    )
    val height = minOf(maxHeight, controlsHeight + headerHeight)
    val offsetLimit = with(LocalDensity.current) {
        Offset((maxWidth - width).toPx(), (maxHeight - height).toPx())
    }
    return MirrorRemoteBounds(width, height, controlsHeight, offsetLimit)
}

@Composable
fun MirrorRemotePanel(
    bounds: MirrorRemoteBounds,
    readOffset: () -> Offset,
    writeOffset: (Offset) -> Unit,
    transparency: Int,
    active: Boolean,
    onStartDrag: () -> Unit,
    color: Color,
    modifier: Modifier = Modifier,
    border: BorderStroke? = null,
    content: @Composable (Modifier, (Offset) -> Unit) -> Unit,
) {
    var dragging by remember { mutableStateOf(false) }
    val density = LocalDensity.current
    val header = RemoteDimensions.MirrorRemoteHeaderHeight
    val headerPx = with(density) { header.toPx() }
    val handleWidthPx = with(density) { (bounds.width - header * 2).toPx() }
    val snapDistance = with(density) { RemoteDimensions.FloatingRemoteSnapDistance.toPx() }
    fun clamp(offset: Offset) = Offset(
        offset.x.coerceIn(0f, bounds.offsetLimit.x),
        offset.y.coerceIn(0f, bounds.offsetLimit.y),
    )
    val start = {
        dragging = true
        onStartDrag()
    }
    val end = {
        dragging = false
        writeOffset(snapMirrorRemoteOffset(readOffset(), bounds.offsetLimit, snapDistance))
    }
    val move: (Offset) -> Unit = { delta -> writeOffset(clamp(clamp(readOffset()) + delta)) }
    val step = with(density) { RemoteDimensions.MirrorRemoteMoveStep.toPx() }
    Surface(
        modifier.offset {
            val position = clamp(readOffset())
            IntOffset(position.x.roundToInt(), position.y.roundToInt())
        }.size(bounds.width, bounds.height).testTag("mirror-floating-remote")
            .floatingRemoteAppearance(transparency, active, dragging)
            .mirrorRemoteDrag(
                onStart = start, onEnd = end, onDrag = move,
                canStart = { it.y >= headerPx || it.x >= handleWidthPx },
            ),
        color = color,
        shape = MaterialTheme.shapes.small,
        border = border,
    ) {
        Column {
            content(Modifier.mirrorRemoteDrag(onStart = start, immediate = true, onEnd = end, onDrag = move)) { direction ->
                onStartDrag()
                move(direction * step)
            }
        }
    }
}

@Composable
fun rememberMirrorRemoteOffset(): MutableState<Offset> = rememberSaveable(
    stateSaver = listSaver<Offset, Float>(
        save = { listOf(it.x, it.y) },
        restore = { Offset(it[0], it[1]) },
    ),
) { mutableStateOf(Offset.Zero) }

@Composable
fun FloatingMirrorRemoteLayout(
    position: MutableState<Offset>,
    compactMode: MutableState<Boolean>,
    transparency: Int,
    active: Boolean,
    releaseKeys: () -> Unit,
    onClose: () -> Unit,
    color: Color,
    modifier: Modifier = Modifier,
    viewportWidth: Dp = Dp.Unspecified,
    viewportHeight: Dp = Dp.Unspecified,
    border: BorderStroke? = null,
    layoutIcon: @Composable (compact: Boolean) -> Unit,
    compactRemote: @Composable (Modifier) -> Unit,
    fullRemote: @Composable () -> Unit,
) {
    var offset by position
    var compact by compactMode
    BoxWithConstraints(Modifier.fillMaxSize().then(modifier)) {
        val bounds = mirrorRemoteBounds(
            compact,
            if (viewportWidth == Dp.Unspecified) maxWidth else viewportWidth,
            if (viewportHeight == Dp.Unspecified) maxHeight else viewportHeight,
        )
        MirrorRemotePanel(
            bounds, { offset }, { offset = it }, transparency, active, releaseKeys, color,
            modifier = Modifier.align(Alignment.TopStart), border = border,
        ) { dragHandle, moveByStep ->
            MirrorFloatingRemoteHeader(compact, dragHandle, moveByStep, { compact = !compact }, onClose, releaseKeys) {
                layoutIcon(compact)
            }
            val controls = Modifier.height(bounds.controlsHeight)
            if (compact) compactRemote(controls)
            else ScaledMirrorRemote(controls.fillMaxWidth(), fullRemote)
        }
    }
}

/** Scale layout, typography, graphics and hit testing together instead of squeezing the source UI. */
@Composable
fun ScaledMirrorRemote(modifier: Modifier, content: @Composable () -> Unit) {
    val density=LocalDensity.current
    val sourceWidth=with(density) {RemoteDimensions.Width.roundToPx()}
    Layout(content=content,modifier=modifier.clipToBounds().testTag("mirror-scaled-remote")) { measurables,constraints ->
        val width=constraints.maxWidth
        val scale=width.coerceAtLeast(1).toFloat()/sourceWidth
        val height=constraints.maxHeight
        val child=measurables.single().measure(Constraints.fixed(sourceWidth,(height/scale).roundToInt().coerceAtLeast(1)))
        layout(width,height) {
            child.placeWithLayer(0,0) {scaleX=scale;scaleY=scale;transformOrigin=TransformOrigin(0f,0f)}
        }
    }
}
