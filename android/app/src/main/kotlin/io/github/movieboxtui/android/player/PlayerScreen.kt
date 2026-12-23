package io.github.movieboxtui.android.player

import android.app.Activity
import android.content.Intent
import android.view.View
import android.view.accessibility.CaptioningManager
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.BrightnessMedium
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import io.github.movieboxtui.android.ui.components.Format
import io.github.movieboxtui.data.repo.userMessage
import io.github.movieboxtui.data.settings.VideoFit
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/** Opens the player's options at a given page; the page below the video uses it too. */
fun interface OpenMenu {
    operator fun invoke(page: MenuPage)
}

private data class Scrub(val targetMs: Long, val deltaMs: Long)

/**
 * The video with its controls and, unless it is full screen, the [page] that goes with it.
 */
@Composable
fun PlayerScreen(
    ui: PlayerUi,
    player: Player?,
    inPip: Boolean,
    fullscreen: Boolean,
    locked: Boolean,
    playbackError: String?,
    endCard: EndCard?,
    sleepTimer: SleepTimer,
    actions: PlayerActions,
    onVideoBounds: (Rect) -> Unit = {},
    page: @Composable (OpenMenu) -> Unit,
) {
    var menu by remember { mutableStateOf<MenuPage?>(null) }
    var streamInfo by remember { mutableStateOf<StreamInfoState?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(ui.message) {
        if (ui.message != null) {
            delay(6_000)
            actions.consumeMessage()
        }
    }
    LaunchedEffect(inPip) { if (inPip) menu = null }
    val openMenu = remember { OpenMenu { menu = it } }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        PlayerLayout(
            fullscreen = fullscreen || inPip,
            // Above the page the status bar stays visible, with black behind it.
            modifier = Modifier.fillMaxSize().then(
                if (fullscreen || inPip) Modifier else Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)),
            ),
            video = {
                Box(Modifier.fillMaxSize().clipToBounds().onGloballyPositioned { onVideoBounds(it.boundsInWindow()) }) {
                    Video(ui, player, inPip, fullscreen, locked, playbackError, endCard, actions, openMenu)
                }
            },
            page = { page(openMenu) },
        )
        menu?.takeIf { !inPip && !locked }?.let { open ->
            PlayerMenu(
                page = open,
                ui = ui,
                fullscreen = fullscreen,
                sleepTimer = sleepTimer,
                actions = actions,
                onPage = { menu = it },
                onStreamInfo = {
                    streamInfo = StreamInfoState.Loading
                    scope.launch {
                        streamInfo = actions.streamInfo().fold({ StreamInfoState.Ready(it) }, { StreamInfoState.Failed(it.userMessage()) })
                    }
                },
                onDismiss = { menu = null },
            )
        }
        streamInfo?.takeIf { !inPip }?.let { state -> StreamInfoDialog(state, onDismiss = { streamInfo = null }) }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun BoxScope.Video(
    ui: PlayerUi,
    player: Player?,
    inPip: Boolean,
    fullscreen: Boolean,
    locked: Boolean,
    playbackError: String?,
    endCard: EndCard?,
    actions: PlayerActions,
    openMenu: OpenMenu,
) {
    var controlsVisible by remember { mutableStateOf(true) }
    val context = LocalContext.current
    val windowLevels = remember(context) { (context as? Activity)?.let(::PlayerLevels) }
    DisposableEffect(windowLevels) { onDispose { windowLevels?.resetBrightness() } }
    var levelFeedback by remember { mutableStateOf<Pair<VideoGestures.Level, Float>?>(null) }
    var levelFeedbackKey by remember { mutableIntStateOf(0) }
    var fitLabel by remember { mutableStateOf<String?>(null) }
    var fitLabelKey by remember { mutableIntStateOf(0) }
    val gestures = remember { TapSeekGestures() }
    var seekFeedback by remember { mutableStateOf<TapSeekGestures.Action.Seek?>(null) }
    var seekFeedbackKey by remember { mutableIntStateOf(0) }
    var scrub by remember { mutableStateOf<Scrub?>(null) }
    var boosted by remember { mutableStateOf(false) }
    val currentUi by rememberUpdatedState(ui)
    val currentPlayer by rememberUpdatedState(player)
    val currentFullscreen by rememberUpdatedState(fullscreen)
    val currentActions by rememberUpdatedState(actions)
    val touch = remember(windowLevels) {
        object : PlayerTouch {
            override val player get() = currentPlayer
            override val seekable get() = currentUi.seekable
            override val fullscreen get() = currentFullscreen
            override val fit get() = currentUi.videoFit
            override val levels: PlayerLevels? = windowLevels
            override fun onSeek(feedback: TapSeekGestures.Action.Seek) {
                seekFeedback = feedback
                seekFeedbackKey++
            }
            override fun onScrub(targetMs: Long?, deltaMs: Long) {
                scrub = targetMs?.let { Scrub(it, deltaMs) }
            }
            override fun onLevel(level: VideoGestures.Level, value: Float) {
                levelFeedback = level to value
                levelFeedbackKey++
            }
            override fun onFit(fit: VideoFit) {
                currentActions.setFit(fit)
                fitLabel = VideoGestures.label(fit)
                fitLabelKey++
            }
            override fun onBoost(on: Boolean) {
                boosted = on
                currentActions.boost(on)
            }
            override fun onOpenFullscreen() = currentActions.setFullscreen(true)
        }
    }
    val captionScale = remember(context) {
        context.getSystemService(CaptioningManager::class.java)?.takeIf { it.isEnabled }?.fontScale ?: 1f
    }
    AndroidView(
        factory = { ctx ->
            PlayerView(ctx).apply {
                setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { visibility -> controlsVisible = visibility == View.VISIBLE })
                // Also called when the update below sets the button; only a tap differs from the screen.
                setFullscreenButtonClickListener { wanted -> if (wanted != currentFullscreen) currentActions.setFullscreen(wanted) }
                handleTouch(gestures, touch)
            }
        },
        update = { view ->
            view.player = player
            view.resizeMode = when (ui.videoFit) {
                VideoFit.FIT -> AspectRatioFrameLayout.RESIZE_MODE_FIT
                VideoFit.STRETCH -> AspectRatioFrameLayout.RESIZE_MODE_FILL
                VideoFit.CROP -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            }
            val controls = !inPip && !locked && endCard == null
            if (!controls) view.hideController()
            view.useController = controls
            view.setFullscreenButtonState(fullscreen)
            view.setShowFastForwardButton(ui.seekable)
            view.setShowRewindButton(ui.seekable)
            // One subtitle button only: the top bar's when the provider offers subtitles,
            // otherwise the player's own button for subtitles inside the file.
            view.setShowSubtitleButton(ui.subtitles.isEmpty())
            // On the small portrait video subtitles would be tiny at the usual share of its height.
            val small = if (fullscreen || inPip) 1f else SMALL_VIDEO_SUBTITLES
            view.subtitleView?.setFractionalTextSize(SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * captionScale * ui.subtitleScale * small)
        },
        modifier = Modifier.fillMaxSize(),
    )
    if (inPip) {
        if (ui.loading) CircularProgressIndicator(Modifier.align(Alignment.Center))
        return
    }
    seekFeedback?.let { feedback ->
        LaunchedEffect(seekFeedbackKey) {
            delay(gestures.streakWindowMs + 200)
            seekFeedback = null
        }
        SeekIndicator(feedback, Modifier.align(if (feedback.zone == TapSeekGestures.Zone.LEFT) Alignment.CenterStart else Alignment.CenterEnd))
    }
    levelFeedback?.let { (level, value) ->
        LaunchedEffect(levelFeedbackKey) {
            delay(800)
            levelFeedback = null
        }
        LevelIndicator(level, value, Modifier.align(Alignment.TopCenter).padding(top = 72.dp))
    }
    fitLabel?.let { label ->
        LaunchedEffect(fitLabelKey) {
            delay(1_200)
            fitLabel = null
        }
        Bubble(label, Modifier.align(Alignment.Center))
    }
    scrub?.let {
        val sign = if (it.deltaMs < 0) "-" else "+"
        Bubble("${Format.duration(it.targetMs / 1000)}  ($sign${Format.duration(abs(it.deltaMs) / 1000)})", Modifier.align(Alignment.Center))
    }
    if (boosted) Bubble("2x speed", Modifier.align(Alignment.TopCenter).padding(top = 16.dp))
    if (ui.loading) CircularProgressIndicator(Modifier.align(Alignment.Center))
    val error = ui.error ?: playbackError
    if (error != null) {
        ErrorCard(error, canOpenExternally = ui.spec != null, actions, Modifier.align(Alignment.Center))
    } else if (endCard != null) {
        EndCardOverlay(endCard, onPlayNext = actions::playNext, onReplay = actions::replay, onCancel = actions::cancelCountdown)
    }
    if (locked) {
        LockedOverlay(onUnlock = { actions.setLocked(false) })
    } else if (controlsVisible || endCard != null || error != null) {
        TopBar(ui, fullscreen, actions, openMenu)
    }
    ui.message?.let {
        Text(
            it,
            color = Color.White,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = if (fullscreen) 96.dp else 56.dp, start = 16.dp, end = 16.dp).background(Color.Black.copy(alpha = 0.7f), RoundedCornerShape(8.dp)).padding(10.dp),
        )
    }
}

