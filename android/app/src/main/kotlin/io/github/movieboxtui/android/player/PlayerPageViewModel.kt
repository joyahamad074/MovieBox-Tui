package io.github.movieboxtui.android.player

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.movieboxtui.android.AppContainer
import io.github.movieboxtui.core.ffi.MediaCard
import io.github.movieboxtui.core.ffi.MediaDetailsInfo
import io.github.movieboxtui.core.ffi.MediaKind
import io.github.movieboxtui.core.ffi.ProviderId
import io.github.movieboxtui.core.ffi.StreamOption
import io.github.movieboxtui.core.ffi.TvChannel
import io.github.movieboxtui.core.ffi.providerFromKey
import io.github.movieboxtui.data.repo.SimilarTitles
import io.github.movieboxtui.data.repo.attempt
import io.github.movieboxtui.data.repo.userMessage
import io.github.movieboxtui.downloads.TitleDownload
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Everything below the video, except what the player itself knows. */
data class WatchPageState(
    val details: MediaDetailsInfo? = null,
    val favorite: Boolean = false,
    /** Season whose episodes are listed. */
    val season: Int = 1,
    val similar: SimilarTitles.Result = SimilarTitles.Result(),
    val similarLoading: Boolean = false,
    val similarError: String? = null,
    /** Other channels of the same playlist (Live TV). */
    val channels: List<TvChannel> = emptyList(),
    val message: String? = null,
) {
    val episodes: List<EpisodeRef>
        get() = details?.seasons.orEmpty().flatMap { s -> s.episodes.map { EpisodeRef(it.season.toInt(), it.number.toInt(), it.title) } }
}

/**
 * Details, episodes and similar titles for the video being watched. Kept apart from
 * [PlayerViewModel] so nothing here can hold up or stop playback.
 */
