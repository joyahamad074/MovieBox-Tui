package io.github.movieboxtui.android.player

import android.Manifest
import android.app.PictureInPictureParams
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Rational
import android.view.OrientationEventListener
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Rect
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import io.github.movieboxtui.android.MovieBoxApplication
import io.github.movieboxtui.android.ui.theme.MovieBoxTheme
import io.github.movieboxtui.core.ffi.StreamOption
import io.github.movieboxtui.core.ffi.SubtitleTrack
import io.github.movieboxtui.data.settings.AppSettings
import io.github.movieboxtui.data.settings.ThemeMode
import io.github.movieboxtui.data.settings.VideoFit
import io.github.movieboxtui.player.MediaItems
import io.github.movieboxtui.player.PlaybackSpec
import io.github.movieboxtui.player.PlayerPreferences
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * The watch screen: the video on top with details and similar titles below, or the video alone
 * in full screen. Owns the ExoPlayer and MediaSession so they follow the Activity lifecycle;
 * [PlayerViewModel] decides what to play, [PlayerPageViewModel] fills the page, and
 * [PlayerOrientation] decides which way up the phone's screen is.
 */
@OptIn(UnstableApi::class)
class PlayerActivity : ComponentActivity() {
    private lateinit var vm: PlayerViewModel
    private lateinit var pageVm: PlayerPageViewModel
    private var player: ExoPlayer? = null
    private var session: MediaSession? = null
    private var loadedVersion = -1

    /** [PlaybackRequest.key] of what [player] holds; its position belongs to nothing else. */
    private var boundKey: String? = null
    private val inPip = mutableStateOf(false)

    /** What the UI and media session drive: the ExoPlayer wrapped for episode navigation. */
    private val playerState = mutableStateOf<Player?>(null)
    private val playbackError = mutableStateOf<String?>(null)
    private val locked = mutableStateOf(false)
    private var boosting = false
    private val screenOn by lazy { KeepScreenOn(window) }

    // ---- which way up ---------------------------------------------------------------------

    private var orientation = PlayerOrientation()
    private val configuration = mutableStateOf<Configuration?>(null)
    private val multiWindow = mutableStateOf(false)

    /** Full screen where turning the screen isn't an option: tablets and split screen. */
    private val chosenFullscreen = mutableStateOf(false)
    private val freeWindow by derivedStateOf {
        multiWindow.value || (configuration.value?.smallestScreenWidthDp ?: 0) >= LARGE_SCREEN_DP
    }
    private val fullscreen by derivedStateOf {
        if (freeWindow) chosenFullscreen.value else configuration.value?.orientation == Configuration.ORIENTATION_LANDSCAPE
    }

