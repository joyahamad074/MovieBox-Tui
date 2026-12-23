package io.github.movieboxtui.android.player

import io.github.movieboxtui.core.ffi.StreamOption
import io.github.movieboxtui.core.ffi.SubtitleTrack
import io.github.movieboxtui.data.settings.VideoFit

/** What the player's buttons and gestures do; implemented by [PlayerActivity]. */
interface PlayerActions {
    /** From full screen back to the page, from the page out of the player. */
    fun back()
    fun close()
    fun setFullscreen(fullscreen: Boolean)
    fun setLocked(locked: Boolean)
    fun pip()
    fun openExternal()
    fun retry()
    fun selectQuality(option: StreamOption)
    fun selectSubtitle(track: SubtitleTrack?)
    fun setSubtitleScale(scale: Float)
    fun setSubtitleOffset(offsetMs: Long)
    fun setSpeed(speed: Float)

    /** Twice the speed while a finger rests on the video. */
    fun boost(on: Boolean)
    fun setFit(fit: VideoFit)
    fun setSleepTimer(timer: SleepTimer)
    fun replay()
    fun playNext()
    fun cancelCountdown()
    fun consumeMessage()
    suspend fun streamInfo(): Result<List<String>>
}
