package io.github.movieboxtui.data

import io.github.movieboxtui.core.ffi.HomeSection
import io.github.movieboxtui.core.ffi.HomeSectionKind
import io.github.movieboxtui.core.ffi.MediaCard
import io.github.movieboxtui.core.ffi.MediaKind
import io.github.movieboxtui.core.ffi.ProviderId
import io.github.movieboxtui.data.repo.SimilarTitles
import io.github.movieboxtui.data.repo.SimilarTitles.Seed
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SimilarTitlesTest {
    private fun card(title: String, genre: String? = null, kind: MediaKind = MediaKind.MOVIE, year: String? = null, rating: String? = null, id: String = title) =
        MediaCard(
            provider = ProviderId.MOVIE_BOX, id = id, title = title, kind = kind, year = year, posterUrl = null,
            backdropUrl = null, seasonCount = null, genre = genre, rating = rating,
        )

    private fun row(vararg cards: MediaCard, kind: HomeSectionKind = HomeSectionKind.ROW) = HomeSection("Row", null, kind, cards.toList())

    private val wick = Seed("w4", "John Wick: Chapter 4", MediaKind.MOVIE, "2023", listOf("Action", "Thriller"), listOf("w4-hi"))

    private fun titles(cards: List<MediaCard>) = cards.map { it.title }

    @Test
    fun theSameFranchiseComesFirstThenTheClosestGenres() {
        val result = SimilarTitles.rank(
            wick,
            listOf(
                row(
                    card("Paddington", "Family, Comedy", year = "2023"),
                    card("Nobody", "Action, Thriller", year = "2021", rating = "7.4"),
                    card("Everything Film", "Action, Comedy, Drama, Family, Romance", year = "2023"),
                ),
            ),
            franchise = listOf(card("John Wick", year = "2014"), card("John Wick: Chapter 2", year = "2017")),
        )
        assertEquals(setOf("John Wick", "John Wick: Chapter 2"), titles(result.related).take(2).toSet())
        assertEquals(listOf("Nobody", "Everything Film"), titles(result.related).drop(2))
        // Nothing ties Paddington to John Wick, so it is only offered as popular.
        assertEquals(listOf("Paddington"), titles(result.popular))
    }

    @Test
    fun theTitleItselfItsDubsAndUnreleasedTitlesAreLeftOut() {
        val result = SimilarTitles.rank(
            wick,
            listOf(
                row(card("John Wick: Chapter 4", "Action", id = "w4"), card("John Wick: Chapter 4 [Hindi]", "Action", year = "2023", id = "other"), card("Dub", "Action", id = "w4-hi")),
                row(card("Ballerina 2", "Action"), kind = HomeSectionKind.UPCOMING),
                row(card("Nobody", "Action")),
            ),
            franchise = emptyList(),
        )
        assertEquals(listOf("Nobody"), titles(result.related))
        assertTrue(result.popular.isEmpty())
    }

    @Test
    fun aRemakeWithTheSameNameIsNotTheSameTitle() {
        val result = SimilarTitles.rank(Seed("1", "Dune", MediaKind.MOVIE, "2021"), emptyList(), listOf(card("Dune", year = "1984", id = "2")))
        assertEquals(listOf("Dune"), titles(result.related))
    }

    @Test
    fun repeatedCardsShowOnceAndEnoughRelatedTitlesNeedNoFiller() {
        val action = (1..30).map { card("Film number$it", "Action") }
        val result = SimilarTitles.rank(wick, listOf(row(*action.toTypedArray()), row(*action.toTypedArray()), row(card("Cartoon", "Family"))), emptyList())
        assertEquals(SimilarTitles.MAX_RELATED, result.related.size)
        assertEquals(result.related.size, result.related.distinct().size)
        assertTrue(result.popular.isEmpty())
    }

    @Test
    fun popularTitlesOfTheSameKindComeFirst() {
        val result = SimilarTitles.rank(
            Seed("s", "Unknown Show", MediaKind.SERIES),
            listOf(row(card("Movie A"), card("Show A", kind = MediaKind.SERIES), card("Movie B"), card("Show B", kind = MediaKind.SERIES))),
            emptyList(),
        )
        assertTrue(result.related.isEmpty())
        assertEquals(listOf("Show A", "Show B", "Movie A", "Movie B"), titles(result.popular))
        assertFalse(result.isEmpty)
    }

    @Test
    fun oneWordNamesDoNotPullInUnrelatedTitles() {
        val seed = Seed("m", "Mission: Impossible - Fallout", MediaKind.MOVIE, "2018")
        val result = SimilarTitles.rank(seed, emptyList(), listOf(card("Mission Mangal"), card("Mission: Impossible")))
        assertEquals(listOf("Mission: Impossible"), titles(result.related))
    }

    @Test
    fun franchiseQueriesDropSequelNumbersAndSubtitles() {
        assertEquals("john wick", SimilarTitles.franchiseQuery("John Wick: Chapter 4"))
        assertEquals("avengers", SimilarTitles.franchiseQuery("The Avengers"))
        assertEquals("spider man", SimilarTitles.franchiseQuery("Spider-Man: No Way Home"))
        assertEquals("blade runner", SimilarTitles.franchiseQuery("Blade Runner 2049 [Hindi]"))
        assertEquals("1917", SimilarTitles.franchiseQuery("1917"))
        assertEquals("পথের পাঁচালী", SimilarTitles.franchiseQuery("পথের পাঁচালী"))
        assertNull(SimilarTitles.franchiseQuery("It"))
    }
}
