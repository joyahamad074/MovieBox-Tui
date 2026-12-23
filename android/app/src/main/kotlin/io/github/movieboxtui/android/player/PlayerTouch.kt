package io.github.movieboxtui.android.player

import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.ViewConfiguration
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import io.github.movieboxtui.data.settings.VideoFit
import kotlin.math.abs
import kotlin.math.hypot

/** What the touch handling needs to know and report. */
interface PlayerTouch {
    val player: Player?
    val seekable: Boolean
    val fullscreen: Boolean
    val fit: VideoFit

    /** Null where the window can't be adjusted. */
    val levels: PlayerLevels?

    fun onSeek(feedback: TapSeekGestures.Action.Seek)

    /** Dragging towards [targetMs]; null when the drag ended. */
    fun onScrub(targetMs: Long?, deltaMs: Long)
    fun onLevel(level: VideoGestures.Level, value: Float)
    fun onFit(fit: VideoFit)
    fun onBoost(on: Boolean)
    fun onOpenFullscreen()
}

private sealed interface Drag {
    data class Level(val level: VideoGestures.Level, val anchorY: Float, val start: Float) : Drag
    data class Scrub(val anchorX: Float, val startMs: Long, var targetMs: Long) : Drag
    data object Boost : Drag

    /** Moved, but not in a way that means anything (yet). */
    data object Other : Drag
}

private fun Player.canSeek() = isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM) && !isCurrentMediaItemLive

private fun Player.knownDuration(): Long = duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: 0

/**
 * Touch handling for the video surface (taps on the controller's own buttons and seek bar never
 * reach it):
 *
 * * taps go through [TapSeekGestures]: double-tap a side to seek (each further tap adds 10 s),
 *   double-tap the middle to play/pause, single tap to show/hide the controls;
 * * drags and holds follow [VideoGestures]: sideways to scrub, hold for double speed; up or down
 *   for brightness (left) and volume (right) in full screen, or up to open full screen from the
 *   portrait page;
 * * pinching switches between Fit and Crop.
 *
 * Nothing reacts while the controller is disabled (screen lock, picture-in-picture, end card).
 */
@OptIn(UnstableApi::class)
internal fun PlayerView.handleTouch(gestures: TapSeekGestures, touch: PlayerTouch) {
    val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    val longPress = ViewConfiguration.getLongPressTimeout().toLong()
    val singleTap = Runnable { performClick() }
    var downX = 0f
    var downY = 0f
    var downAt = 0L
    var multiTouch = false
    var drag: Drag? = null
    var pinchScale = 1f
    val hold = Runnable {
        if (drag == null && !multiTouch && useController && touch.seekable && touch.player?.isPlaying == true && touch.player?.canSeek() == true) {
            drag = Drag.Boost
            touch.onBoost(true)
        }
    }
    fun endDrag(apply: Boolean) {
        removeCallbacks(hold)
        when (val active = drag) {
            Drag.Boost -> touch.onBoost(false)
            is Drag.Scrub -> {
                if (apply) touch.player?.seekTo(active.targetMs)
                touch.onScrub(null, 0)
            }
            else -> Unit
        }
        drag = null
    }
    val pinch = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                pinchScale = 1f
                return useController
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                pinchScale *= detector.scaleFactor
                return true
            }

            override fun onScaleEnd(detector: ScaleGestureDetector) {
                val next = VideoGestures.fitAfterPinch(touch.fit, pinchScale)
                if (next != touch.fit) touch.onFit(next)
            }
        },
    )
    setOnTouchListener { view, event ->
        pinch.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                endDrag(apply = false)
                downX = event.x
                downY = event.y
                downAt = event.eventTime
                multiTouch = false
                view.postDelayed(hold, longPress)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                multiTouch = true
                endDrag(apply = false)
                view.removeCallbacks(singleTap)
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - downX
                val dy = event.y - downY
                if (drag == null && hypot(dx, dy) > touchSlop) {
                    view.removeCallbacks(hold)
                    if (!multiTouch) drag = Drag.Other
                }
                if (!multiTouch && useController && view.height > 0 && view.width > 0) {
                    when (val active = drag) {
                        Drag.Other -> {
                            val player = touch.player
                            val levels = touch.levels
                            if (VideoGestures.isScrub(dx, dy, touchSlop)) {
                                if (touch.seekable && player != null && player.canSeek()) {
                                    drag = Drag.Scrub(event.x, player.currentPosition, player.currentPosition)
                                    view.removeCallbacks(singleTap)
                                }
                            } else if (touch.fullscreen && levels != null && VideoGestures.isLevelSwipe(dx, dy, touchSlop, downY / view.height)) {
                                val level = VideoGestures.levelFor(downX / view.width)
                                drag = Drag.Level(level, event.y, levels.get(level))
                                view.removeCallbacks(singleTap)
                            }
                        }
                        is Drag.Level -> touch.levels?.let { levels ->
                            touch.onLevel(active.level, levels.set(active.level, VideoGestures.level(active.start, event.y - active.anchorY, view.height)))
                        }
                        is Drag.Scrub -> {
                            active.targetMs = VideoGestures.scrubTarget(active.startMs, event.x - active.anchorX, view.width, touch.player?.knownDuration() ?: 0)
                            touch.onScrub(active.targetMs, active.targetMs - active.startMs)
                        }
                        Drag.Boost, null -> Unit
                    }
                }
            }
            MotionEvent.ACTION_UP -> {
                val moved = drag
                endDrag(apply = true)
                if (!multiTouch && useController && view.width > 0) {
                    val dx = event.x - downX
                    val dy = event.y - downY
                    if (moved == Drag.Other && !touch.fullscreen && VideoGestures.isSwipeUp(dx, dy, view.height)) {
                        view.removeCallbacks(singleTap)
                        touch.onOpenFullscreen()
                    } else if (moved == null && event.eventTime - downAt < longPress && abs(dx) < touchSlop && abs(dy) < touchSlop) {
                        view.removeCallbacks(singleTap)
                        val player = touch.player
                        val result = gestures.onTap(event.eventTime, event.x / view.width, touch.seekable && player?.canSeek() == true)
                        when (val action = result.action) {
                            is TapSeekGestures.Action.Seek -> {
                                player?.let {
                                    val target = (it.currentPosition + action.deltaMs).coerceAtLeast(0)
                                    val duration = it.knownDuration()
                                    it.seekTo(if (duration > 0) target.coerceAtMost(duration) else target)
                                }
                                touch.onSeek(action)
                            }
                            TapSeekGestures.Action.TogglePlayPause -> player?.let { if (it.isPlaying) it.pause() else it.play() }
                            null -> Unit
                        }
                        if (result.scheduleSingleTap) view.postDelayed(singleTap, gestures.doubleTapWindowMs)
                    }
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                endDrag(apply = false)
                multiTouch = false
            }
        }
        true
    }
}
