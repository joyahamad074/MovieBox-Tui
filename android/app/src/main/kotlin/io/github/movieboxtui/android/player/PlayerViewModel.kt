package io.github.movieboxtui.android.player

import android.net.Uri
import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.movieboxtui.android.AppContainer
import io.github.movieboxtui.core.ffi.CoreException
import io.github.movieboxtui.core.ffi.MediaCard
import io.github.movieboxtui.core.ffi.MediaKind
import io.github.movieboxtui.core.ffi.PlaybackSession
import io.github.movieboxtui.core.ffi.StreamOption
import io.github.movieboxtui.core.ffi.StreamQuery
import io.github.movieboxtui.core.ffi.SubtitleTrack
import io.github.movieboxtui.core.ffi.WatchTarget
import io.github.movieboxtui.core.ffi.providerFromKey
import io.github.movieboxtui.core.ffi.providerKey
import io.github.movieboxtui.data.repo.CatalogRepository
import io.github.movieboxtui.data.repo.attempt
import io.github.movieboxtui.data.repo.userMessage
import io.github.movieboxtui.data.settings.VideoFit
import io.github.movieboxtui.player.ExternalPlayer
import io.github.movieboxtui.player.LocalSubtitle
import io.github.movieboxtui.player.PlaybackSpec
import io.github.movieboxtui.player.PlayerPreferences
import io.github.movieboxtui.player.SubtitleShift
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

data class PlayerUi(
    val loading: Boolean = true,
    val error: String? = null,
    val spec: PlaybackSpec? = null,
    /** Bumped whenever the player must (re)load [spec]. */
    val version: Int = 0,
    val seekable: Boolean = true,
    val streams: List<StreamOption> = emptyList(),
    val currentStream: StreamOption? = null,
    val subtitles: List<SubtitleTrack> = emptyList(),
    val activeSubtitle: SubtitleTrack? = null,
    val message: String? = null,
    val preferences: PlayerPreferences = PlayerPreferences(null, null),
    /** Neighbouring episodes for the player's previous/next buttons (series only). */
    val previousEpisode: EpisodeRef? = null,
    val nextEpisode: EpisodeRef? = null,
    val autoPlayNext: Boolean = true,
    val videoFit: VideoFit = VideoFit.FIT,
    /** Streams known to be only 15-minute samples (see [StreamChoice]). */
    val samples: Set<String> = emptySet(),
    val autoPlaySimilar: Boolean = false,
    val subtitleScale: Float = 1f,
    /** How much later (positive) or earlier subtitles show than their file says. */
    val subtitleOffsetMs: Long = 0,
) {
    val canShiftSubtitles: Boolean get() = spec?.subtitles?.firstOrNull()?.let { SubtitleShift.supports(it.path) } == true
}

/** What the player offers when a video ends. */
sealed interface UpNext {
    data class Episode(val ref: EpisodeRef) : UpNext
    data class Title(val card: MediaCard) : UpNext
}

/** Shown over a finished video; [secondsLeft] counts down to [next], null = waits for a choice. */
data class EndCard(val next: UpNext?, val secondsLeft: Int?)

class PlayerViewModel(private val container: AppContainer, initial: PlaybackRequest) : ViewModel() {
    private val _request = MutableStateFlow(initial)

    /** What is open now; the page below the video follows it. */
    val requests: StateFlow<PlaybackRequest> = _request.asStateFlow()
    var request: PlaybackRequest
        get() = _request.value
        private set(value) {
            _request.value = value
        }
    private val _ui = MutableStateFlow(PlayerUi())
    val ui: StateFlow<PlayerUi> = _ui.asStateFlow()
    private var session: PlaybackSession? = null
    private var subtitlePaths = mutableMapOf<String, String>()
    private val checkedStreams = mutableSetOf<String>()
    private val knownSamples = mutableSetOf<String>()

