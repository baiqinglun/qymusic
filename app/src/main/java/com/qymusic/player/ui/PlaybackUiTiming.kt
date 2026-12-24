package com.qymusic.player.ui

/** 插值只填补短时间采样间隔，后台停留后必须等待播放器的新锚点。 */
internal fun interpolatedPlaybackPosition(
    positionMs: Long,
    anchorElapsedMs: Long,
    nowElapsedMs: Long,
    speed: Float,
    durationMs: Long,
    playing: Boolean,
): Long {
    if (!playing || anchorElapsedMs <= 0L) return positionMs
    val elapsedMs = (nowElapsedMs - anchorElapsedMs).coerceIn(0L, 1_000L)
    val safeSpeed = speed.takeIf { it.isFinite() && it > 0f } ?: 1f
    val advanceMs = (elapsedMs * safeSpeed).toLong()
    val position = if (positionMs > Long.MAX_VALUE - advanceMs) Long.MAX_VALUE else positionMs + advanceMs
    return if (durationMs > 0L) position.coerceAtMost(durationMs) else position
}

/** 熄屏后的巨大帧间隔不补跑旋转，也避免时钟回退把动画倒转。 */
internal fun advancePlaybackRotation(angle: Float, elapsedNanos: Long, periodMs: Float): Float {
    if (periodMs <= 0f || !periodMs.isFinite()) return angle
    val deltaMs = elapsedNanos.coerceIn(0L, 100_000_000L) / 1_000_000f
    return (angle + deltaMs / periodMs * 360f) % 360f
}
