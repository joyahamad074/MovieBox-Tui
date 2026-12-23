package io.github.movieboxtui.data.repo

import io.github.movieboxtui.core.ffi.HomeSection
import io.github.movieboxtui.core.ffi.HomeSectionKind
import io.github.movieboxtui.core.ffi.MediaCard
import io.github.movieboxtui.core.ffi.MediaDetailsInfo
import io.github.movieboxtui.core.ffi.MediaKind
import kotlin.math.abs

/**
 * Picks titles like the one being watched. No provider offers recommendations, so this ranks
 * what the app can already see: the home feed (whose cards carry genres and ratings) and a
 * search for the rest of the same series of films. Pure logic, so it can be tested.
 *
 * A title only counts as related when something ties it to the current one: the same franchise,
 * or at least one shared genre. Everything else can only fill the separate "popular" list.
 */
object SimilarTitles {
    const val MAX_RELATED = 18
    const val MAX_POPULAR = 12

    /** With fewer related titles than this, popular ones are offered as well. */
    const val ENOUGH_RELATED = 9

    data class Seed(
        val id: String,
        val title: String,
        val kind: MediaKind,
        val year: String? = null,
        val genres: List<String> = emptyList(),
        val siblingIds: List<String> = emptyList(),
    ) {
        companion object {
            fun of(details: MediaDetailsInfo) =
                Seed(details.id, details.title, details.kind, details.year, details.genres, details.siblingIds)
        }
    }

    data class Result(val related: List<MediaCard> = emptyList(), val popular: List<MediaCard> = emptyList()) {
        val isEmpty get() = related.isEmpty() && popular.isEmpty()
    }

    fun rank(seed: Seed, home: List<HomeSection>, franchise: List<MediaCard>): Result {
        // Announced titles can't be played yet.
        val feed = home.filter { it.kind != HomeSectionKind.UPCOMING }.flatMap { it.items }
        val base = franchiseOf(seed.title)
        val genres = seed.genres.flatMap(::genresOf).toSet()
        val excluded = seed.siblingIds.toSet() + seed.id
        val ownKey = normalize(seed.title)
        val seen = mutableSetOf<String>()
        // Feed cards first: they carry the genre and rating that search results lack.
        val candidates = (feed + franchise).filter { card ->
            card.id !in excluded && !isSameTitle(card, seed, ownKey) && seen.add("${normalize(card.title)}|${card.kind}")
        }
        val related = candidates
            .mapNotNull { card -> relation(card, base, genres)?.let { card to it + closeness(card, seed) } }
            .sortedByDescending { it.second }
            .take(MAX_RELATED)
            .map { it.first }
        val popular = if (related.size >= ENOUGH_RELATED) {
            emptyList()
        } else {
            val feedKeys = feed.mapTo(mutableSetOf()) { it.provider to it.id }
            val picked = related.mapTo(mutableSetOf()) { it.provider to it.id }
            candidates
                .filter { (it.provider to it.id) in feedKeys && (it.provider to it.id) !in picked }
                .sortedByDescending { it.kind == seed.kind } // stable: keeps the feed's own order
                .take(MAX_POPULAR)
        }
        return Result(related, popular)
    }

    /** What to search for to find the other films or shows of the same series; null when pointless. */
    fun franchiseQuery(title: String): String? = franchiseOf(title).takeIf { it.length >= 3 }

    private fun relation(card: MediaCard, base: String, genres: Set<String>): Double? {
        val sameFranchise = base.isNotEmpty() && isFranchise(card.title, base)
        val own = card.genre?.let(::genresOf).orEmpty()
        val shared = own.count { it in genres }
        if (!sameFranchise && shared == 0) return null
        // Shared genres count relative to both lists, so "Action, Comedy" is closer to
        // "Action, Comedy" than a title tagged with everything.
        val overlap = if (shared == 0) 0.0 else shared.toDouble() / (own + genres).size
        return (if (sameFranchise) 10.0 else 0.0) + 4.0 * overlap + 0.5 * shared.coerceAtMost(3)
    }

    private fun closeness(card: MediaCard, seed: Seed): Double {
        var score = if (card.kind == seed.kind) 1.5 else 0.0
        val a = yearOf(card.year)
        val b = yearOf(seed.year)
        if (a != null && b != null) score += (1.5 - abs(a - b) / 6.0).coerceAtLeast(0.0)
        card.rating?.trim()?.toDoubleOrNull()?.let { score += ((it - 5.0) / 5.0).coerceIn(0.0, 1.0) }
        return score
    }

    /** The same film under another id, such as a dub: "Title [Hindi]". */
    private fun isSameTitle(card: MediaCard, seed: Seed, ownKey: String): Boolean {
        if (card.kind != seed.kind || normalize(card.title) != ownKey) return false
        val a = yearOf(card.year)
        val b = yearOf(seed.year)
        return a == null || b == null || abs(a - b) <= 1
    }

    private fun isFranchise(title: String, base: String): Boolean {
        if (franchiseOf(title) == base) return true
        // One-word names ("Mission", "Taken") are too common to match on a shared first word.
        return ' ' in base && normalize(title).startsWith("$base ")
    }

    /** "John Wick: Chapter 4" and "John Wick 2" → "john wick"; "The Avengers" → "avengers". */
    internal fun franchiseOf(title: String): String {
        val clean = title.replace(BRACKETS, " ")
        val head = clean.split(": ", " - ", " – ", " — ").first().ifBlank { clean }
        val words = normalize(head).split(' ').filter { it.isNotEmpty() }.toMutableList()
        if (words.size > 1 && words.first() in ARTICLES) words.removeAt(0)
        while (words.size > 1 && (words.last() in SEQUEL_WORDS || words.last().all(Char::isDigit))) words.removeAt(words.lastIndex)
        return words.joinToString(" ")
    }

    internal fun normalize(title: String): String =
        title.replace(BRACKETS, " ").lowercase().replace(APOSTROPHES, "").replace(NOT_WORD, " ").trim()

    internal fun genresOf(text: String): Set<String> =
        text.lowercase().split(',', '/', '|', '·').mapNotNullTo(mutableSetOf()) { raw ->
            val name = raw.trim()
            when (name) {
                "" -> null
                "science fiction", "sci fi", "scifi" -> "sci-fi"
                "animated", "anime" -> "animation"
                "romantic" -> "romance"
                else -> name
            }
        }

    private fun yearOf(text: String?): Int? = text?.let { YEAR.find(it)?.value?.toIntOrNull() }

    private val YEAR = Regex("""(19|20)\d{2}""")
    private val BRACKETS = Regex("""\[[^\]]*]|\([^)]*\)""")
    private val APOSTROPHES = Regex("['’]")
    private val NOT_WORD = Regex("""[^\p{L}\p{M}\p{N}]+""")
    private val ARTICLES = setOf("the", "a", "an")
    private val SEQUEL_WORDS = setOf("part", "chapter", "volume", "vol", "season", "episode", "ii", "iii", "iv", "vi", "vii", "viii", "ix")
}