    /** Opening a video or switching its quality; a newer choice replaces it. */
    private var loadJob: Job? = null
    private var subtitleJob: Job? = null

    /** Speed picked in the player; kept for the following videos until the player closes. */
    private var chosenSpeed: Float? = null

    private val _endCard = MutableStateFlow<EndCard?>(null)
    val endCard: StateFlow<EndCard?> = _endCard.asStateFlow()
    private var countdownJob: Job? = null
    private var similarNext: MediaCard? = null

    private val _sleep = MutableStateFlow<SleepTimer>(SleepTimer.Off)
    val sleepTimer: StateFlow<SleepTimer> = _sleep.asStateFlow()
    private var sleepJob: Job? = null
    private val _pauseRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** The player should pause: the sleep timer ran out. */
    val pauseRequests: SharedFlow<Unit> = _pauseRequests.asSharedFlow()

    init {
        load(request)
    }

    private val target: WatchTarget?
        get() {
            val provider = request.provider?.let(::providerFromKey) ?: return null
            val id = request.id ?: return null
            return WatchTarget(
                provider = provider,
                id = id,
                title = request.title,
                kind = if (request.series) MediaKind.SERIES else MediaKind.MOVIE,
                year = request.year,
                posterUrl = request.posterUrl,
                season = if (request.series) request.season.toUInt() else 0u,
                episode = if (request.series) request.episode.toUInt() else 0u,
                streamFilename = _ui.value.currentStream?.filename,
            )
        }

    fun load(next: PlaybackRequest) {
        loadJob?.cancel()
        subtitleJob?.cancel()
        dismissEndCard()
        if (next.id != request.id) similarNext = null
        request = next
        replaceSession(null)
        subtitlePaths.clear()
        checkedStreams.clear()
        knownSamples.clear()
        _ui.update { PlayerUi(version = it.version) }
        loadJob = viewModelScope.launch {
            val settings = container.settings.current()
            val prefs = PlayerPreferences(
                preferredSubtitleLanguage = settings.subtitleLanguage.takeIf { settings.subtitlesByDefault },
                maxVideoHeight = null,
                playbackSpeed = chosenSpeed ?: settings.defaultPlaybackSpeed,
            )
            ensureEpisodeList()
            attempt { prepare(settings.defaultQuality.maxHeight, settings.resumePlayback, settings.subtitlesByDefault, settings.subtitleLanguage) }
                .onSuccess { prepared ->
                    _ui.update {
                        prepared.copy(
                            loading = false,
                            preferences = prefs,
                            version = it.version + 1,
                            previousEpisode = request.previousEpisode(),
                            nextEpisode = request.nextEpisode(),
                            autoPlayNext = settings.autoPlayNextEpisode,
                            videoFit = settings.videoFit,
                            autoPlaySimilar = settings.autoPlaySimilar,
                            subtitleScale = settings.subtitleScale,
                        )
                    }
                }
                .onFailure { e -> _ui.update { it.copy(loading = false, error = e.userMessage()) } }
        }
    }

    /**
     * Episodes opened from "Continue watching" carry no episode list; fetch the (cached) series
     * details so previous/next and auto-play work there too. Best effort: playback does not
     * depend on it. A series picked from the similar titles has no episode yet either; it starts
     * where it was last left.
     */
    private suspend fun ensureEpisodeList() {
        if (request.kind != PlaybackRequest.Kind.TITLE || !request.series || request.episodes.isNotEmpty()) return
        val provider = request.provider?.let(::providerFromKey) ?: return
        val id = request.id ?: return
        attempt { container.catalog.details(provider, id) }.onSuccess { details ->
            request = request.copy(
                episodes = details.seasons.flatMap { s -> s.episodes.map { EpisodeRef(it.season.toInt(), it.number.toInt(), it.title) } },
                siblingIds = request.siblingIds.ifEmpty { details.siblingIds },
            )
        }
        if (request.episode == 0) {
            val last = attempt { container.library.history.first() }.getOrNull()
                ?.firstOrNull { it.id == request.id && it.providerKey == request.provider }
            request = request.atEpisode(
                request.startingEpisode(last?.let { EpisodeRef(it.season.toInt(), it.episode.toInt()) }, finished = last?.completed == true),
            )
        }
    }

