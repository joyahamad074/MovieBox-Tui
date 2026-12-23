package io.github.movieboxtui.android.player

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridItemScope
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import io.github.movieboxtui.android.ui.components.PosterCard
import io.github.movieboxtui.core.ffi.MediaCard
import io.github.movieboxtui.core.ffi.MediaDetailsInfo
import io.github.movieboxtui.core.ffi.MediaKind
import io.github.movieboxtui.core.ffi.TvChannel

/** What can be tapped below the video. */
class WatchPageActions(
    val onFavorite: () -> Unit = {},
    val onDownload: () -> Unit = {},
    val onSleepTimer: () -> Unit = {},
    val onMore: () -> Unit = {},
    val onSeason: (Int) -> Unit = {},
    val onEpisode: (EpisodeRef) -> Unit = {},
    val onTitle: (MediaCard) -> Unit = {},
    val onChannel: (TvChannel) -> Unit = {},
    val onRetry: () -> Unit = {},
    val onConsumeMessage: () -> Unit = {},
)

/**
 * Everything below (or beside) the video: what is playing, its episodes, and what to watch next.
 */
@Composable
fun WatchPage(
    request: PlaybackRequest,
    subtitle: String?,
    state: WatchPageState,
    sleepTimer: SleepTimer,
    actions: WatchPageActions,
    modifier: Modifier = Modifier,
) {
    val grid = rememberLazyGridState()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(request.id, request.url, request.ftpPath) { grid.scrollToItem(0) }
    LaunchedEffect(state.message) {
        state.message?.let {
            snackbar.showSnackbar(it)
            actions.onConsumeMessage()
        }
    }
    // A Surface, so text without a color of its own is readable on the dark page.
    Surface(modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(104.dp),
                state = grid,
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = 12.dp,
                    bottom = 24.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding(),
                ),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier.fillMaxSize().testTag("watch-page"),
            ) {
                wide("about") { About(request, subtitle, state.details) }
                wide("actions") { Actions(request, state, sleepTimer, actions) }
                if (request.series && state.details != null && state.details.seasons.isNotEmpty()) {
                    wide("episodes") { Episodes(request, state, actions) }
                }
                if (state.channels.isNotEmpty()) {
                    wide("channels-title") { Heading("More channels") }
                    itemsIndexed(state.channels, key = { index, channel -> "c$index-${channel.id}" }, span = { _, _ -> GridItemSpan(maxLineSpan) }) { _, channel ->
                        ChannelRow(channel) { actions.onChannel(channel) }
                    }
                }
                if (state.similarLoading) {
                    wide("loading") {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            Text("Finding similar titles…", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
                state.similarError?.let { error ->
                    wide("error") {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Similar titles couldn't be loaded. $error", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                            TextButton(onClick = actions.onRetry) { Text("Retry") }
                        }
                    }
                }
                titles("Similar to this", "related", state.similar.related, actions.onTitle)
                titles("Popular now", "popular", state.similar.popular, actions.onTitle)
            }
            SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()))
        }
    }
}

/** An item across the whole width. */
private fun LazyGridScope.wide(key: String, content: @Composable LazyGridItemScope.() -> Unit) =
    item(key = key, span = { GridItemSpan(maxLineSpan) }, content = content)

private fun LazyGridScope.titles(heading: String, key: String, cards: List<MediaCard>, onTitle: (MediaCard) -> Unit) {
    if (cards.isEmpty()) return
    wide("$key-title") { Heading(heading) }
    itemsIndexed(cards, key = { index, card -> "$key$index-${card.id}" }) { index, card ->
        PosterCard(
            title = card.title,
            posterUrl = card.posterUrl,
            caption = listOfNotNull(card.year?.take(4), "Series".takeIf { card.kind == MediaKind.SERIES }).joinToString(" · ").ifBlank { null },
            rating = card.rating?.takeIf { it.isNotBlank() },
            modifier = Modifier.fillMaxWidth().testTag("$key-$index"),
            onClick = { onTitle(card) },
        )
    }
}

@Composable
private fun Heading(text: String) = Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 4.dp))