/** Subtitles on the portrait video, relative to their usual share of the video's height. */
private const val SMALL_VIDEO_SUBTITLES = 1.4f

@Composable
private fun TopBar(ui: PlayerUi, fullscreen: Boolean, actions: PlayerActions, openMenu: OpenMenu) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(Color.Black.copy(alpha = 0.45f))
            .then(if (fullscreen) Modifier.windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top)) else Modifier)
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = actions::back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Color.White) }
        if (fullscreen) {
            IconButton(onClick = { actions.setLocked(true) }) { Icon(Icons.Filled.Lock, "Lock screen", tint = Color.White) }
        }
        // Below the portrait video the page already shows the title.
        Column(Modifier.weight(1f)) {
            if (fullscreen) {
                Text(ui.spec?.title ?: "", color = Color.White, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                ui.spec?.subtitle?.let { Text(it, color = Color.White.copy(alpha = 0.75f), style = MaterialTheme.typography.bodySmall, maxLines = 1) }
            }
        }
        if (ui.subtitles.isNotEmpty()) {
            IconButton(onClick = { openMenu(MenuPage.SUBTITLES) }) { Icon(Icons.Filled.ClosedCaption, "Subtitles", tint = Color.White) }
        }
        if (ui.streams.size > 1) {
            IconButton(onClick = { openMenu(MenuPage.QUALITY) }) { Icon(Icons.Filled.HighQuality, "Quality", tint = Color.White) }
        }
        IconButton(onClick = actions::pip) { Icon(Icons.Filled.PictureInPictureAlt, "Picture in picture", tint = Color.White) }
        IconButton(onClick = { openMenu(MenuPage.MAIN) }) { Icon(Icons.Filled.MoreVert, "More options", tint = Color.White) }
    }
}

