package io.github.movieboxtui.data.repo

import io.github.movieboxtui.core.ffi.MediaCard
import io.github.movieboxtui.core.ffi.MediaDetailsInfo
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull

/** Collects the titles that [SimilarTitles] ranks. */
class SimilarRepository(private val catalog: CatalogRepository) {
    /**
     * Titles like [details]. Fails only when neither the home feed nor the search answered, so
     * one slow or broken source never hides what the other found.
     */
    suspend fun forTitle(details: MediaDetailsInfo): SimilarTitles.Result = coroutineScope {
        val query = SimilarTitles.franchiseQuery(details.title)
        val franchise = async {
            if (query == null) {
                Result.success(emptyList<MediaCard>())
            } else {
                attempt { withTimeoutOrNull(SEARCH_TIMEOUT_MS) { catalog.search(details.provider, query) }.orEmpty() }
            }
        }
        val home = attempt { catalog.home(false) }
        val found = franchise.await()
        if (home.isFailure && found.getOrDefault(emptyList()).isEmpty()) home.getOrThrow()
        SimilarTitles.rank(
            SimilarTitles.Seed.of(details),
            home.getOrDefault(emptyList()),
            found.getOrDefault(emptyList()),
        )
    }

    private companion object {
        const val SEARCH_TIMEOUT_MS = 8_000L
    }
}
