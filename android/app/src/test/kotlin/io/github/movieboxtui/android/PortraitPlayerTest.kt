package io.github.movieboxtui.android

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.movieboxtui.android.player.EndCard
import io.github.movieboxtui.android.player.EndCardOverlay
import io.github.movieboxtui.android.player.EpisodeRef
import io.github.movieboxtui.android.player.PlaybackRequest
import io.github.movieboxtui.android.player.PlayerLayout
import io.github.movieboxtui.android.player.PlayerOrientation
import io.github.movieboxtui.android.player.PlayerOrientation.Hold
import io.github.movieboxtui.android.player.PlayerPageViewModel
import io.github.movieboxtui.android.player.SleepTimer
import io.github.movieboxtui.android.player.UpNext
import io.github.movieboxtui.android.player.VideoGestures
import io.github.movieboxtui.android.player.WatchPage
import io.github.movieboxtui.android.player.WatchPageActions
import io.github.movieboxtui.android.player.WatchPageState
import io.github.movieboxtui.android.player.offsetLabel
import io.github.movieboxtui.android.player.speedLabel
import io.github.movieboxtui.core.ffi.MediaCard
import io.github.movieboxtui.core.ffi.MediaKind
import io.github.movieboxtui.core.ffi.ProviderId
import io.github.movieboxtui.core.ffi.TvChannel
import io.github.movieboxtui.data.repo.SimilarTitles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class PortraitPlayerTest {
    @get:Rule val compose = createComposeRule()

    // ---- which way up ---------------------------------------------------------------------

    @Test
    fun aVideoOpensInPortraitEvenWhenThePhoneIsHeldSideways() {
        val o = PlayerOrientation()
        assertEquals(Hold.PORTRAIT, o.hold)
        assertFalse(o.onAngle(90, autoRotate = true))
        assertEquals(Hold.PORTRAIT, o.hold)
        // Held upright once, turning the phone turns the video from then on.
        assertTrue(o.onAngle(5, autoRotate = true))
        assertEquals(Hold.FOLLOW_PHONE, o.hold)
    }

    @Test
    fun theFullScreenButtonTurnsTheVideoWhateverThePhoneDoes() {
        val o = PlayerOrientation()
        assertEquals(Hold.LANDSCAPE, o.choose(landscape = true))
        assertFalse(o.onAngle(0, autoRotate = true)) // still upright: must not flip straight back
        assertTrue(o.onAngle(270, autoRotate = true))
        assertEquals(Hold.PORTRAIT, o.choose(landscape = false))
    }

    @Test
    fun withAutoRotateOffOnlyTheButtonTurnsTheVideo() {
        val o = PlayerOrientation()
        assertFalse(o.onAngle(0, autoRotate = false))
        o.choose(landscape = true)
        assertFalse(o.onAngle(90, autoRotate = false))
        assertFalse(o.onAngle(-1, autoRotate = true)) // lying flat says nothing
        assertEquals(Hold.LANDSCAPE, o.hold)
    }

    // ---- layout ---------------------------------------------------------------------------

    @Test
    fun uprightTheVideoIsWideOnTopAndThePageFillsTheRest() {
        compose.setContent {
            Box(Modifier.requiredSize(320.dp, 470.dp)) { PlayerLayout(fullscreen = false, video = {}, page = {}) }
        }
        compose.onNodeWithTag("player-video").assertWidthIsEqualTo(320.dp).assertHeightIsEqualTo(180.dp)
        compose.onNodeWithTag("player-page").assertWidthIsEqualTo(320.dp).assertHeightIsEqualTo(290.dp)
    }

    @Test
    fun goingFullScreenKeepsTheSameVideoView() {
        var fullscreen by mutableStateOf(false)
        val seen = mutableListOf<Any>()
        compose.setContent {
            Box(Modifier.requiredSize(300.dp, 400.dp)) {
                PlayerLayout(fullscreen = fullscreen, video = {
                    val view = remember { Any().also { seen += it } }
                    Box(Modifier.fillMaxSize()) { check(view === seen.first()) }
                }, page = {})
            }
        }
        compose.runOnIdle { fullscreen = true }
        compose.onNodeWithTag("player-video").assertHeightIsEqualTo(400.dp)
        compose.onNodeWithTag("player-page").assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, seen.size) }
    }

    // ---- the page below the video -----------------------------------------------------------

    private fun card(id: String, title: String, kind: MediaKind = MediaKind.MOVIE) = MediaCard(
        provider = ProviderId.MOVIE_BOX,
        id = id,
        title = title,
        kind = kind,
        year = "2024",
        posterUrl = null,
        backdropUrl = null,
        seasonCount = 0u,
        genre = "Action",
        rating = null,
    )

    private val movie = PlaybackRequest(kind = PlaybackRequest.Kind.TITLE, title = "Dune: Part Two", provider = "moviebox", id = "1")

    @Test
    fun similarTitlesShowBelowTheVideoAndOpenWhenTapped() {
        val opened = mutableListOf<MediaCard>()
        val first = card("2", "Arrival")
        val state = WatchPageState(similar = SimilarTitles.Result(related = listOf(first), popular = listOf(card("3", "Foundation", MediaKind.SERIES))))
        compose.setContent {
            Box(Modifier.requiredSize(320.dp, 460.dp)) {
                WatchPage(movie, "1080p", state, SleepTimer.Off, WatchPageActions(onTitle = { opened += it }))
            }
        }
        compose.onNodeWithText("Dune: Part Two").assertIsDisplayed()
        compose.onNodeWithTag("watch-page").performScrollToNode(hasTestTag("related-0"))
        compose.onNodeWithTag("related-0").performClick()
        compose.runOnIdle { assertEquals(listOf(first), opened) }
        compose.onNodeWithTag("watch-page").performScrollToNode(hasTestTag("popular-0"))
        compose.onNodeWithTag("popular-0").assertExists()
    }

    @Test
    fun aFailedSearchForSimilarTitlesCanBeRetried() {
        var retries = 0
        compose.setContent {
            WatchPage(movie, null, WatchPageState(similarError = "No connection."), SleepTimer.Off, WatchPageActions(onRetry = { retries++ }))
        }
        compose.onNodeWithText("Retry").performClick()
        compose.runOnIdle { assertEquals(1, retries) }
    }

    @Test
    fun otherChannelsListTheSameGroupFirst() {
        fun channel(id: String, group: String) = TvChannel(id = id, name = "Channel $id", logoUrl = null, group = group, streamUrl = "https://tv.example/$id")
        val all = listOf(channel("a", "News"), channel("b", "Sports"), channel("c", "News"), channel("d", "Sports"))
        val playing = PlaybackRequest(kind = PlaybackRequest.Kind.URL, title = "Channel b", url = "https://tv.example/b", channelId = "b")
        assertEquals(listOf("d", "a", "c"), PlayerPageViewModel.moreChannels(all, playing).map { it.id })
    }

    // ---- end of the video -------------------------------------------------------------------

    @Test
    fun theEndCardCountsDownToTheNextEpisodeOrWaits() {
        var card by mutableStateOf(EndCard(UpNext.Episode(EpisodeRef(1, 2, "Two")), secondsLeft = 5))
        val calls = mutableListOf<String>()
        compose.setContent {
            Box(Modifier.requiredSize(360.dp, 203.dp)) {
                EndCardOverlay(card, onPlayNext = { calls += "next" }, onReplay = { calls += "replay" }, onCancel = { calls += "cancel" })
            }
        }
        compose.onNodeWithText("Next episode in 5").assertIsDisplayed()
        compose.onNodeWithText("Play now").performClick()
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle { card = EndCard(null, null) }
        compose.onNodeWithText("Play now").assertDoesNotExist()
        compose.onNodeWithText("Watch again").performClick()
        compose.runOnIdle { assertEquals(listOf("next", "cancel", "replay"), calls) }
    }

    @Test
    fun theSleepTimerSaysHowLongIsLeft() {
        assertNull(SleepTimer.label(SleepTimer.Off, 0))
        assertEquals("End of video", SleepTimer.label(SleepTimer.EndOfVideo, 0))
        assertEquals("15 min left", SleepTimer.label(SleepTimer.At(900_000), 0))
        assertEquals("1 min left", SleepTimer.label(SleepTimer.At(900_000), 899_000))
        assertEquals("0 min left", SleepTimer.label(SleepTimer.At(900_000), 950_000))
    }

    // ---- touch ------------------------------------------------------------------------------

    @Test
    fun swipingSidewaysScrubsAndStaysInsideTheVideo() {
        assertTrue(VideoGestures.isScrub(dx = 60f, dy = 5f, touchSlop = 16f))
        assertFalse(VideoGestures.isScrub(dx = 60f, dy = 55f, touchSlop = 16f))
        assertEquals(90_000L, VideoGestures.scrubTarget(60_000, dxPx = 250f, widthPx = 1_000, durationMs = 600_000))
        assertEquals(0L, VideoGestures.scrubTarget(10_000, dxPx = -500f, widthPx = 1_000, durationMs = 600_000))
        assertEquals(600_000L, VideoGestures.scrubTarget(590_000, dxPx = 500f, widthPx = 1_000, durationMs = 600_000))
    }

    @Test
    fun onlyAClearSwipeUpOpensFullScreen() {
        assertTrue(VideoGestures.isSwipeUp(dx = 10f, dy = -200f, heightPx = 600))
        assertFalse(VideoGestures.isSwipeUp(dx = 10f, dy = -100f, heightPx = 600))
        assertFalse(VideoGestures.isSwipeUp(dx = 10f, dy = 200f, heightPx = 600))
    }

    @Test
    fun menuLabelsReadLikeWords() {
        assertEquals("Normal", speedLabel(1f))
        assertEquals("1.25x", speedLabel(1.25f))
        assertEquals("2x", speedLabel(2f))
        assertEquals("In sync", offsetLabel(0))
        assertEquals("0.5 s later", offsetLabel(500))
        assertEquals("1.5 s earlier", offsetLabel(-1_500))
    }

    // ---- what is opened -----------------------------------------------------------------------

    private val episodes = listOf(EpisodeRef(1, 1), EpisodeRef(1, 2), EpisodeRef(2, 1))

    @Test
    fun aSeriesPickedBelowTheVideoStartsWhereItWasLeft() {
        val series = movie.copy(series = true, episodes = episodes)
        assertEquals(EpisodeRef(1, 1), series.startingEpisode(null, finished = false))
        assertEquals(EpisodeRef(1, 2), series.startingEpisode(EpisodeRef(1, 2), finished = false))
        assertEquals(EpisodeRef(2, 1), series.startingEpisode(EpisodeRef(1, 2), finished = true))
        assertEquals(EpisodeRef(1, 1), series.startingEpisode(EpisodeRef(2, 1), finished = true)) // all watched
        assertEquals(EpisodeRef(1, 1), movie.copy(series = true).startingEpisode(null, finished = false)) // list unknown
    }

    @Test
    fun theKeyChangesWithTheVideoButNotWithItsQuality() {
        assertEquals(movie.key, movie.copy(streamHandle = "720p", siblingIds = listOf("9")).key)
        assertNotEquals(movie.key, movie.copy(id = "2").key)
        assertNotEquals(movie.copy(season = 1, episode = 1).key, movie.copy(season = 1, episode = 2).key)
    }

    @Test
    fun anotherEpisodeOfADownloadedShowIsStreamed() {
        val file = movie.copy(kind = PlaybackRequest.Kind.LOCAL, series = true, localUri = "/x.mp4", localSubtitle = "/x.srt")
        val online = file.streaming()
        assertEquals(PlaybackRequest.Kind.TITLE, online.kind)
        assertNull(online.localUri)
        assertNull(online.localSubtitle)
        assertSame(movie, movie.streaming())
    }
}