@Composable
private fun ErrorCard(error: String, canOpenExternally: Boolean, actions: PlayerActions, modifier: Modifier) {
    Column(
        modifier.padding(start = 16.dp, end = 16.dp, top = 48.dp, bottom = 8.dp).background(Color.Black.copy(alpha = 0.8f), RoundedCornerShape(12.dp)).padding(12.dp).verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(error, color = Color.White, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = actions::retry) { Text("Retry") }
            if (canOpenExternally) OutlinedButton(onClick = actions::openExternal) { Text("Other player") }
            OutlinedButton(onClick = actions::close) { Text("Close") }
        }
    }
}

/** What to do after the video ended: the next one (counting down if it starts by itself) or again. */
@Composable
fun EndCardOverlay(card: EndCard, onPlayNext: () -> Unit, onReplay: () -> Unit, onCancel: () -> Unit) {
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.75f)).testTag("end-card"), contentAlignment = Alignment.Center) {
        Column(
            Modifier.padding(start = 16.dp, end = 16.dp, top = 48.dp, bottom = 8.dp).verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            val (heading, name) = when (val next = card.next) {
                is UpNext.Episode -> "Next episode" to PlaybackRequest.episodeLabel(next.ref.season, next.ref.episode, next.ref.title)
                is UpNext.Title -> "Similar to this" to next.card.title
                null -> "Finished" to null
            }
            Text(if (card.secondsLeft != null) "$heading in ${card.secondsLeft}" else heading, color = Color.White.copy(alpha = 0.8f), style = MaterialTheme.typography.labelLarge)
            if (name != null) Text(name, color = Color.White, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (card.next != null) Button(onClick = onPlayNext) { Text("Play now") }
                if (card.secondsLeft != null) {
                    OutlinedButton(onClick = onCancel) { Text("Cancel", color = Color.White) }
                } else {
                    OutlinedButton(onClick = onReplay) { Text("Watch again", color = Color.White) }
                }
            }
        }
    }
}

