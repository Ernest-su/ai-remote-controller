package ernest.airc

fun remotePlaybackLabel(connected: Boolean, available: Boolean, state: MediaControlState): String = when {
    !connected -> "未连接设备"
    !available || state.refreshError != null -> "暂时无法获取播放状态"
    state.loaded -> mediaPlaybackLabel(state.sessions)
    else -> "正在读取播放状态"
}

fun mediaPlaybackLabel(sessions: List<MediaSession>): String {
    val session = sessions.firstOrNull { it.active && it.state == 3 }
        ?: sessions.firstOrNull { it.active } ?: return "暂无媒体播放"
    val label = when (session.state) {
        3 -> "正在播放"
        2 -> "已暂停"
        1 -> "已停止"
        6, 8 -> "正在缓冲"
        7 -> "播放错误"
        else -> "未播放"
    }
    return session.description?.takeIf { it.isNotBlank() }?.let { "$label · $it" } ?: label
}