@Composable
private fun About(request: PlaybackRequest, subtitle: String?, details: MediaDetailsInfo?) {
    var expanded by rememberSaveable(request.id) { mutableStateOf(false) }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column(Modifier.fillMaxWidth().animateContentSize(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(request.title, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onBackground, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (!subtitle.isNullOrBlank()) Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (details != null) {
            val facts = listOfNotNull(
                details.imdbRating?.takeIf { it.isNotBlank() }?.let { "★ $it" },
                details.year?.take(4),
                details.duration?.takeIf { it.isNotBlank() },
                details.genres.take(3).joinToString(", ").ifBlank { null },
            )
            if (facts.isNotEmpty()) Text(facts.joinToString("  ·  "), style = MaterialTheme.typography.bodySmall, color = muted)
            details.description?.takeIf { it.isNotBlank() }?.let { text ->
                Text(
                    text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = if (expanded) Int.MAX_VALUE else 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.clickable(onClickLabel = if (expanded) "Show less" else "Show more") { expanded = !expanded }.padding(top = 4.dp),
                )
            }
            if (expanded) {
                listOfNotNull(details.director?.let { "Director: $it" }, details.stars?.let { "Cast: $it" }).forEach {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = muted)
                }
            }
        }
    }
}

@Composable
private fun Actions(request: PlaybackRequest, state: WatchPageState, sleepTimer: SleepTimer, actions: WatchPageActions) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (state.details != null) {
            ActionChip(if (state.favorite) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder, if (state.favorite) "In favorites" else "Favorite", actions.onFavorite)
        }
        if (request.kind == PlaybackRequest.Kind.TITLE) ActionChip(Icons.Filled.Download, "Download", actions.onDownload)
        ActionChip(Icons.Filled.Bedtime, sleepLabel(sleepTimer) ?: "Sleep timer", actions.onSleepTimer)
        ActionChip(Icons.Filled.MoreHoriz, "More", actions.onMore)
    }
}

@Composable
private fun ActionChip(icon: ImageVector, label: String, onClick: () -> Unit) =
    AssistChip(onClick = onClick, label = { Text(label) }, leadingIcon = { Icon(icon, null, Modifier.size(18.dp)) })

@Composable
private fun Episodes(request: PlaybackRequest, state: WatchPageState, actions: WatchPageActions) {
    val seasons = state.details?.seasons.orEmpty()
    val episodes = state.episodes.filter { it.season == state.season }
    val row = rememberLazyListState()
    LaunchedEffect(state.season, request.episode, episodes.size) {
        val current = episodes.indexOfFirst { it.season == request.season && it.episode == request.episode }
        if (episodes.isNotEmpty()) row.scrollToItem(current.coerceAtLeast(0))
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Heading("Episodes")
        if (seasons.size > 1) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(seasons, key = { it.number.toInt() }) { season ->
                    val number = season.number.toInt()
                    FilterChip(selected = number == state.season, onClick = { actions.onSeason(number) }, label = { Text("Season $number") })
                }
            }
        }
        LazyRow(state = row, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            itemsIndexed(episodes, key = { index, _ -> index }) { _, ref ->
                EpisodeCard(ref, playing = ref.season == request.season && ref.episode == request.episode) { actions.onEpisode(ref) }
            }
        }
    }
}

@Composable
private fun EpisodeCard(ref: EpisodeRef, playing: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(10.dp)
    val scheme = MaterialTheme.colorScheme
    Column(
        Modifier
            .width(148.dp)
            .clip(shape)
            .background(if (playing) scheme.primaryContainer else scheme.surfaceVariant)
            .then(if (playing) Modifier.border(1.dp, scheme.primary, shape) else Modifier)
            .clickable(enabled = !playing, onClick = onClick)
            .padding(12.dp)
            .testTag("episode-${ref.season}-${ref.episode}"),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            if (playing) "Now playing" else "Episode ${ref.episode}",
            style = MaterialTheme.typography.labelMedium,
            color = if (playing) scheme.onPrimaryContainer else scheme.onSurfaceVariant,
        )
        Text(
            ref.title?.takeIf { it.isNotBlank() } ?: "Episode ${ref.episode}",
            style = MaterialTheme.typography.bodyMedium,
            color = if (playing) scheme.onPrimaryContainer else scheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ChannelRow(channel: TvChannel, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.size(44.dp).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.LiveTv, null, tint = MaterialTheme.colorScheme.outline)
            channel.logoUrl?.let { AsyncImage(model = it, contentDescription = null, modifier = Modifier.fillMaxSize()) }
        }
        Column(Modifier.weight(1f)) {
            Text(channel.name, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onBackground)
            Text(channel.group, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
    }
}
