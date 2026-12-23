package io.github.movieboxtui.android.player

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.movieboxtui.data.settings.VideoFit
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.abs

enum class MenuPage(val title: String) {
    MAIN("Player options"),
    QUALITY("Quality"),
    SUBTITLES("Subtitles"),
    SPEED("Playback speed"),
    SIZE("Video size"),
    SLEEP("Sleep timer"),
}

private val SPEEDS = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)
private val SUBTITLE_SIZES = listOf("Small" to 0.75f, "Normal" to 1f, "Large" to 1.3f, "Extra large" to 1.7f)
private const val SUBTITLE_STEP_MS = 500L

internal fun speedLabel(speed: Float): String = if (speed == 1f) "Normal" else "${speed.toString().removeSuffix(".0")}x"

internal fun offsetLabel(offsetMs: Long): String = when {
    offsetMs == 0L -> "In sync"
    else -> String.format(Locale.US, "%.1f s %s", abs(offsetMs) / 1000.0, if (offsetMs > 0) "later" else "earlier")
}

/** The sleep timer's remaining time, refreshed while it is shown. */
@Composable
internal fun sleepLabel(timer: SleepTimer): String? {
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(timer) {
        while (timer is SleepTimer.At) {
            now = SystemClock.elapsedRealtime()
            delay(5_000)
        }
    }
    return SleepTimer.label(timer, now)
}

/**
 * The player's options, drawn inside the player rather than in a window of its own, so opening
 * it never brings the system bars back over a full-screen video.
 */
@Composable
fun PlayerMenu(
    page: MenuPage,
    ui: PlayerUi,
    fullscreen: Boolean,
    sleepTimer: SleepTimer,
    actions: PlayerActions,
    onPage: (MenuPage) -> Unit,
    onStreamInfo: () -> Unit,
    onDismiss: () -> Unit,
) {
    BackHandler { onDismiss() }
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.5f))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClickLabel = "Close options", onClick = onDismiss),
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surface,
            contentColor = MaterialTheme.colorScheme.onSurface,
            shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .widthIn(max = 520.dp)
                .fillMaxWidth()
                // Taps between rows must not fall through to the scrim.
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
                .testTag("player-menu"),
        ) {
            Column(Modifier.navigationBarsPadding().padding(bottom = 8.dp)) {
                Row(Modifier.padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (page != MenuPage.MAIN) {
                        IconButton(onClick = { onPage(MenuPage.MAIN) }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "All options") }
                    }
                    Text(page.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f).padding(start = 8.dp))
                    IconButton(onClick = onDismiss) { Icon(Icons.Filled.Close, "Close") }
                }
                Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                    when (page) {
                        MenuPage.MAIN -> MainPage(ui, fullscreen, sleepTimer, actions, onPage, onStreamInfo, onDismiss)
                        MenuPage.QUALITY -> ui.streams.forEach { option ->
                            Choice(StreamChoice.menuLabel(option, ui.samples), option.handle == ui.currentStream?.handle) {
                                onDismiss()
                                actions.selectQuality(option)
                            }
                        }
                        MenuPage.SUBTITLES -> SubtitlePage(ui, actions, onDismiss)
                        MenuPage.SPEED -> SPEEDS.forEach { speed ->
                            Choice(speedLabel(speed), speed == ui.preferences.playbackSpeed) {
                                onDismiss()
                                actions.setSpeed(speed)
                            }
                        }
                        MenuPage.SIZE -> VideoFit.entries.forEach { fit ->
                            Choice(VideoGestures.label(fit), fit == ui.videoFit) {
                                onDismiss()
                                actions.setFit(fit)
                            }
                        }
                        MenuPage.SLEEP -> SleepPage(sleepTimer, actions, onDismiss)
                    }
                }
            }
        }
    }
}

