package io.github.movieboxtui.android.player

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Constraints
import kotlin.math.roundToInt

/**
 * Places the video and the page that goes with it:
 *
 * * full screen → only the video;
 * * upright → a 16:9 video on top, the page below;
 * * wide (tablets, split screen) → the video on the left, the page beside it.
 *
 * The video is always the first child, so turning the phone resizes the same view and playback
 * carries on without a break.
 */
@Composable
fun PlayerLayout(fullscreen: Boolean, modifier: Modifier = Modifier, video: @Composable () -> Unit, page: @Composable () -> Unit) {
    Layout(
        modifier = modifier,
        content = {
            Box(Modifier.testTag("player-video")) { video() }
            if (!fullscreen) Box(Modifier.testTag("player-page")) { page() }
        },
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val pageMeasurable = measurables.getOrNull(1)
        if (pageMeasurable == null) {
            val video1 = measurables[0].measure(Constraints.fixed(width, height))
            return@Layout layout(width, height) { video1.place(0, 0) }
        }
        val beside = width > height
        val videoWidth = if (beside) (width * WIDE_VIDEO_SHARE).roundToInt() else width
        val videoHeight = (videoWidth * 9f / 16f).roundToInt().coerceAtMost(if (beside) height else (height * MAX_UPRIGHT_SHARE).roundToInt())
        val videoPlaceable = measurables[0].measure(Constraints.fixed(videoWidth, videoHeight))
        val pagePlaceable = pageMeasurable.measure(
            if (beside) Constraints.fixed(width - videoWidth, height) else Constraints.fixed(width, height - videoHeight),
        )
        layout(width, height) {
            videoPlaceable.place(0, 0)
            if (beside) pagePlaceable.place(videoWidth, 0) else pagePlaceable.place(0, videoHeight)
        }
    }
}

private const val WIDE_VIDEO_SHARE = 0.64f

/** In a squarish window the page still gets some room. */
private const val MAX_UPRIGHT_SHARE = 0.6f