    private suspend fun prepare(preferredHeight: Int?, resume: Boolean, subtitlesOn: Boolean, language: String): PlayerUi = when (request.kind) {
        PlaybackRequest.Kind.TITLE -> prepareTitle(preferredHeight, resume, subtitlesOn, language)
        PlaybackRequest.Kind.URL -> {
            val s = container.catalog.openUrl(request.url ?: error("Missing stream address."))
            replaceSession(s)
            PlayerUi(spec = spec(s, null, emptyList(), 0))
        }
        PlaybackRequest.Kind.FTP -> {
            val id = request.ftpServerId ?: error("Missing FTP server.")
            val config = container.ftpServers.connectionConfig(id) ?: error("Re-enter the password for this FTP server in Settings.")
            val s = container.core.ftpOpenPlayback(config, request.ftpPath ?: error("Missing file."))
            replaceSession(s)
            PlayerUi(
                spec = spec(s, null, emptyList(), 0),
                seekable = s.isSeekable(),
                message = if (s.isSeekable()) null else "This server can't seek; playback runs from the start. Download the file to skip around.",
            )
        }
        PlaybackRequest.Kind.LOCAL -> {
            val raw = request.localUri ?: error("Missing file.")
            val url = if (raw.startsWith("content:") || raw.startsWith("file:")) raw else Uri.fromFile(File(raw)).toString()
            val subs = request.localSubtitle?.takeIf { !it.startsWith("content:") && File(it).exists() }?.let {
                listOf(LocalSubtitle(it, "Subtitles", null, isDefault = subtitlesOn))
            }.orEmpty()
            val start = resumeSeconds(resume)
            recordStart(start)
            PlayerUi(spec = PlaybackSpec(url, null, emptyList(), null, request.title, request.subtitle, subs, start * 1000))
        }
    }

    private data class SubtitleChoice(
        val tracks: List<SubtitleTrack> = emptyList(),
        val active: SubtitleTrack? = null,
        val loaded: List<LocalSubtitle> = emptyList(),
    )

    /** Provider subtitles for [stream], with the preferred language already downloaded. */
    private suspend fun loadSubtitles(stream: StreamOption, subtitlesOn: Boolean, language: String): SubtitleChoice {
        if (!stream.hasExternalSubtitles) return SubtitleChoice()
        val tracks = attempt { container.catalog.subtitles(stream.handle) }.getOrDefault(emptyList()).distinctBy { it.url }
        if (!subtitlesOn) return SubtitleChoice(tracks)
        val wanted = tracks.firstOrNull { it.languageCode == language }
            ?: tracks.firstOrNull { it.languageCode == "en" }?.takeIf { language == "en" }
            ?: return SubtitleChoice(tracks)
        val path = attempt { fetchSubtitle(stream, wanted) }.getOrNull() ?: return SubtitleChoice(tracks)
        return SubtitleChoice(tracks, wanted, listOf(LocalSubtitle(path, wanted.label, wanted.languageCode, isDefault = true)))
    }

    /** Where to start: waits for pending progress saves so the latest position is read. */
    private suspend fun resumeSeconds(resume: Boolean): Long {
        if (!resume) return 0L
        val t = target ?: return 0L
        container.progressWriter.flush()
        return container.library.resumePosition(t) ?: 0L
    }

    private fun recordStart(startSecs: Long) {
        val t = target ?: return
        val library = container.library
        container.progressWriter.enqueue { library.recordStart(t, startSecs) }
    }