@Composable
private fun MainPage(
    ui: PlayerUi,
    fullscreen: Boolean,
    sleepTimer: SleepTimer,
    actions: PlayerActions,
    onPage: (MenuPage) -> Unit,
    onStreamInfo: () -> Unit,
    onDismiss: () -> Unit,
) {
    if (ui.streams.size > 1) {
        MenuRow(Icons.Filled.HighQuality, "Quality", ui.currentStream?.let { it.quality ?: it.label }) { onPage(MenuPage.QUALITY) }
    }
    if (ui.subtitles.isNotEmpty() || ui.spec?.subtitles?.isNotEmpty() == true) {
        MenuRow(Icons.Filled.ClosedCaption, "Subtitles", ui.activeSubtitle?.label ?: if (ui.spec?.subtitles?.isNotEmpty() == true) "On" else "Off") { onPage(MenuPage.SUBTITLES) }
    } else {
        MenuRow(Icons.Filled.ClosedCaption, "Subtitle size", SUBTITLE_SIZES.firstOrNull { it.second == ui.subtitleScale }?.first) { onPage(MenuPage.SUBTITLES) }
    }
    if (ui.seekable) MenuRow(Icons.Filled.Speed, "Playback speed", speedLabel(ui.preferences.playbackSpeed)) { onPage(MenuPage.SPEED) }
    MenuRow(Icons.Filled.AspectRatio, "Video size", VideoGestures.label(ui.videoFit)) { onPage(MenuPage.SIZE) }
    MenuRow(Icons.Filled.Bedtime, "Sleep timer", sleepLabel(sleepTimer) ?: "Off") { onPage(MenuPage.SLEEP) }
    if (fullscreen) {
        MenuRow(Icons.Filled.Lock, "Lock screen", null) {
            onDismiss()
            actions.setLocked(true)
        }
    }
    MenuRow(Icons.Filled.PictureInPictureAlt, "Picture in picture", null) {
        onDismiss()
        actions.pip()
    }
    MenuRow(Icons.AutoMirrored.Filled.OpenInNew, "Open in another player", null) {
        onDismiss()
        actions.openExternal()
    }
    MenuRow(Icons.Outlined.Info, "Stream info", null) {
        onDismiss()
        onStreamInfo()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SubtitlePage(ui: PlayerUi, actions: PlayerActions, onDismiss: () -> Unit) {
    if (ui.subtitles.isNotEmpty()) {
        Choice("Off", ui.activeSubtitle == null) {
            onDismiss()
            actions.selectSubtitle(null)
        }
        val labels = PlayerViewModel.menuLabels(ui.subtitles.map { it.label })
        ui.subtitles.forEachIndexed { index, track ->
            Choice(labels[index], track == ui.activeSubtitle) {
                onDismiss()
                actions.selectSubtitle(track)
            }
        }
    }
    SmallHeading("Size")
    FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SUBTITLE_SIZES.forEach { (label, scale) ->
            FilterChip(selected = ui.subtitleScale == scale, onClick = { actions.setSubtitleScale(scale) }, label = { Text(label) })
        }
    }
    if (ui.canShiftSubtitles) {
        SmallHeading("Timing: ${offsetLabel(ui.subtitleOffsetMs)}")
        FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { actions.setSubtitleOffset(ui.subtitleOffsetMs - SUBTITLE_STEP_MS) }) { Text("Earlier") }
            OutlinedButton(onClick = { actions.setSubtitleOffset(ui.subtitleOffsetMs + SUBTITLE_STEP_MS) }) { Text("Later") }
            if (ui.subtitleOffsetMs != 0L) OutlinedButton(onClick = { actions.setSubtitleOffset(0) }) { Text("Reset") }
        }
    }
}

@Composable
private fun SleepPage(timer: SleepTimer, actions: PlayerActions, onDismiss: () -> Unit) {
    fun choose(next: SleepTimer) {
        onDismiss()
        actions.setSleepTimer(next)
    }
    if (timer is SleepTimer.At) sleepLabel(timer)?.let { SmallHeading(it) }
    Choice("Off", timer == SleepTimer.Off) { choose(SleepTimer.Off) }
    SleepTimer.MINUTES.forEach { minutes ->
        Choice("$minutes minutes", selected = false) { choose(SleepTimer.At(SystemClock.elapsedRealtime() + minutes * 60_000L)) }
    }
    Choice("End of this video", timer == SleepTimer.EndOfVideo) { choose(SleepTimer.EndOfVideo) }
}

@Composable
private fun SmallHeading(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp),
    )
}

@Composable
private fun MenuRow(icon: ImageVector, label: String, value: String?, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(label, modifier = Modifier.weight(1f))
        if (value != null) {
            Text(value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 200.dp))
        }
    }
}

@Composable
private fun Choice(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, modifier = Modifier.weight(1f), color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
        if (selected) Icon(Icons.Filled.Check, "Selected", tint = MaterialTheme.colorScheme.primary)
    }
}