    /** Back leaves the player straight from full screen if that is how the video was opened. */
    private var pageSeen = true
    private val angle by lazy {
        object : OrientationEventListener(this) {
            override fun onOrientationChanged(degrees: Int) {
                if (!freeWindow && !locked.value && orientation.onAngle(degrees, autoRotateOn())) applyOrientation()
            }
        }
    }
    private var videoBounds: Rect? = null

    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val request = PlaybackRequest.from(intent) ?: run { finish(); return }
        val container = (application as MovieBoxApplication).container
        val factory = viewModelFactory {
            initializer { PlayerViewModel(container, request) }
            initializer { PlayerPageViewModel(container) }
        }
        val models = ViewModelProvider(this, factory)
        vm = models[PlayerViewModel::class.java]
        pageVm = models[PlayerPageViewModel::class.java]
        WindowCompat.setDecorFitsSystemWindows(window, false)
        configuration.value = Configuration(resources.configuration)
        multiWindow.value = isInMultiWindowMode
        applyOrientation()
        lifecycleScope.launch {
            if (!container.settings.current().openVideosInPortrait) {
                pageSeen = false
                chosenFullscreen.value = true
                orientation = PlayerOrientation(startInPortrait = false)
                applyOrientation()
            }
        }
        setContent {
            val settings by container.settings.settings.collectAsState(initial = AppSettings())
            // The page sits under a video, so it stays dark even when the rest follows the system.
            MovieBoxTheme(if (settings.theme == ThemeMode.AMOLED) ThemeMode.AMOLED else ThemeMode.DARK) {
                val ui by vm.ui.collectAsState()
                val playing by vm.requests.collectAsState()
                val endCard by vm.endCard.collectAsState()
                val sleep by vm.sleepTimer.collectAsState()
                val page by pageVm.state.collectAsState()
                LaunchedEffect(playing.key) {
                    // Something else was opened: the old video must not keep playing under it.
                    if (boundKey != null && boundKey != playing.key) releasePlayer(save = false)
                }
                LaunchedEffect(playing) { pageVm.show(playing) }
                LaunchedEffect(page.similar) { vm.offerNext(page.similar.related.firstOrNull()) }
                LaunchedEffect(ui.version, ui.spec) {
                    val spec = ui.spec ?: return@LaunchedEffect
                    if (ui.version != loadedVersion) {
                        loadedVersion = ui.version
                        bind(spec, ui.preferences)
                    }
                }
                LaunchedEffect(Unit) {
                    while (true) {
                        delay(10_000)
                        if (player?.isPlaying == true) saveProgress()
                    }
                }
                LaunchedEffect(Unit) { vm.pauseRequests.collect { player?.pause() } }
                LaunchedEffect(fullscreen, inPip.value) {
                    if (inPip.value) return@LaunchedEffect
                    // Opening sideways, the screen is still upright for a moment; that isn't the page.
                    if (!fullscreen && (freeWindow || orientation.hold != PlayerOrientation.Hold.LANDSCAPE)) pageSeen = true
                    showSystemBars(!fullscreen)
                }
                BackHandler(enabled = fullscreen) { actions.back() }
                PlayerScreen(
                    ui = ui,
                    player = playerState.value,
                    inPip = inPip.value,
                    fullscreen = fullscreen,
                    locked = locked.value,
                    playbackError = playbackError.value,
                    endCard = endCard,
                    sleepTimer = sleep,
                    actions = actions,
                    onVideoBounds = ::onVideoBounds,
                ) { openMenu ->
                    WatchPage(
                        request = playing,
                        subtitle = ui.spec?.subtitle ?: playing.subtitle,
                        state = page,
                        sleepTimer = sleep,
                        actions = remember(openMenu) { pageActions(openMenu) },
                    )
                }
            }
        }
    }

    /** Opened again from outside (another title while in picture-in-picture). */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val request = PlaybackRequest.from(intent) ?: return
        setIntent(intent)
        // Released even if it is the same video, so it starts playing rather than staying paused.
        releasePlayer(save = true)
        playbackError.value = null
        if (request.key != vm.request.key) {
            // Another video picked in the app starts like any other, also when this one was full screen.
            lifecycleScope.launch {
                val portrait = (application as MovieBoxApplication).container.settings.current().openVideosInPortrait
                if (portrait) pageSeen = true
                if (portrait == fullscreen) actions.setFullscreen(!portrait)
            }
        }
        vm.load(request)
    }

    private fun pageActions(openMenu: OpenMenu) = WatchPageActions(
        onFavorite = pageVm::toggleFavorite,
        onDownload = {
            askForNotifications()
            pageVm.download(vm.ui.value.currentStream)
        },
        onSleepTimer = { openMenu(MenuPage.SLEEP) },
        onMore = { openMenu(MenuPage.MAIN) },
        onSeason = pageVm::selectSeason,
        onEpisode = { ref ->
            playbackError.value = null
            vm.playListedEpisode(ref, pageVm.state.value.episodes, currentPosition(), currentDuration())
        },
        onTitle = { card -> leaveFor { vm.openTitle(card) } },
        onChannel = { channel ->
            pageVm.markWatched(channel)
            leaveFor {
                vm.load(vm.request.copy(title = channel.name, subtitle = channel.group, url = channel.streamUrl, channelId = channel.id))
            }
        },
        onRetry = pageVm::retry,
        onConsumeMessage = pageVm::consumeMessage,
    )

    private fun leaveFor(open: () -> Unit) {
        saveProgress()
        playbackError.value = null
        open()
    }

    private val actions = object : PlayerActions {
        override fun back() {
            if (fullscreen && pageSeen) setFullscreen(false) else close()
        }

        override fun close() = finish()

        override fun setFullscreen(fullscreen: Boolean) {
            chosenFullscreen.value = fullscreen
            orientation.choose(landscape = fullscreen)
            applyOrientation()
        }

        override fun setLocked(locked: Boolean) {
            this@PlayerActivity.locked.value = locked
            applyOrientation()
        }

        override fun pip() = enterPip()
        override fun openExternal() = this@PlayerActivity.openExternal()
        override fun retry() {
            releasePlayer(save = false)
            playbackError.value = null
            vm.load(vm.request)
        }

        override fun selectQuality(option: StreamOption) = vm.selectStream(option, currentPosition())
        override fun selectSubtitle(track: SubtitleTrack?) = vm.selectSubtitle(track, currentPosition())
        override fun setSubtitleScale(scale: Float) = vm.setSubtitleScale(scale)
        override fun setSubtitleOffset(offsetMs: Long) = vm.setSubtitleOffset(offsetMs) { currentPosition() }
        override fun setSpeed(speed: Float) {
            vm.onSpeedChanged(speed)
            player?.setPlaybackSpeed(speed)
        }

        override fun boost(on: Boolean) {
            boosting = on
            player?.setPlaybackSpeed(if (on) VideoGestures.BOOST_SPEED else vm.ui.value.preferences.playbackSpeed)
        }

        override fun setFit(fit: VideoFit) = vm.setVideoFit(fit)
        override fun setSleepTimer(timer: SleepTimer) = vm.setSleepTimer(timer)
        override fun replay() {
            vm.dismissEndCard()
            player?.run {
                seekTo(0)
                play()
            }
        }

        override fun playNext() = vm.playNext()
        override fun cancelCountdown() = vm.cancelCountdown()
        override fun consumeMessage() = vm.consumeMessage()
        override suspend fun streamInfo() = vm.streamInfo()
    }

    // ---- playback ---------------------------------------------------------------------------

    private fun currentPosition() = player?.currentPosition ?: 0
    private fun currentDuration() = player?.duration ?: 0

    /** Saves the position, unless the player still holds something other than what is open. */
    private fun saveProgress(positionMs: Long = currentPosition()) {
        if (player != null && boundKey == vm.request.key) vm.onProgress(positionMs, currentDuration())
    }

    private fun bind(spec: PlaybackSpec, prefs: PlayerPreferences) {
        playbackError.value = null
        val container = (application as MovieBoxApplication).container
        // A new quality or subtitle must not start a video that was paused.
        val stayPaused = player?.playWhenReady == false && boundKey == vm.request.key
        releasePlayer(save = false)
        val exo = container.playerFactory.create(spec, prefs)
        boundKey = vm.request.key
        exo.addListener(screenOn)
        exo.addListener(object : Player.Listener {
            private val current get() = player === exo && boundKey == vm.request.key

            override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
                // Save right after a seek, so skipping ahead and leaving keeps the new position.
                if (reason == Player.DISCONTINUITY_REASON_SEEK) saveProgress(newPosition.positionMs)
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (state != Player.STATE_ENDED || !current) return
                val goesOn = vm.onEnded(exo.duration)
                // The small picture-in-picture window has no buttons for the end card.
                if (inPip.value) {
                    if (!goesOn) finish() else if (vm.endCard.value != null) vm.playNext()
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying && current) vm.dismissEndCard()
                if (!isPlaying && exo.playbackState != Player.STATE_ENDED) saveProgress()
                updatePipParams(isPlaying)
            }

            override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
                if (!boosting) vm.onSpeedChanged(playbackParameters.speed)
            }

            override fun onPlayerError(error: PlaybackException) {
                playbackError.value = when (error.errorCode) {
                    PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                    PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
                    PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
                    PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
                    PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
                    -> "This device can't decode this stream's video or audio format (for example DTS audio). Try another quality or open it in an external player."
                    PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> "The server refused the stream. It may have expired — retry to refresh it."
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
                    -> "The connection was lost. Check your network and retry."
                    else -> "Playback failed (${error.errorCodeName})."
                }
            }
        })
        exo.setMediaItem(MediaItems.build(spec), spec.startPositionMs)
        exo.prepare()
        exo.playWhenReady = !stayPaused
        val ui = vm.ui.value
        val controls = EpisodeAwarePlayer(
            exo,
            hasPrevious = ui.previousEpisode != null,
            hasNext = ui.nextEpisode != null,
            onPrevious = { ui.previousEpisode?.let { vm.playEpisode(it, exo.currentPosition, exo.duration) } },
            onNext = { ui.nextEpisode?.let { vm.playEpisode(it, exo.currentPosition, exo.duration) } },
        )
        player = exo
        playerState.value = controls
        session = MediaSession.Builder(this, controls).setId("moviebox-${System.nanoTime()}").build()
    }

    private fun releasePlayer(save: Boolean) {
        if (save) saveProgress()
        screenOn.apply(false)
        session?.release()
        session = null
        player?.release()
        player = null
        boundKey = null
        boosting = false
        playerState.value = null
    }

    private fun openExternal() {
        val intent = vm.externalIntent() ?: return
        player?.pause()
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            playbackError.value = "No external video player is installed."
        }
    }

    /** Asked the first time a download is queued (Android 13+), as in the rest of the app. */
    private fun askForNotifications() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    // ---- window -------------------------------------------------------------------------------

    private fun autoRotateOn() = Settings.System.getInt(contentResolver, Settings.System.ACCELEROMETER_ROTATION, 0) == 1

    private fun applyOrientation() {
        requestedOrientation = when {
            locked.value -> ActivityInfo.SCREEN_ORIENTATION_LOCKED
            freeWindow -> ActivityInfo.SCREEN_ORIENTATION_USER
            else -> when (orientation.hold) {
                PlayerOrientation.Hold.PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                PlayerOrientation.Hold.LANDSCAPE -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                PlayerOrientation.Hold.FOLLOW_PHONE -> ActivityInfo.SCREEN_ORIENTATION_USER
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // The picture-in-picture window's own size says nothing about the screen.
        if (isInPictureInPictureMode) return
        val wasFree = freeWindow
        configuration.value = Configuration(newConfig)
        multiWindow.value = isInMultiWindowMode
        // Folded, unfolded or put in split screen: other rules apply from here.
        if (wasFree != freeWindow) applyOrientation()
    }

    private fun showSystemBars(show: Boolean) {
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (show) show(WindowInsetsCompat.Type.systemBars()) else hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    // ---- picture in picture --------------------------------------------------------------------

    private fun pipParams(autoEnter: Boolean): PictureInPictureParams {
        val builder = PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9))
        // Shrinks from where the video is, not from the whole page.
        videoBounds?.let { builder.setSourceRectHint(android.graphics.Rect(it.left.roundToInt(), it.top.roundToInt(), it.right.roundToInt(), it.bottom.roundToInt())) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) builder.setAutoEnterEnabled(autoEnter).setSeamlessResizeEnabled(true)
        return builder.build()
    }

    private fun updatePipParams(playing: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) runCatching { setPictureInPictureParams(pipParams(autoEnter = playing)) }
    }

    private fun onVideoBounds(bounds: Rect) {
        if (inPip.value || bounds == videoBounds || bounds.isEmpty) return
        videoBounds = bounds
        updatePipParams(player?.isPlaying == true)
    }

    private fun enterPip() {
        if (packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) {
            runCatching { enterPictureInPictureMode(pipParams(autoEnter = true)) }
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S && player?.isPlaying == true) enterPip()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPip.value = isInPictureInPictureMode
        if (!isInPictureInPictureMode) {
            configuration.value = Configuration(newConfig)
            multiWindow.value = isInMultiWindowMode
        }
    }

    // ---- lifecycle -------------------------------------------------------------------------------

    override fun onStart() {
        super.onStart()
        if (angle.canDetectOrientation()) angle.enable()
    }

    override fun onStop() {
        super.onStop()
        angle.disable()
        if (!isInPictureInPictureMode && ::vm.isInitialized) {
            // Nothing may start by itself while the player is out of sight.
            vm.cancelCountdown()
            saveProgress()
            player?.pause()
        }
    }

    override fun onDestroy() {
        if (::vm.isInitialized) releasePlayer(save = true)
        super.onDestroy()
    }

    private companion object {
        /** From this width up Android ignores orientation requests, and turning isn't needed. */
        const val LARGE_SCREEN_DP = 600
    }
}