    private suspend fun prepareTitle(preferredHeight: Int?, resume: Boolean, subtitlesOn: Boolean, language: String): PlayerUi = coroutineScope {
        val provider = request.provider?.let(::providerFromKey) ?: error("Unknown provider.")
        val query = StreamQuery(
            provider = provider,
            id = request.id ?: error("Missing title."),
            season = if (request.series) request.season.toUInt() else 0u,
            episode = if (request.series) request.episode.toUInt() else 0u,
            title = request.title,
            siblingIds = request.siblingIds,
            forceRefresh = false,
        )
        // Finding the resume position, opening the stream and fetching subtitles are
        // independent: run them together so playback starts sooner.
        val startAt = async { resumeSeconds(resume) }
        var streams = container.catalog.streams(query)
        val wanted = request.streamHandle?.let { h -> streams.firstOrNull { it.handle == h } }
        var choice = chooseFullLength(streams, preferredHeight, wanted)
            ?: throw CoreException.NotFound("No playable stream was found.")
        val firstChoice = choice.stream
        var subtitles = async { loadSubtitles(firstChoice, subtitlesOn, language) }
        val s = try {
            container.catalog.openPlayback(choice.stream.handle)
        } catch (e: CoreException.NotFound) {
            streams = container.catalog.streams(query.copy(forceRefresh = true))
            choice = chooseFullLength(streams, choice.stream.height?.toInt() ?: preferredHeight, null) ?: throw e
            subtitles.cancel()
            val refreshed = choice.stream
            subtitles = async { loadSubtitles(refreshed, subtitlesOn, language) }
            container.catalog.openPlayback(refreshed.handle)
        }
        replaceSession(s)
        val start = startAt.await()
        recordStart(start)
        val subs = subtitles.await()
        PlayerUi(
            spec = spec(s, choice.stream, subs.loaded, start * 1000),
            streams = streams,
            currentStream = choice.stream,
            subtitles = subs.tracks,
            activeSubtitle = subs.active,
            samples = choice.samples,
            message = choice.notice,
        )
    }

    private data class Choice(val stream: StreamOption, val samples: Set<String>, val notice: String?)

    /**
     * The preferred stream ([wanted], else the best up to [preferredHeight]) unless it is only a
     * 15-minute sample; then the nearest full-length quality, with a notice saying so.
     */
    private suspend fun chooseFullLength(streams: List<StreamOption>, preferredHeight: Int?, wanted: StreamOption?): Choice? {
        val order = CatalogRepository.preferenceOrder(streams, preferredHeight, wanted)
        val first = order.firstOrNull() ?: return null
        val samples = samplesFor(order)
        val chosen = StreamChoice.pick(order, samples) ?: return null
        return Choice(chosen, samples, StreamChoice.notice(first, chosen, samples))
    }

    /** Checks the DASH options ahead of [order]'s first plain file; returns every sample known. */
    private suspend fun samplesFor(order: List<StreamOption>): Set<String> {
        val pending = StreamChoice.toCheck(order, checkedStreams)
        if (pending.isNotEmpty()) {
            val found = attempt { container.core.findSamples(pending.map { it.handle }) }.getOrDefault(emptyList())
            checkedStreams += pending.map { it.handle }
            knownSamples += found
        }
        return knownSamples.toSet()
    }

    private suspend fun fetchSubtitle(stream: StreamOption, track: SubtitleTrack): String =
        subtitlePaths[track.url] ?: container.catalog.fetchSubtitle(stream.handle, track).also { subtitlePaths[track.url] = it }

    /** What the player loads for session [s]; [stream] is the quality it plays (catalog titles). */
    private fun spec(s: PlaybackSession, stream: StreamOption?, subtitles: List<LocalSubtitle>, startMs: Long) = PlaybackSpec(
        url = s.url(),
        mimeType = s.mimeType(),
        headers = s.requestHeaders().map { it.name to it.value },
        headerHost = s.headerHost(),
        title = request.title,
        subtitle = subtitleLine(request, stream),
        subtitles = subtitles,
        startPositionMs = startMs,
    )

