package com.ashraf.novelstudio

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Browse feed data layer: popular/latest books from every installed,
 * switched-on source of one kind, with no search text.
 *
 * This file is deliberately UI-free. The cover-grid layout only needs:
 *
 *   BrowseFeedLoader.load(ctx, kind, latest) { sections -> render(sections) }
 *
 * `sections` is one [BrowseSection] per source, in installed order.
 * The listener is called immediately with the starting state (cached
 * books where available, LOADING elsewhere), then again after each
 * source answers, so the grid fills in source by source and the loading
 * state is always visible per source. No animation is involved: a
 * section is LOADING, READY, EMPTY or ERROR, with plain text to show.
 *
 * Results are cached on the phone for [BrowseFeedLoader.CACHE_MS], so
 * reopening Extensions shows books instantly; pass force = true for a
 * manual refresh. A source that does not offer the feed (blank list URL
 * in the source contract) still gets a section, marked EMPTY with an
 * honest note, never fake books.
 */

enum class BrowseStatus { LOADING, READY, EMPTY, ERROR }

data class BrowseSection(
    val source: SourceDef,
    /** False = Popular list, true = Latest list. */
    val latest: Boolean,
    val status: BrowseStatus,
    val books: List<SourceBook> = emptyList(),
    /** Plain-English line for EMPTY/ERROR sections; "" otherwise. */
    val message: String = "",
    /** True while [books] come from the on-phone cache, refresh pending. */
    val fromCache: Boolean = false,
    val updatedAt: Long = 0L
) {
    /** Header line for the grid, e.g. "MANGADEX · POPULAR · LOADING…". */
    fun headerText(): String {
        val feedLabel = if (latest) "LATEST" else "POPULAR"
        val state = when (status) {
            BrowseStatus.LOADING -> if (books.isEmpty()) "LOADING…" else "LOADING… · ${books.size} BOOKS"
            BrowseStatus.READY -> "${books.size} BOOK${if (books.size == 1) "" else "S"}"
            BrowseStatus.EMPTY -> "NO BOOKS"
            BrowseStatus.ERROR -> "FAILED"
        }
        return "${source.name.uppercase()} · $feedLabel · $state"
    }
}

object BrowseFeedLoader {

    /** How long a cached feed page is shown without refetching. */
    const val CACHE_MS = 30L * 60L * 1000L

    private fun cacheKey(sourceId: String, latest: Boolean) =
        "extBrowseCache:$sourceId:${if (latest) "LATEST" else "POPULAR"}"

    private fun feedUrl(source: SourceDef, latest: Boolean) =
        if (latest) source.latestUrl else source.popularUrl

    private fun readCache(ctx: Context, source: SourceDef, latest: Boolean): BrowseSection? {
        return try {
            val raw = Prefs.get(ctx, cacheKey(source.id, latest), "")
            if (raw.isBlank()) return null
            val o = JSONObject(raw)
            val updatedAt = o.optLong("updatedAt")
            val arr = o.optJSONArray("books") ?: return null
            val books = ArrayList<SourceBook>()
            for (i in 0 until arr.length()) {
                val b = arr.optJSONObject(i) ?: continue
                val title = b.optString("title").trim()
                val url = b.optString("url").trim()
                if (title.isEmpty() || !url.startsWith("http")) continue
                books.add(
                    SourceBook(
                        source.id, source.kind, title, url,
                        b.optString("cover").trim(), b.optString("author").trim()
                    )
                )
            }
            if (books.isEmpty()) null else BrowseSection(
                source, latest, BrowseStatus.READY, books,
                fromCache = true, updatedAt = updatedAt
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun writeCache(ctx: Context, section: BrowseSection) {
        try {
            val arr = JSONArray()
            section.books.forEach { b ->
                arr.put(JSONObject().apply {
                    put("title", b.title); put("url", b.url); put("cover", b.cover)
                    put("author", b.author)
                })
            }
            val o = JSONObject().apply {
                put("updatedAt", section.updatedAt)
                put("books", arr)
            }
            Prefs.put(ctx, cacheKey(section.source.id, section.latest), o.toString())
        } catch (_: Exception) {
        }
    }

    /**
     * Load one feed for every installed, switched-on source of [kind].
     * [onUpdate] receives a fresh snapshot list on the main thread each
     * time any section changes. Sources are fetched through the shared
     * SourceEngine queue, so a browse load never fights a search.
     */
    fun load(
        ctx: Context,
        kind: SourceKind,
        latest: Boolean,
        force: Boolean = false,
        onUpdate: (List<BrowseSection>) -> Unit
    ) {
        val sources = SourceStore.all(ctx).filter { it.kind == kind && it.enabled }
        val sections = ArrayList<BrowseSection>()
        val toFetch = ArrayList<Int>()
        val feedName = if (latest) "latest" else "popular"

        sources.forEachIndexed { index, source ->
            when {
                feedUrl(source, latest).isBlank() -> sections.add(
                    BrowseSection(
                        source, latest, BrowseStatus.EMPTY,
                        message = "${source.name} has no $feedName list. Use search for this source."
                    )
                )
                else -> {
                    val cached = if (force) null else readCache(ctx, source, latest)
                    val fresh = cached != null &&
                        System.currentTimeMillis() - cached.updatedAt < CACHE_MS
                    when {
                        cached != null && fresh -> sections.add(cached.copy(fromCache = false))
                        cached != null -> {
                            // Show cached books at once, refresh behind them.
                            sections.add(cached.copy(status = BrowseStatus.LOADING))
                            toFetch.add(index)
                        }
                        else -> {
                            sections.add(BrowseSection(source, latest, BrowseStatus.LOADING))
                            toFetch.add(index)
                        }
                    }
                }
            }
        }
        onUpdate(ArrayList(sections))

        toFetch.forEach { index ->
            val source = sources[index]
            SourceEngine.browse(ctx, source, latest) { books, error ->
                val previous = sections[index]
                sections[index] = when {
                    error != null && previous.books.isNotEmpty() ->
                        // Keep the cached books; say the refresh failed.
                        previous.copy(
                            status = BrowseStatus.READY,
                            message = "Could not refresh: $error",
                            fromCache = true
                        )
                    error != null -> BrowseSection(
                        source, latest, BrowseStatus.ERROR,
                        message = "Could not load $feedName books from ${source.name}: $error"
                    )
                    books.isEmpty() -> BrowseSection(
                        source, latest, BrowseStatus.EMPTY,
                        message = "No $feedName books came back from ${source.name}."
                    )
                    else -> BrowseSection(
                        source, latest, BrowseStatus.READY, books,
                        updatedAt = System.currentTimeMillis()
                    ).also { writeCache(ctx, it) }
                }
                onUpdate(ArrayList(sections))
            }
        }
    }
}