class PlayerPageViewModel(private val container: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(WatchPageState())
    val state: StateFlow<WatchPageState> = _state.asStateFlow()
    private var shown: PlaybackRequest? = null
    private var job: Job? = null

    fun show(request: PlaybackRequest) {
        val previous = shown
        shown = request
        if (previous != null && sameTitle(previous, request)) {
            // Another episode of the same series: only follow it to its season.
            if (request.season != previous.season && request.season > 0) selectSeason(request.season)
            return
        }
        job?.cancel()
        _state.value = WatchPageState(season = request.season.coerceAtLeast(1), similarLoading = request.channelId == null)
        job = viewModelScope.launch {
            if (request.channelId != null) loadChannels(request) else loadTitle(request)
        }
    }

    fun retry() {
        val request = shown ?: return
        shown = null
        show(request)
    }

    private fun sameTitle(a: PlaybackRequest, b: PlaybackRequest) =
        if (a.id != null || b.id != null) a.id == b.id && a.provider == b.provider else a.key == b.key

    private suspend fun loadChannels(request: PlaybackRequest) {
        val playlist = request.playlist ?: return
        attempt { container.tv.channels(playlist, false) }.onSuccess { content ->
            _state.update { it.copy(channels = moreChannels(content.channels, request)) }
        }
    }

    private suspend fun loadTitle(request: PlaybackRequest) {
        val provider = request.provider?.let(::providerFromKey)
        val id = request.id
        val details = if (provider != null && id != null) {
            attempt { container.catalog.details(provider, id) }.getOrNull()
        } else {
            null
        }
        if (details != null) {
            val first = details.seasons.firstOrNull()?.number?.toInt() ?: 1
            _state.update { it.copy(details = details, season = shown?.season?.takeIf { s -> s > 0 } ?: first) }
            attempt { container.library.isFavorite(card(details, request)) }.onSuccess { fav -> _state.update { it.copy(favorite = fav) } }
        }
        // Without details (an FTP file, a provider that is down) the title itself still helps.
        val subject = details ?: bareDetails(request, provider)
        attempt { container.similar.forTitle(subject) }
            .onSuccess { found -> _state.update { it.copy(similar = found, similarLoading = false) } }
            .onFailure { e -> _state.update { it.copy(similarLoading = false, similarError = e.userMessage()) } }
    }

    fun selectSeason(season: Int) = _state.update { it.copy(season = season) }

    fun toggleFavorite() {
        val request = shown ?: return
        val details = _state.value.details ?: return
        viewModelScope.launch {
            attempt { container.library.setFavorite(card(details, request), !_state.value.favorite) }
                .onSuccess { fav -> _state.update { it.copy(favorite = fav, message = if (fav) "Added to favorites" else "Removed from favorites") } }
                .onFailure { e -> _state.update { it.copy(message = e.userMessage()) } }
        }
    }

    /** Downloads what is playing, in the quality being watched. */
    fun download(stream: StreamOption?) {
        val request = shown ?: return
        val provider = request.provider ?: return
        val id = request.id ?: return
        viewModelScope.launch {
            val settings = container.settings.current()
            attempt {
                container.downloadScheduler.enqueue(
                    TitleDownload(
                        providerKey = provider,
                        subjectId = id,
                        title = request.title,
                        series = request.series,
                        year = request.year ?: _state.value.details?.year,
                        posterUrl = request.posterUrl ?: _state.value.details?.posterUrl,
                        season = if (request.series) request.season else 0,
                        episode = if (request.series) request.episode else 0,
                        episodeTitle = request.episodes.firstOrNull { it.season == request.season && it.episode == request.episode }?.title,
                        qualityLabel = stream?.quality,
                        preferredHeight = stream?.height?.toInt() ?: settings.defaultQuality.maxHeight,
                        releaseFilename = stream?.filename,
                        subtitleLanguage = settings.subtitleLanguage.takeIf { settings.subtitlesByDefault },
                    ),
                )
            }
                .onSuccess { _state.update { it.copy(message = "Added to downloads") } }
                .onFailure { e -> _state.update { it.copy(message = e.userMessage()) } }
        }
    }

    fun markWatched(channel: TvChannel) {
        val playlist = shown?.playlist ?: return
        container.appScope.launch { attempt { container.tv.markWatched(playlist, channel) } }
    }

    fun consumeMessage() = _state.update { it.copy(message = null) }

    private fun card(details: MediaDetailsInfo, request: PlaybackRequest) = MediaCard(
        provider = details.provider,
        id = details.id,
        title = details.title,
        kind = details.kind,
        year = details.year,
        posterUrl = details.posterUrl ?: request.posterUrl,
        backdropUrl = null,
        seasonCount = details.seasons.size.toUInt(),
        genre = details.genres.joinToString().ifBlank { null },
        rating = details.imdbRating,
    )

    private fun bareDetails(request: PlaybackRequest, provider: ProviderId?) = MediaDetailsInfo(
        provider = provider ?: ProviderId.MOVIE_BOX,
        id = request.id.orEmpty(),
        title = request.title,
        kind = if (request.series) MediaKind.SERIES else MediaKind.MOVIE,
        year = request.year,
        description = null,
        tagline = null,
        imdbRating = null,
        director = null,
        stars = null,
        duration = null,
        genres = emptyList(),
        posterUrl = request.posterUrl,
        seasons = emptyList(),
        audioVariants = emptyList(),
        siblingIds = request.siblingIds,
    )

    companion object {
        const val MAX_CHANNELS = 60

        /** Channels of the same group first, then the rest of the playlist. */
        fun moreChannels(all: List<TvChannel>, playing: PlaybackRequest): List<TvChannel> {
            val group = all.firstOrNull { it.id == playing.channelId }?.group ?: playing.subtitle
            return all.filter { it.id != playing.channelId && it.streamUrl != playing.url }
                .sortedByDescending { it.group == group } // stable: keeps the playlist's order
                .take(MAX_CHANNELS)
        }
    }
}