@Composable
private fun Bubble(text: String, modifier: Modifier) {
    Text(
        text,
        color = Color.White,
        style = MaterialTheme.typography.titleMedium,
        modifier = modifier.background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(8.dp)).padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

/** Brightness / volume level while swiping. */
@Composable
private fun LevelIndicator(level: VideoGestures.Level, value: Float, modifier: Modifier) {
    Row(
        modifier.background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(24.dp)).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            if (level == VideoGestures.Level.VOLUME) Icons.AutoMirrored.Filled.VolumeUp else Icons.Filled.BrightnessMedium,
            contentDescription = if (level == VideoGestures.Level.VOLUME) "Volume" else "Brightness",
            tint = Color.White,
        )
        LinearProgressIndicator(progress = { value }, modifier = Modifier.width(140.dp), color = Color.White, trackColor = Color.White.copy(alpha = 0.3f))
        Text("${(value * 100).roundToInt()}%", color = Color.White, style = MaterialTheme.typography.labelLarge)
    }
}

/** MX Player-style feedback on the side that was tapped: "10 seconds", "20 seconds", … */
@Composable
private fun SeekIndicator(feedback: TapSeekGestures.Action.Seek, modifier: Modifier) {
    val left = feedback.zone == TapSeekGestures.Zone.LEFT
    val shape = if (left) RoundedCornerShape(topEndPercent = 50, bottomEndPercent = 50) else RoundedCornerShape(topStartPercent = 50, bottomStartPercent = 50)
    Box(
        modifier.fillMaxHeight().fillMaxWidth(0.35f).background(Color.White.copy(alpha = 0.12f), shape),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(if (left) Icons.Filled.FastRewind else Icons.Filled.FastForward, contentDescription = null, tint = Color.White, modifier = Modifier.size(40.dp))
            Text("${feedback.totalMs / 1000} seconds", color = Color.White, style = MaterialTheme.typography.titleMedium)
        }
    }
}

private sealed interface StreamInfoState {
    data object Loading : StreamInfoState
    data class Ready(val lines: List<String>) : StreamInfoState
    data class Failed(val message: String) : StreamInfoState
}

/** Stream info with a Share button, for diagnosing streams that look wrong (e.g. stop early). */
@Composable
private fun StreamInfoDialog(state: StreamInfoState, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val text = when (state) {
        StreamInfoState.Loading -> null
        is StreamInfoState.Ready -> state.lines.joinToString("\n")
        is StreamInfoState.Failed -> "Could not read the stream: ${state.message}"
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Stream info") },
        text = {
            if (text == null) {
                CircularProgressIndicator()
            } else {
                Text(text, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace), modifier = Modifier.verticalScroll(rememberScrollState()))
            }
        },
        confirmButton = {
            if (text != null) {
                TextButton(onClick = {
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
                    context.startActivity(Intent.createChooser(send, "Share stream info"))
                }) { Text("Share") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}