    /** Switches to another quality, continuing from [positionMs]. */
    fun selectStream(option: StreamOption, positionMs: Long, note: String? = null) {
        dismissEndCard()
        _ui.update { it.copy(loading = true) }
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            val samples = samplesFor(listOf(option))
            val message = note ?: if (option.handle in samples) {
                StreamChoice.pickedSample(option, StreamChoice.continuations(_ui.value.streams, option, samples).firstOrNull())
            } else {
                null
            }
            attempt { container.catalog.openPlayback(option.handle) }
                .onSuccess { s ->
                    replaceSession(s)
                    val subs = _ui.value.spec?.subtitles.orEmpty()
                    _ui.update {
                        it.copy(
                            loading = false,
                            currentStream = option,
                            spec = spec(s, option, subs, positionMs),
                            version = it.version + 1,
                            samples = samples,
                            message = message ?: it.message,
                        )
                    }
                }
                .onFailure { e -> _ui.update { it.copy(loading = false, samples = samples, message = e.userMessage()) } }
        }
    }

    /** Side-loads a provider subtitle (or none), continuing from [positionMs]. */
    fun selectSubtitle(track: SubtitleTrack?, positionMs: Long) {
        val current = _ui.value
        val stream = current.currentStream ?: return
        val spec = current.spec ?: return
        subtitleJob?.cancel()
        subtitleJob = viewModelScope.launch {
            if (track == null) {
                _ui.update { it.copy(activeSubtitle = null, subtitleOffsetMs = 0, spec = spec.copy(subtitles = emptyList(), startPositionMs = positionMs), version = it.version + 1) }
                return@launch
            }
            attempt { fetchSubtitle(stream, track) }
                .onSuccess { path ->
                    val subs = listOf(LocalSubtitle(path, track.label, track.languageCode, isDefault = true))
                    _ui.update { it.copy(activeSubtitle = track, subtitleOffsetMs = 0, spec = spec.copy(subtitles = subs, startPositionMs = positionMs), version = it.version + 1) }
                }
                .onFailure { e -> _ui.update { it.copy(message = e.userMessage()) } }
        }
    }

    /**
     * Shows subtitles earlier or later. Several quick taps count as one change: the video is
     * reloaded once, from [position], when they stop.
     */
    fun setSubtitleOffset(offsetMs: Long, position: () -> Long) {
        val current = _ui.value
        if (!current.canShiftSubtitles) return
        val source = current.activeSubtitle?.let { subtitlePaths[it.url] } ?: request.localSubtitle ?: return
        _ui.update { it.copy(subtitleOffsetMs = offsetMs) }
        subtitleJob?.cancel()
        subtitleJob = viewModelScope.launch {
            delay(SUBTITLE_OFFSET_DELAY_MS)
            attempt {
                withContext(Dispatchers.IO) {
                    if (offsetMs == 0L) return@withContext source
                    val original = File(source)
                    val folder = File(container.cacheDir, "shifted-subtitles").apply { mkdirs() }
                    val target = File(folder, "current.${original.extension}")
                    target.writeText(SubtitleShift.shift(original.readText(), offsetMs))
                    target.path
                }
            }.onSuccess { path ->
                _ui.update { ui ->
                    val spec = ui.spec ?: return@update ui
                    ui.copy(spec = spec.copy(subtitles = spec.subtitles.map { it.copy(path = path) }, startPositionMs = position()), version = ui.version + 1)
                }
            }.onFailure { e -> _ui.update { it.copy(message = e.userMessage()) } }
        }
    }

    /** Subtitle text size; remembered for the next videos too. */
    fun setSubtitleScale(scale: Float) {
        _ui.update { it.copy(subtitleScale = scale) }
        container.appScope.launch { attempt { container.settings.update { it.copy(subtitleScale = scale) } } }
    }

    /** The user picked another speed in the player. */
    fun onSpeedChanged(speed: Float) {
        if (speed == _ui.value.preferences.playbackSpeed) return
        chosenSpeed = speed
        _ui.update { it.copy(preferences = it.preferences.copy(playbackSpeed = speed)) }
    }

    fun setSleepTimer(timer: SleepTimer) {
        sleepJob?.cancel()
        _sleep.value = timer
        if (timer is SleepTimer.At) {
            sleepJob = viewModelScope.launch {
                delay(timer.leftMs(SystemClock.elapsedRealtime()))
                _sleep.value = SleepTimer.Off
                cancelCountdown()
                _pauseRequests.tryEmit(Unit)
                _ui.update { it.copy(message = "Paused by the sleep timer") }
            }
        }
    }

    /** Queues a progress save; it completes even if this screen is closing. */
    fun onProgress(positionMs: Long, durationMs: Long, finished: Boolean = false) {
        val t = target ?: return
        if (positionMs <= 0 && !finished) return
        val library = container.library
        container.progressWriter.enqueue {
            library.recordProgress(t, positionMs / 1000, durationMs.takeIf { it > 0 }?.div(1000), finished)
        }
    }

    /**
     * Called at the end of a stream; returns true when playback goes on by itself: a 15-minute
     * sample continues in a full-length quality, a finished episode moves to the next one after a
     * short countdown. Otherwise the end card waits for a choice.
     */
    fun onEnded(durationMs: Long): Boolean {
        val ui = _ui.value
        val current = ui.currentStream
        if (current != null && current.handle in ui.samples && StreamChoice.continuations(ui.streams, current, ui.samples).isNotEmpty()) {
            // Not finished: only the sample is. Keep the position, without the sample's length.
            onProgress(durationMs, 0)
            continueAfterSample(current, durationMs)
            return true
        }
        onProgress(durationMs, durationMs, finished = true)
        val sleeping = _sleep.value == SleepTimer.EndOfVideo
        if (sleeping) _sleep.value = SleepTimer.Off
        val next = request.nextEpisode()?.let(UpNext::Episode) ?: similarNext?.let(UpNext::Title)
        val goesOn = !sleeping && when (next) {
            is UpNext.Episode -> ui.autoPlayNext
            is UpNext.Title -> ui.autoPlaySimilar
            null -> false
        }
        countdownJob?.cancel()
        _endCard.value = EndCard(next, COUNTDOWN_SECONDS.takeIf { goesOn })
        if (goesOn) {
            countdownJob = viewModelScope.launch {
                for (left in COUNTDOWN_SECONDS downTo 1) {
                    _endCard.value = EndCard(next, left)
                    delay(1_000)
                }
                countdownJob = null // playNext() must not cancel the coroutine it runs in
                playNext()
            }
        }
        return goesOn
    }

    /** The best similar title, offered when nothing else follows. */
    fun offerNext(card: MediaCard?) {
        similarNext = card
    }

    fun playNext() {
        when (val next = _endCard.value?.next) {
            is UpNext.Episode -> load(request.atEpisode(next.ref))
            is UpNext.Title -> openTitle(next.card)
            null -> Unit
        }
    }

    /** Stops the countdown but keeps the end card. */
    fun cancelCountdown() {
        countdownJob?.cancel()
        countdownJob = null
        _endCard.update { it?.copy(secondsLeft = null) }
    }

    fun dismissEndCard() {
        countdownJob?.cancel()
        countdownJob = null
        _endCard.value = null
    }

    /** Opens another title in this player; a series starts where it was last left. */
    fun openTitle(card: MediaCard) = load(
        PlaybackRequest(
            kind = PlaybackRequest.Kind.TITLE,
            title = card.title,
            provider = providerKey(card.provider),
            id = card.id,
            series = card.kind == MediaKind.SERIES,
            year = card.year,
            posterUrl = card.posterUrl,
        ),
    )

    private fun continueAfterSample(sample: StreamOption, positionMs: Long) {
        _ui.update { it.copy(loading = true) }
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            val candidates = StreamChoice.continuations(_ui.value.streams, sample, knownSamples)
            val samples = samplesFor(candidates)
            val next = candidates.firstOrNull { it.handle !in samples }
            if (next == null) {
                _ui.update { it.copy(loading = false, samples = samples, message = StreamChoice.ONLY_SAMPLES) }
            } else {
                loadJob = null // selectStream() must not cancel the coroutine it runs in
                selectStream(next, positionMs, StreamChoice.continued(sample, next))
            }
        }
    }

    /** Previous/next buttons: saves where the current episode was left, then opens [ref]. */
    fun playEpisode(ref: EpisodeRef, positionMs: Long, durationMs: Long) {
        onProgress(positionMs, durationMs)
        load(request.atEpisode(ref))
    }

    /** An episode tapped below the video; a downloaded file continues with the online episodes. */
    fun playListedEpisode(ref: EpisodeRef, all: List<EpisodeRef>, positionMs: Long, durationMs: Long) {
        onProgress(positionMs, durationMs)
        load(request.streaming().copy(series = true, episodes = all).atEpisode(ref))
    }

    fun externalIntent() = _ui.value.spec?.let { ExternalPlayer.intent(it.url, it.mimeType, request.title, it.headers) }

    fun consumeMessage() = _ui.update { it.copy(message = null) }

    /**
     * What the current stream really is, as the provider serves it to this device (manifest
     * type, length, periods, servers). Shown in the player and written to the log file.
     */
    suspend fun streamInfo(): Result<List<String>> {
        val stream = _ui.value.currentStream
        val header = listOfNotNull(
            "Title: ${request.title}${request.subtitle?.let { " · $it" } ?: ""}",
            "App: ${io.github.movieboxtui.android.BuildConfig.VERSION_NAME}",
        )
        if (stream == null) {
            val what = when (request.kind) {
                PlaybackRequest.Kind.LOCAL -> "Downloaded file on this device"
                PlaybackRequest.Kind.FTP -> "File on your FTP server"
                PlaybackRequest.Kind.URL -> "Live or direct stream"
                PlaybackRequest.Kind.TITLE -> "Stream not loaded yet"
            }
            return Result.success(header + what)
        }
        return attempt { container.core.streamInfo(stream.handle) }.map { info -> header + info.lines }
    }

    /** Fit / Stretch / Crop; remembered for the next videos too. */
    fun setVideoFit(fit: VideoFit) {
        _ui.update { it.copy(videoFit = fit) }
        container.appScope.launch { attempt { container.settings.update { it.copy(videoFit = fit) } } }
    }

    companion object {
        const val COUNTDOWN_SECONDS = 8
        private const val SUBTITLE_OFFSET_DELAY_MS = 900L

        /**
         * The line under the title: the episode for series, else the quality being played. Takes
         * the new stream explicitly, so switching quality shows the new one at once.
         */
        fun subtitleLine(request: PlaybackRequest, stream: StreamOption?): String? =
            request.subtitle ?: if (request.series && request.episode > 0) {
                PlaybackRequest.episodeLabel(request.season, request.episode, request.episodes.firstOrNull { it.season == request.season && it.episode == request.episode }?.title)
            } else {
                stream?.label
            }

        /** Menu labels for subtitle tracks; repeated names get a number ("English", "English 2"). */
        fun menuLabels(labels: List<String>): List<String> {
            val seen = mutableMapOf<String, Int>()
            return labels.map { label ->
                val count = (seen[label] ?: 0) + 1
                seen[label] = count
                if (count == 1) label else "$label $count"
            }
        }
    }

    private fun replaceSession(next: PlaybackSession?) {
        session?.let {
            it.stop()
            it.close()
        }
        session = next
    }

    override fun onCleared() {
        replaceSession(null)
    }
}
