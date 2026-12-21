package com.ashraf.novelstudio

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import kotlin.math.floor

/** Cover thumbnails for library/browse/search: memory cache, fetched off the main thread. */
object CoverLoader {
    private val mem = LruCache<String, Bitmap>(120)
    private val pool = Executors.newFixedThreadPool(3)
    private val ui = Handler(Looper.getMainLooper())
    private val failed = HashSet<String>()

    fun load(url: String, cb: (Bitmap?) -> Unit) {
        if (!url.startsWith("http")) { cb(null); return }
        mem.get(url)?.let { cb(it); return }
        if (url in failed) { cb(null); return }
        pool.execute {
            val bmp = try {
                val c = URL(url).openConnection() as HttpURLConnection
                c.connectTimeout = 8000
                c.readTimeout = 8000
                c.instanceFollowRedirects = true
                c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14; Mobile)")
                if (c.responseCode != 200) { c.disconnect(); null } else {
                    val bytes = c.inputStream.use { it.readBytes() }
                    c.disconnect()
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                }
            } catch (_: Exception) { null }
            ui.post {
                if (bmp != null) mem.put(url, bmp) else failed.add(url)
                cb(bmp)
            }
        }
    }
}

/**
 * Extensions home. Opens on Browse: the Popular list of every installed and
 * enabled source for the current kind, as a cover grid, no search needed.
 * Sections are Browse | Updates | Library | Extensions (underline tabs);
 * Novel | Webtoon is a small segmented switch in the app bar; search expands
 * from its icon and only searches the enabled extension sources (never
 * Google); the Extensions | Workspace bar is pinned at the bottom. This is
 * the only screen without the reading dock; opening a chapter brings the
 * dock back (see MainActivity.openExtChapter).
 *
 * No animation anywhere: loading is a static placeholder plus plain text,
 * and every state change is applied immediately.
 *
 * Section layout follows Mihon's library/updates/extensions structure
 * (Apache-2.0); the code here is original.
 */
class ExtensionsView(private val ctx: Context) : FrameLayout(ctx) {

    var onWorkspace: () -> Unit = {}
    var onMenu: () -> Unit = {}
    var onOpenChapter: (SourceDef, SourceBook, List<SourceChapter>, Int) -> Unit = { _, _, _, _ -> }

    private enum class Section { BROWSE, UPDATES, LIBRARY, EXTENSIONS, SEARCH, DETAIL }

    private val mp = ViewGroup.LayoutParams.MATCH_PARENT
    private val wc = ViewGroup.LayoutParams.WRAP_CONTENT
    private val bold: Typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    private val medium: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val regular: Typeface = Typeface.create("sans-serif", Typeface.NORMAL)

    /** Accent at 18% for the ON toggle and Add to Library; never a big blue fill. */
    private val accentTint = 0x2E8AB4F8

    private var kind = SourceKind.NOVEL
    private var section = Section.BROWSE
    private var detailBook: SourceBook? = null
    private var detailChapters: List<SourceChapter> = emptyList()
    private var detailLoading = false
    private var detailError = ""
    private var detailReturnSection = Section.BROWSE
    private var latestFirst = true
    private var searchToken = 0
    private var checkingUpdates = false
    private var detailDownloaded: Set<String> = emptySet()
    private var downloading = false
    private var downloadProgress = ""
    private var autoCheckDone = false

    // Browse feed state. Results are cached per kind + feed + source so
    // switching sections (or coming back from Workspace) does not refetch:
    // a good list is reused for 30 minutes, a failure or an empty list for
    // 2 minutes (an empty "success" usually means the list page changed
    // under the harvester; then it retries on its own, and Refresh / Try
    // again always refetch now). A good list is also kept on disk (same
    // Prefs key and JSON shape BrowseFeedLoader uses, so the two caches
    // are interchangeable): reopening the app shows the saved books at
    // once, a list older than 30 minutes refreshes behind the books on
    // screen (stale-while-revalidate), and a failed or empty refresh
    // keeps the saved books with a plain note instead of blanking the
    // section. Refresh never clears the books on screen either.
    private var browseLatest = false
    private data class BrowseEntry(val books: List<SourceBook>, val error: String?, val at: Long)
    private val browseCache = HashMap<String, BrowseEntry>()
    private val browseLoading = HashSet<String>()
    private val browseGeneration = HashMap<String, Int>()
    // Keys Refresh / Try again asked to refetch even though the cached
    // entry is still fresh; cleared when the fetch starts.
    private val browseForceFetch = HashSet<String>()
    // Sources whose full grid is showing (See all); the rest show the
    // first 6 books. Keyed by kind + feed + source, session only.
    private val browseExpanded = HashSet<String>()

    // Search state, kept so Back from a book page can redraw the results
    // without searching again.
    private class SearchSection(val source: SourceDef) {
        var books: List<SourceBook> = emptyList()
        var error: String? = null
        var done = false
    }
    private var searchQuery = ""
    private var searchSections: List<SearchSection> = emptyList()
    // True only while the expanded search bar is up in the current section.
    private var searchExpanded = false
    private var searchReturnSection = Section.BROWSE
    // The expanded bar is hidden while a book page opened from it is up;
    // this remembers to bring it back when Back leaves that book page.
    // Keeping it separate from searchExpanded is what stops the first
    // system Back on the book page from collapsing an invisible bar.
    // Invariant: only true while section == DETAIL.
    private var searchSuspendedByDetail = false
    // Where a book page that was opened from search results falls back to
    // once those results are replaced by a newer search (see submitSearch).
    private var detailReturnFallback = Section.BROWSE

    private val content = LinearLayout(ctx)
    private val scroll = ScrollView(ctx)
    private val searchInput = EditText(ctx)
    private val kindNovelBtn = TextView(ctx)
    private val kindWebtoonBtn = TextView(ctx)
    private val feedPopularBtn = TextView(ctx)
    private val feedLatestBtn = TextView(ctx)
    private lateinit var normalBar: View
    private lateinit var expandedSearchBar: View
    private val browseBar: View = makeBrowseBar()
    private lateinit var clearSearchBtn: View
    private var downloadStatusTv: TextView? = null

    private class TabViews(val label: TextView, val badge: TextView, val underline: View)
    private val sectionTabs = HashMap<Section, TabViews>()

    init {
        kind = storedKind()
        isClickable = true
        setBackgroundColor(UiTheme.bg)
        val root = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        root.addView(appBar(), LinearLayout.LayoutParams(mp, ctx.dpi(52)))
        root.addView(sectionTabBar(), LinearLayout.LayoutParams(mp, ctx.dpi(44)))
        root.addView(browseBar, LinearLayout.LayoutParams(mp, ctx.dpi(44)))
        content.orientation = LinearLayout.VERTICAL
        scroll.isVerticalScrollBarEnabled = false
        scroll.overScrollMode = OVER_SCROLL_NEVER
        scroll.addView(content, ViewGroup.LayoutParams(mp, wc))
        root.addView(scroll, LinearLayout.LayoutParams(mp, 0, 1f))
        root.addView(bottomBar(), LinearLayout.LayoutParams(mp, ctx.dpi(52)))
        addView(root, FrameLayout.LayoutParams(mp, mp))
        refreshKindTabs()
        refreshFeedTabs()
        refreshSectionTabs()
        browseBar.visibility = View.VISIBLE
    }

    private fun storedKind(): SourceKind =
        if (ctx.getSharedPreferences("extensions_ui", Context.MODE_PRIVATE)
                .getString("kind", null) == SourceKind.WEBTOON.name
        ) SourceKind.WEBTOON else SourceKind.NOVEL

    private fun storeKind() {
        ctx.getSharedPreferences("extensions_ui", Context.MODE_PRIVATE)
            .edit().putString("kind", kind.name).apply()
    }

    // ---------------------------------------------------------------- chrome

    /** App bar (52dp): Novel | Webtoon segmented, search icon, menu. */
    private fun appBar(): View {
        val track = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            background = Glass.solid(ctx, UiTheme.surface, 8, UiTheme.strokeSoft)
            setPadding(ctx.dpi(2), ctx.dpi(2), ctx.dpi(2), ctx.dpi(2))
            addView(kindNovelBtn, LinearLayout.LayoutParams(0, mp, 1f))
            addView(kindWebtoonBtn, LinearLayout.LayoutParams(0, mp, 1f))
        }
        // 168x32 visual switch inside a 44dp-tall touch area.
        val segmented = FrameLayout(ctx).apply {
            addView(track, FrameLayout.LayoutParams(ctx.dpi(168), ctx.dpi(32), Gravity.CENTER_VERTICAL))
        }
        normalBar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.dpi(16), ctx.dpi(4), ctx.dpi(8), ctx.dpi(4))
            addView(segmented, LinearLayout.LayoutParams(ctx.dpi(168), ctx.dpi(44)))
            addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
            addView(ctx.iconButton(Ic.SEARCH, "Search in extensions", 22, 44, UiTheme.iconIdle) {
                expandSearch()
            })
            addView(ctx.iconButton(Ic.DOTS, "Menu", 22, 44, UiTheme.iconIdle) { onMenu() })
        }
        expandedSearchBar = expandedSearchBar()
        expandedSearchBar.visibility = View.GONE
        return FrameLayout(ctx).apply {
            addView(normalBar, FrameLayout.LayoutParams(mp, mp))
            addView(expandedSearchBar, FrameLayout.LayoutParams(mp, mp))
        }
    }

    private fun segmentButton(btn: TextView, label: String, selected: Boolean, textSizeSp: Float, onClick: () -> Unit) {
        btn.apply {
            text = label
            textSize = textSizeSp
            typeface = if (selected) medium else regular
            gravity = Gravity.CENTER
            setTextColor(if (selected) UiTheme.text else UiTheme.dim)
            background = Glass.ripple(
                ctx,
                if (selected) Glass.solid(ctx, UiTheme.surfaceHigh, 6)
                else Glass.solid(ctx, 0, 6),
                6
            )
            isClickable = true
            setOnClickListener { onClick() }
        }
    }

    private fun refreshKindTabs() {
        segmentButton(kindNovelBtn, "Novel", kind == SourceKind.NOVEL, 14f) { setKind(SourceKind.NOVEL) }
        segmentButton(kindWebtoonBtn, "Webtoon", kind == SourceKind.WEBTOON, 14f) { setKind(SourceKind.WEBTOON) }
    }

    private fun setKind(newKind: SourceKind) {
        if (kind == newKind && section != Section.DETAIL && section != Section.SEARCH) return
        kind = newKind
        storeKind()
        if (section == Section.DETAIL || section == Section.SEARCH) {
            collapseSearch()
            searchSuspendedByDetail = false
            section = Section.LIBRARY
        }
        refreshKindTabs()
        render()
    }

    /** Expanded search (52dp): back, field with clear, submit icon. */
    private fun expandedSearchBar(): View {
        searchInput.apply {
            hint = "Search in extensions"
            setHintTextColor(UiTheme.faint)
            setTextColor(UiTheme.text)
            textSize = 15f
            background = null
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setPadding(0, 0, 0, 0)
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEARCH) { submitSearch(); true } else false
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    clearSearchBtn.visibility = if (s.isNullOrEmpty()) View.GONE else View.VISIBLE
                }
            })
        }
        clearSearchBtn = ctx.iconButton(Ic.CLOSE, "Clear search", 18, 36, UiTheme.dim) {
            searchInput.setText("")
            searchInput.requestFocus()
        }
        clearSearchBtn.visibility = View.GONE
        val field = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = Glass.solid(ctx, UiTheme.surface, 8, UiTheme.strokeSoft)
            setPadding(ctx.dpi(12), 0, ctx.dpi(2), 0)
            addView(searchInput, LinearLayout.LayoutParams(0, mp, 1f))
            addView(clearSearchBtn, LinearLayout.LayoutParams(ctx.dpi(36), ctx.dpi(36)))
        }
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.dpi(8), ctx.dpi(4), ctx.dpi(8), ctx.dpi(4))
            addView(ctx.iconButton(Ic.BACK, "Back", 22, 44, UiTheme.iconIdle) { backFromSearch() })
            addView(field, LinearLayout.LayoutParams(0, ctx.dpi(40), 1f).also {
                it.marginStart = ctx.dpi(4); it.marginEnd = ctx.dpi(4)
            })
            addView(ctx.iconButton(Ic.SEARCH, "Search", 22, 44, UiTheme.accent) { submitSearch() })
        }
    }

    private fun expandSearch() {
        if (section == Section.DETAIL && searchReturnSection != Section.DETAIL) {
            // Remember where the search underneath this book page started,
            // before searchReturnSection is pointed at the book page.
            // (Re-expanding after a collapse keeps the first value.)
            detailReturnFallback = searchReturnSection
        }
        if (section != Section.SEARCH) searchReturnSection = section
        searchExpanded = true
        normalBar.visibility = View.GONE
        expandedSearchBar.visibility = View.VISIBLE
        searchInput.requestFocus()
        searchInput.setSelection(searchInput.text.length)
        val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.showSoftInput(searchInput, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun collapseSearch() {
        searchExpanded = false
        hideKeyboard()
        showExpandedBar(false)
    }

    private fun showExpandedBar(show: Boolean) {
        normalBar.visibility = if (show) View.GONE else View.VISIBLE
        expandedSearchBar.visibility = if (show) View.VISIBLE else View.GONE
    }

    /** A plain section to fall back to; never SEARCH or DETAIL themselves. */
    private fun fallbackSection(section: Section): Section =
        if (section == Section.SEARCH || section == Section.DETAIL) Section.BROWSE else section

    /** Back arrow in the expanded search bar: return to where search started. */
    private fun backFromSearch() {
        if (section == Section.SEARCH) {
            collapseSearch()
            section = searchReturnSection
            render()
        } else {
            collapseSearch()
        }
    }

    /** Section tabs (44dp): Browse | Updates | Library | Extensions, underline only. */
    private fun sectionTabBar(): View {
        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        listOf(
            Section.BROWSE to "Browse",
            Section.UPDATES to "Updates",
            Section.LIBRARY to "Library",
            Section.EXTENSIONS to "Extensions"
        ).forEach { (sec, label) ->
            val labelTv = TextView(ctx).apply {
                text = label
                textSize = 14f
                gravity = Gravity.CENTER
                includeFontPadding = false
            }
            val badge = TextView(ctx).apply {
                textSize = 10f
                typeface = bold
                setTextColor(UiTheme.onAccent)
                gravity = Gravity.CENTER
                includeFontPadding = false
                setPadding(ctx.dpi(5), 0, ctx.dpi(5), 0)
                minWidth = ctx.dpi(16)
                background = Glass.accent(ctx, 4)
                visibility = View.GONE
            }
            val group = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                addView(labelTv, LinearLayout.LayoutParams(wc, wc))
                addView(badge, LinearLayout.LayoutParams(wc, ctx.dpi(16)).also { it.marginStart = ctx.dpi(4) })
            }
            val underline = View(ctx).apply {
                setBackgroundColor(UiTheme.accent)
                visibility = View.GONE
            }
            val cell = FrameLayout(ctx).apply {
                isClickable = true
                background = Glass.ripple(ctx, null, 8)
                contentDescription = label
                addView(group, FrameLayout.LayoutParams(wc, wc, Gravity.CENTER))
                addView(underline, FrameLayout.LayoutParams(ctx.dpi(40), ctx.dpi(2), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
                setOnClickListener {
                    if (searchExpanded) collapseSearch()
                    searchSuspendedByDetail = false
                    section = sec
                    render()
                }
            }
            sectionTabs[sec] = TabViews(labelTv, badge, underline)
            row.addView(cell, LinearLayout.LayoutParams(0, mp, 1f))
        }
        return FrameLayout(ctx).apply {
            addView(row, FrameLayout.LayoutParams(mp, mp))
            addView(hairline(), FrameLayout.LayoutParams(mp, ctx.dpi(1), Gravity.BOTTOM))
        }
    }

    private fun refreshSectionTabs() {
        val updateCount = SourceStore.library(ctx).count { it.newCount > 0 }
        sectionTabs.forEach { (sec, tab) ->
            val selected = section == sec
            tab.label.apply {
                typeface = if (selected) medium else regular
                setTextColor(if (selected) UiTheme.text else UiTheme.dim)
            }
            if (sec == Section.UPDATES && updateCount > 0) {
                tab.badge.text = if (updateCount > 99) "99+" else updateCount.toString()
                tab.badge.visibility = View.VISIBLE
            } else {
                tab.badge.visibility = View.GONE
            }
            if (selected) {
                val labelW = tab.label.paint.measureText(tab.label.text.toString())
                val badgeW = if (tab.badge.visibility == View.VISIBLE)
                    ctx.dpi(4) + maxOf(ctx.dpi(16), (tab.badge.paint.measureText(tab.badge.text.toString()) + ctx.dpi(10)).toInt())
                else 0
                tab.underline.layoutParams = FrameLayout.LayoutParams(
                    (labelW + badgeW).toInt() + ctx.dpi(8), ctx.dpi(2),
                    Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                )
                tab.underline.visibility = View.VISIBLE
            } else {
                tab.underline.visibility = View.GONE
            }
        }
    }

    /** Browse toolbar (44dp, Browse only): Popular | Latest + Refresh. */
    private fun makeBrowseBar(): View {
        val track = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            background = Glass.solid(ctx, UiTheme.surface, 8, UiTheme.strokeSoft)
            setPadding(ctx.dpi(2), ctx.dpi(2), ctx.dpi(2), ctx.dpi(2))
            addView(feedPopularBtn, LinearLayout.LayoutParams(0, mp, 1f))
            addView(feedLatestBtn, LinearLayout.LayoutParams(0, mp, 1f))
        }
        val segmented = FrameLayout(ctx).apply {
            addView(track, FrameLayout.LayoutParams(ctx.dpi(148), ctx.dpi(30), Gravity.CENTER_VERTICAL))
        }
        val refresh = TextView(ctx).apply {
            text = "Refresh"
            textSize = 14f
            typeface = bold
            setTextColor(UiTheme.accent)
            gravity = Gravity.CENTER
            setPadding(ctx.dpi(12), 0, ctx.dpi(12), 0)
            background = Glass.ripple(ctx, null, 8)
            isClickable = true
            setOnClickListener { refreshBrowse() }
        }
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.dpi(16), 0, ctx.dpi(4), 0)
            addView(segmented, LinearLayout.LayoutParams(ctx.dpi(148), ctx.dpi(44)))
            addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
            addView(refresh, LinearLayout.LayoutParams(wc, ctx.dpi(44)))
        }
        return FrameLayout(ctx).apply {
            addView(row, FrameLayout.LayoutParams(mp, mp))
            addView(hairline(), FrameLayout.LayoutParams(mp, ctx.dpi(1), Gravity.BOTTOM))
        }
    }

    private fun refreshFeedTabs() {
        segmentButton(feedPopularBtn, "Popular", !browseLatest, 13f) { setFeed(false) }
        segmentButton(feedLatestBtn, "Latest", browseLatest, 13f) { setFeed(true) }
    }

    private fun setFeed(latest: Boolean) {
        if (browseLatest == latest) return
        browseLatest = latest
        refreshFeedTabs()
        render()
    }

    /** The only bottom bar on this screen: Extensions | Workspace (52dp, icon + label). */
    private fun bottomBar(): View {
        fun item(ic: Ic, label: String, selected: Boolean, onClick: () -> Unit): View {
            val color = if (selected) UiTheme.accent else UiTheme.dim
            return LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(0, ctx.dpi(6), 0, ctx.dpi(8))
                isClickable = true
                background = Glass.ripple(ctx, null, 8)
                contentDescription = label
                addView(ImageView(ctx).apply {
                    setImageDrawable(IconDrawable(ic, color))
                }, LinearLayout.LayoutParams(ctx.dpi(22), ctx.dpi(22)))
                addView(TextView(ctx).apply {
                    text = label
                    textSize = 11f
                    typeface = medium
                    setTextColor(color)
                    gravity = Gravity.CENTER
                    includeFontPadding = false
                }, LinearLayout.LayoutParams(wc, ctx.dpi(14)).also { it.topMargin = ctx.dpi(2) })
                setOnClickListener { onClick() }
            }
        }
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            // Already on Extensions: tapping it does nothing, as before.
            addView(item(Ic.GLOBE, "Extensions", true) {}, LinearLayout.LayoutParams(0, mp, 1f))
            addView(item(Ic.CHAT, "Workspace", false) { hideKeyboard(); onWorkspace() },
                LinearLayout.LayoutParams(0, mp, 1f))
        }
        return FrameLayout(ctx).apply {
            setBackgroundColor(UiTheme.bg)
            addView(row, FrameLayout.LayoutParams(mp, mp))
            addView(hairline(), FrameLayout.LayoutParams(mp, ctx.dpi(1), Gravity.TOP))
        }
    }

    fun hideKeyboard() {
        val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(windowToken, 0)
        searchInput.clearFocus()
    }

    // ---------------------------------------------------------------- helpers

    private fun toast(m: String) = Toast.makeText(ctx, m, Toast.LENGTH_SHORT).show()

    private fun hairline(): View = View(ctx).apply { setBackgroundColor(UiTheme.strokeSoft) }

    private fun divider(insetDp: Int): View = hairline().also {
        it.layoutParams = LinearLayout.LayoutParams(mp, ctx.dpi(1)).also { lp -> lp.marginStart = ctx.dpi(insetDp) }
    }

    private fun heading(t: String): TextView = TextView(ctx).apply {
        text = t
        textSize = 15f
        typeface = medium
        setTextColor(UiTheme.text)
        setPadding(ctx.dpi(16), ctx.dpi(16), ctx.dpi(16), ctx.dpi(8))
    }

    private fun bodyText(t: String): TextView = TextView(ctx).apply {
        text = t
        textSize = 13f
        setTextColor(UiTheme.dim)
        setPadding(ctx.dpi(16), ctx.dpi(4), ctx.dpi(16), ctx.dpi(12))
        setLineSpacing(ctx.dpf(3), 1f)
    }

    /** Left-aligned empty / error block: title, body, one action. No icon circle. */
    private fun emptyState(
        title: String, body: String,
        actionLabel: String? = null, topPadDp: Int = 32,
        onAction: (() -> Unit)? = null
    ): View {
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.dpi(16), ctx.dpi(topPadDp), ctx.dpi(16), ctx.dpi(16))
            addView(TextView(ctx).apply {
                text = title
                textSize = 15f
                typeface = medium
                setTextColor(UiTheme.text)
            })
            addView(TextView(ctx).apply {
                text = body
                textSize = 13f
                setTextColor(UiTheme.dim)
                setLineSpacing(ctx.dpf(3), 1f)
                setPadding(0, ctx.dpi(8), 0, 0)
            })
            if (actionLabel != null && onAction != null) {
                addView(TextView(ctx).apply {
                    text = actionLabel
                    textSize = 14f
                    typeface = bold
                    setTextColor(UiTheme.accent)
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, 0, ctx.dpi(12), 0)
                    background = Glass.ripple(ctx, null, 8)
                    isClickable = true
                    setOnClickListener { onAction() }
                }, LinearLayout.LayoutParams(wc, ctx.dpi(44)).also { it.topMargin = ctx.dpi(8) })
            }
        }
        return col
    }

    /** Source heading row: name on the left, plain status on the right. */
    private fun sourceHeading(name: String, status: String): View =
        LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = ctx.dpi(36)
            setPadding(ctx.dpi(16), ctx.dpi(16), ctx.dpi(16), ctx.dpi(8))
            addView(TextView(ctx).apply {
                text = name
                textSize = 14f
                typeface = medium
                setTextColor(UiTheme.text)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(0, wc, 1f))
            addView(TextView(ctx).apply {
                text = status
                textSize = 12f
                setTextColor(UiTheme.faint)
                maxLines = 1
            }, LinearLayout.LayoutParams(wc, wc).also { it.marginStart = ctx.dpi(12) })
        }

    private fun badgeView(text: String): TextView = TextView(ctx).apply {
        this.text = text
        textSize = 11f
        typeface = bold
        setTextColor(UiTheme.onAccent)
        gravity = Gravity.CENTER
        includeFontPadding = false
        setPadding(ctx.dpi(5), 0, ctx.dpi(5), 0)
        background = Glass.accent(ctx, 4)
    }

    /** Outline button, 44dp, radius 8. No blue fill. */
    private fun outlineButton(label: String, enabled: Boolean = true, onClick: () -> Unit): TextView =
        TextView(ctx).apply {
            text = label
            textSize = 14f
            typeface = bold
            gravity = Gravity.CENTER
            setTextColor(if (enabled) UiTheme.text else UiTheme.dim)
            background = Glass.ripple(ctx, Glass.solid(ctx, UiTheme.surface, 8, UiTheme.strokeSoft), 8)
            isClickable = enabled
            setOnClickListener { onClick() }
        }

    /** Accent text button (See all / Try again): 14sp bold, 44dp touch, no fill. */
    private fun textButton(label: String, onClick: () -> Unit): TextView =
        TextView(ctx).apply {
            text = label
            textSize = 14f
            typeface = bold
            setTextColor(UiTheme.accent)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, ctx.dpi(12), 0)
            background = Glass.ripple(ctx, null, 8)
            isClickable = true
            setOnClickListener { onClick() }
        }

    /** ON/OFF toggle: 54x32 visual inside a 44dp touch area. */
    private fun toggleView(on: Boolean, onClick: () -> Unit): View {
        val label = TextView(ctx).apply {
            text = if (on) "ON" else "OFF"
            textSize = 12f
            typeface = bold
            gravity = Gravity.CENTER
            setTextColor(if (on) UiTheme.accent else UiTheme.dim)
            background = if (on) Glass.solid(ctx, accentTint, 8)
            else Glass.solid(ctx, UiTheme.surface, 8, UiTheme.strokeSoft)
        }
        return FrameLayout(ctx).apply {
            isClickable = true
            contentDescription = if (on) "On" else "Off"
            addView(label, FrameLayout.LayoutParams(ctx.dpi(54), ctx.dpi(32), Gravity.CENTER))
            setOnClickListener { onClick() }
        }
    }

    private fun coverView(book: SourceBook, wDp: Int, hDp: Int, radiusDp: Int = 6, badge: String = ""): View {
        val frame = FrameLayout(ctx)
        frame.background = GradientDrawable().apply {
            setColor(UiTheme.surfaceHigh)
            cornerRadius = ctx.dpf(radiusDp)
        }
        // Clip the cover image to the rounded frame.
        frame.clipToOutline = true
        frame.outlineProvider = ViewOutlineProvider.BACKGROUND
        val placeholder = ImageView(ctx).apply {
            setImageDrawable(IconDrawable(Ic.BOOK, UiTheme.dim))
        }
        val iconDp = minOf(24, wDp / 2)
        frame.addView(placeholder, FrameLayout.LayoutParams(ctx.dpi(iconDp), ctx.dpi(iconDp), Gravity.CENTER))
        val img = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = View.GONE
        }
        frame.addView(img, FrameLayout.LayoutParams(mp, mp))
        if (badge.isNotBlank()) {
            frame.addView(badgeView(badge), FrameLayout.LayoutParams(wc, ctx.dpi(18), Gravity.TOP or Gravity.END).also {
                it.topMargin = ctx.dpi(4); it.marginEnd = ctx.dpi(4)
            })
        }
        if (book.cover.isNotBlank()) {
            CoverLoader.load(book.cover) { bmp ->
                if (bmp != null) {
                    img.setImageBitmap(bmp)
                    img.visibility = View.VISIBLE
                    placeholder.visibility = View.GONE
                }
            }
        }
        frame.layoutParams = LinearLayout.LayoutParams(ctx.dpi(wDp), ctx.dpi(hDp))
        return frame
    }

    private fun widthDp(): Float {
        val density = ctx.resources.displayMetrics.density
        return if (width > 0) width / density
        else ctx.resources.displayMetrics.widthPixels / density
    }

    /** Cover grid columns: 3 to 6, from the screen width. */
    private fun gridCols(): Int =
        floor((widthDp() - 32f + 8f) / 104f).toInt().coerceIn(3, 6)

    private fun gridCellWidthDp(cols: Int): Int =
        ((widthDp() - 32f - (cols - 1) * 8f) / cols).toInt().coerceAtLeast(1)

    /** Cover grid (Browse / Library / Search): 2:3 covers, 16dp margin, 8dp gutter. */
    private fun bookGrid(
        books: List<SourceBook>,
        sub: (SourceBook) -> String,
        badge: (SourceBook) -> String = { "" }
    ): View {
        val cols = gridCols()
        val cellW = gridCellWidthDp(cols)
        val coverH = cellW * 3 / 2
        val grid = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        books.chunked(cols).forEachIndexed { rowIndex, rowBooks ->
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(ctx.dpi(16), 0, ctx.dpi(16), 0)
            }
            rowBooks.forEachIndexed { i, book ->
                val cell = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    isClickable = true
                    contentDescription = book.title
                    addView(coverView(book, cellW, coverH, 6, badge(book)).also {
                        (it as FrameLayout).foreground = Glass.ripple(ctx, null, 6)
                    })
                    addView(TextView(ctx).apply {
                        text = book.title
                        textSize = 13f
                        typeface = medium
                        setTextColor(UiTheme.text)
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                        includeFontPadding = false
                        setLineSpacing(ctx.dpf(1), 1f)
                    }, LinearLayout.LayoutParams(mp, ctx.dpi(32)).also { it.topMargin = ctx.dpi(6) })
                    addView(TextView(ctx).apply {
                        text = sub(book)
                        textSize = 11f
                        setTextColor(UiTheme.faint)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        includeFontPadding = false
                    }, LinearLayout.LayoutParams(mp, ctx.dpi(14)).also { it.topMargin = ctx.dpi(2) })
                    setOnClickListener { openDetail(book) }
                }
                row.addView(cell, LinearLayout.LayoutParams(ctx.dpi(cellW), wc).also {
                    if (i < cols - 1) it.marginEnd = ctx.dpi(8)
                })
            }
            grid.addView(row, LinearLayout.LayoutParams(mp, wc).also {
                it.bottomMargin = ctx.dpi(if (rowIndex == (books.size - 1) / cols) 4 else 16)
            })
        }
        return grid
    }

    /** Static loading placeholder: one row of plain cells. No spinner. */
    private fun placeholderGridRow(): View {
        val cols = gridCols()
        val cellW = gridCellWidthDp(cols)
        val coverH = cellW * 3 / 2
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(ctx.dpi(16), 0, ctx.dpi(16), 0)
        }
        repeat(cols) { i ->
            val cell = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                addView(View(ctx).apply {
                    background = Glass.solid(ctx, UiTheme.surfaceHigh, 6)
                }, LinearLayout.LayoutParams(ctx.dpi(cellW), ctx.dpi(coverH)))
                addView(View(ctx).apply {
                    background = Glass.solid(ctx, UiTheme.surfaceHigh, 4)
                }, LinearLayout.LayoutParams(mp, ctx.dpi(12)).also { it.topMargin = ctx.dpi(6) })
                addView(View(ctx).apply {
                    background = Glass.solid(ctx, UiTheme.surfaceHigh, 4)
                }, LinearLayout.LayoutParams((ctx.dpi(cellW) * 2) / 3, ctx.dpi(12)).also { it.topMargin = ctx.dpi(4) })
            }
            row.addView(cell, LinearLayout.LayoutParams(ctx.dpi(cellW), wc).also {
                if (i < cols - 1) it.marginEnd = ctx.dpi(8)
            })
        }
        return row
    }

    /** List row (Updates / Continue): 44x66 cover, title, sub, badge, hairline. */
    private fun bookRow(book: SourceBook, sub: String, badge: String = ""): View {
        val texts = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(ctx).apply {
                text = book.title
                textSize = 15f
                typeface = medium
                setTextColor(UiTheme.text)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            })
            addView(TextView(ctx).apply {
                text = sub
                textSize = 12f
                setTextColor(UiTheme.faint)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, ctx.dpi(3), 0, 0)
            })
        }
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = ctx.dpi(82)
            setPadding(ctx.dpi(16), ctx.dpi(8), ctx.dpi(16), ctx.dpi(8))
            isClickable = true
            background = Glass.ripple(ctx, null, 8)
            addView(coverView(book, 44, 66, 4).also {
                (it.layoutParams as LinearLayout.LayoutParams).marginEnd = ctx.dpi(12)
            })
            addView(texts, LinearLayout.LayoutParams(0, wc, 1f))
            if (badge.isNotBlank()) {
                addView(badgeView(badge), LinearLayout.LayoutParams(wc, ctx.dpi(18)).also { it.marginStart = ctx.dpi(8) })
            }
            setOnClickListener { openDetail(book) }
        }
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(row, LinearLayout.LayoutParams(mp, wc))
            addView(divider(72))
        }
    }

    private fun sourceName(id: String): String =
        SourceStore.byId(ctx, id)?.name ?: id

    private fun kindWord(): String = if (kind == SourceKind.NOVEL) "novel" else "webtoon"

    // ---------------------------------------------------------------- sections

    fun refresh() = render(preserveScroll = section != Section.UPDATES &&
        section != Section.LIBRARY && section != Section.EXTENSIONS)

    /**
     * Called once when the app opens. Browse jobs are enqueued first (the
     * opening refresh already did, this also covers any other call order),
     * so the library update check waits behind the grid in the engine's
     * serial queue and never blocks the first books.
     */
    fun autoCheckUpdates() {
        if (autoCheckDone) return
        autoCheckDone = true
        if (section == Section.BROWSE) ensureBrowseStarted()
        if (SourceStore.library(ctx).isEmpty()) return
        checkUpdates(silent = true)
    }

    private fun checkUpdates(silent: Boolean) {
        if (checkingUpdates) return
        checkingUpdates = true
        if (section == Section.UPDATES) render()
        SourceEngine.checkUpdates(ctx) { totalNew ->
            checkingUpdates = false
            if (!silent) {
                toast(if (totalNew > 0) "$totalNew new chapter(s) found" else "No new chapters")
            }
            render(preserveScroll = section != Section.UPDATES)
        }
    }

    private fun render(preserveScroll: Boolean = false) {
        val scrollY = if (preserveScroll) scroll.scrollY else 0
        refreshSectionTabs()
        browseBar.visibility = if (section == Section.BROWSE) View.VISIBLE else View.GONE
        content.removeAllViews()
        when (section) {
            Section.BROWSE -> renderBrowse()
            Section.UPDATES -> renderUpdates()
            Section.LIBRARY -> renderLibrary()
            Section.EXTENSIONS -> renderExtensions()
            Section.SEARCH -> renderSearch()
            Section.DETAIL -> renderDetail()
        }
        if (preserveScroll) {
            scroll.post { scroll.scrollTo(0, scrollY) }
        } else {
            scroll.scrollTo(0, 0)
        }
    }

    // ---------------------------------------------------------------- browse

    private fun browseKey(source: SourceDef): String =
        "${kind.name}|${if (browseLatest) "latest" else "popular"}|${source.id}"

    private fun browseSources(): List<SourceDef> =
        SourceStore.all(ctx).filter { it.kind == kind && it.enabled }

    private fun isFreshBrowseEntry(entry: BrowseEntry): Boolean {
        val ttl = if (entry.error != null || entry.books.isEmpty()) 2 * 60_000L else 30 * 60_000L
        return System.currentTimeMillis() - entry.at < ttl
    }

    // On-disk browse cache: same Prefs key and JSON shape as
    // BrowseFeedLoader, so a list saved by either implementation is read
    // back by the other. Only a good, non-empty list is ever written; a
    // failed or empty refresh leaves the saved list untouched.
    private fun diskBrowseKey(source: SourceDef, latest: Boolean): String =
        "extBrowseCache:${source.id}:${if (latest) "LATEST" else "POPULAR"}"

    private fun readDiskBrowse(source: SourceDef, latest: Boolean): BrowseEntry? {
        return try {
            val raw = Prefs.get(ctx, diskBrowseKey(source, latest), "")
            if (raw.isBlank()) return null
            val o = JSONObject(raw)
            val arr = o.optJSONArray("books") ?: return null
            val books = ArrayList<SourceBook>()
            for (i in 0 until arr.length()) {
                val b = arr.optJSONObject(i) ?: continue
                val title = b.optString("title").trim()
                val url = b.optString("url").trim()
                if (title.isEmpty() || !url.startsWith("http")) continue
                books.add(SourceBook(
                    source.id, source.kind, title, url,
                    b.optString("cover").trim(), b.optString("author").trim()
                ))
            }
            if (books.isEmpty()) null else BrowseEntry(
                books, null,
                // A saved time in the future (clock change) counts as now,
                // so the list still goes stale 30 minutes later.
                minOf(o.optLong("updatedAt"), System.currentTimeMillis())
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun writeDiskBrowse(source: SourceDef, latest: Boolean, books: List<SourceBook>, at: Long) {
        try {
            val arr = JSONArray()
            books.forEach { b ->
                arr.put(JSONObject().apply {
                    put("title", b.title); put("url", b.url); put("cover", b.cover)
                    put("author", b.author)
                })
            }
            val o = JSONObject().apply {
                put("updatedAt", at)
                put("books", arr)
            }
            Prefs.put(ctx, diskBrowseKey(source, latest), o.toString())
        } catch (_: Exception) {
        }
    }

    /**
     * Enqueue a fetch for every current source that has no fresh cached
     * list. A stale saved list still shows at once and refreshes behind
     * the books on screen; a source with no list URL is never fetched
     * (renderBrowse shows the honest note instead). Browse jobs go into
     * the engine's serial queue here, before autoCheckUpdates enqueues
     * the library check behind them.
     */
    private fun ensureBrowseStarted() {
        browseSources().forEach { source ->
            val listUrl = if (browseLatest) source.latestUrl else source.popularUrl
            if (listUrl.isBlank()) return@forEach
            val key = browseKey(source)
            if (key in browseLoading) return@forEach
            // First sight of this feed in this session: seed from disk so
            // reopening the app shows books without waiting for a fetch.
            if (key !in browseCache) {
                readDiskBrowse(source, browseLatest)?.let { browseCache[key] = it }
            }
            val entry = browseCache[key]
            if (key !in browseForceFetch && entry != null && isFreshBrowseEntry(entry)) {
                return@forEach
            }
            startBrowseFetch(source, key)
        }
    }

    private fun startBrowseFetch(source: SourceDef, key: String) {
        val fetchKind = kind
        val fetchLatest = browseLatest
        val generation = browseGeneration[key] ?: 0
        // Books already on screen (saved or stale) survive a failed or
        // empty refresh; they are only replaced by a good new list.
        val previousBooks = browseCache[key]?.books ?: emptyList()
        browseForceFetch.remove(key)
        browseLoading.add(key)
        SourceEngine.browse(ctx, source, fetchLatest) { books, error ->
            if ((browseGeneration[key] ?: 0) != generation) return@browse
            browseLoading.remove(key)
            val now = System.currentTimeMillis()
            browseCache[key] = when {
                error == null && books.isNotEmpty() -> {
                    writeDiskBrowse(source, fetchLatest, books, now)
                    BrowseEntry(books, null, now)
                }
                previousBooks.isNotEmpty() -> BrowseEntry(
                    previousBooks,
                    error ?: "No ${if (fetchLatest) "Latest" else "Popular"} books came back.",
                    now
                )
                else -> BrowseEntry(books, error, now)
            }
            // Sections fill in one by one as the serial queue answers;
            // keep the reader's scroll place while they do.
            if (section == Section.BROWSE && kind == fetchKind && browseLatest == fetchLatest) {
                render(preserveScroll = true)
            }
        }
    }

    /**
     * Refresh refetches the visible feed; sources already loading keep
     * going. Books on screen stay on screen while it runs, and stay if
     * the refresh fails (with a note and Try again).
     */
    private fun refreshBrowse() {
        browseSources().forEach { source ->
            val key = browseKey(source)
            if (key !in browseLoading) {
                browseGeneration[key] = (browseGeneration[key] ?: 0) + 1
                browseForceFetch.add(key)
            }
        }
        render(preserveScroll = true)
    }

    /** Try again refetches only this source, keeping any books on screen. */
    private fun retryBrowse(source: SourceDef) {
        val key = browseKey(source)
        if (key !in browseLoading) {
            browseGeneration[key] = (browseGeneration[key] ?: 0) + 1
            browseForceFetch.add(key)
        }
        render(preserveScroll = true)
    }

    private fun renderBrowse() {
        val sources = browseSources()
        if (sources.isEmpty()) {
            content.addView(emptyState(
                "No ${kindWord()} extension is switched on",
                "Turn one on to see popular and latest books here.",
                "Open Extensions"
            ) { section = Section.EXTENSIONS; render() })
            return
        }
        ensureBrowseStarted()
        val feedWord = if (browseLatest) "Latest" else "Popular"
        sources.forEach { source ->
            val listUrl = if (browseLatest) source.latestUrl else source.popularUrl
            val key = browseKey(source)
            val entry = browseCache[key]
            val loading = key in browseLoading
            val status = when {
                listUrl.isBlank() -> "No $feedWord list"
                entry == null || (loading && entry.books.isEmpty()) -> "Loading…"
                entry.error != null && entry.books.isEmpty() -> "Failed"
                entry.books.size == 1 ->
                    if (loading) "1 book · Refreshing…" else "1 book"
                loading -> "${entry.books.size} books · Refreshing…"
                else -> "${entry.books.size} books"
            }
            content.addView(sourceHeading(source.name, status), LinearLayout.LayoutParams(mp, wc))
            when {
                listUrl.isBlank() -> content.addView(bodyText(
                    "${source.name} does not provide a $feedWord list. Use search for this source."
                ), LinearLayout.LayoutParams(mp, wc))
                entry == null || (loading && entry.books.isEmpty()) -> {
                    content.addView(bodyText("Loading books from ${source.name}…"),
                        LinearLayout.LayoutParams(mp, wc))
                    content.addView(placeholderGridRow(), LinearLayout.LayoutParams(mp, wc))
                }
                entry.books.isNotEmpty() -> {
                    // Saved books stay on screen while a refresh runs, and
                    // stay with this note if the refresh failed or came
                    // back empty; Try again refetches only this source.
                    if (entry.error != null && !loading) {
                        content.addView(bodyText(
                            "Could not refresh ${source.name}. Showing saved books. ${entry.error}"
                        ), LinearLayout.LayoutParams(mp, wc))
                        content.addView(textButton("Try again") { retryBrowse(source) },
                            LinearLayout.LayoutParams(wc, ctx.dpi(44)).also {
                                it.marginStart = ctx.dpi(16)
                            })
                    }
                    val expanded = key in browseExpanded
                    val shown = if (expanded) entry.books else entry.books.take(6)
                    content.addView(
                        bookGrid(shown, sub = { book ->
                            if (book.author.isNotBlank()) book.author else source.name
                        }),
                        LinearLayout.LayoutParams(mp, wc)
                    )
                    if (entry.books.size > 6) {
                        content.addView(
                            textButton(if (expanded) "See less" else "See all") {
                                if (expanded) browseExpanded.remove(key)
                                else browseExpanded.add(key)
                                render(preserveScroll = true)
                            },
                            LinearLayout.LayoutParams(wc, ctx.dpi(44)).also {
                                it.marginStart = ctx.dpi(16)
                            }
                        )
                    }
                }
                entry.error != null -> content.addView(emptyState(
                    "Could not load ${source.name}",
                    "Could not load the $feedWord list from ${source.name}. ${entry.error}",
                    "Try again", topPadDp = 4
                ) { retryBrowse(source) }, LinearLayout.LayoutParams(mp, wc))
                else -> content.addView(emptyState(
                    "No books found on ${source.name}",
                    "No books came back from ${source.name}. The list page may have changed — " +
                        "try Refresh, or use search.",
                    "Try again", topPadDp = 4
                ) { retryBrowse(source) }, LinearLayout.LayoutParams(mp, wc))
            }
        }
        content.addView(View(ctx), LinearLayout.LayoutParams(1, ctx.dpi(16)))
    }

    // ---------------------------------------------------------------- updates / library

    private fun recentEntries(): List<LibraryEntry> = SourceStore.library(ctx)
        .filter { it.kind == kind && it.lastReadAt > 0 && it.lastChapterUrl.isNotBlank() }
        .sortedByDescending { it.lastReadAt }
        .take(5)

    /** Continue reading as list rows (Updates). */
    private fun continueReadingBlock() {
        val recent = recentEntries()
        if (recent.isEmpty()) return
        content.addView(heading("Continue reading"))
        recent.forEach { e ->
            val row = bookRow(e.toBook(), "Continue: ${e.lastChapterTitle}")
            // bookRow wraps the tappable row plus its divider.
            (row as LinearLayout).getChildAt(0).setOnClickListener { continueBook(e) }
            content.addView(row, LinearLayout.LayoutParams(mp, wc))
        }
    }

    /** Continue reading as a cover strip (Library). */
    private fun continueStrip() {
        val recent = recentEntries()
        if (recent.isEmpty()) return
        content.addView(heading("Continue reading"))
        val stripRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(ctx.dpi(16), 0, ctx.dpi(16), 0)
        }
        recent.forEachIndexed { i, e ->
            val book = e.toBook()
            val item = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                isClickable = true
                contentDescription = book.title
                addView(coverView(book, 76, 114, 6).also {
                    (it as FrameLayout).foreground = Glass.ripple(ctx, null, 6)
                })
                addView(TextView(ctx).apply {
                    text = book.title
                    textSize = 12f
                    typeface = medium
                    setTextColor(UiTheme.text)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }, LinearLayout.LayoutParams(mp, wc).also { it.topMargin = ctx.dpi(6) })
                addView(TextView(ctx).apply {
                    text = e.lastChapterTitle
                    textSize = 11f
                    setTextColor(UiTheme.faint)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    includeFontPadding = false
                }, LinearLayout.LayoutParams(mp, ctx.dpi(14)).also { it.topMargin = ctx.dpi(2) })
                setOnClickListener { continueBook(e) }
            }
            stripRow.addView(item, LinearLayout.LayoutParams(ctx.dpi(76), wc).also {
                if (i < recent.size - 1) it.marginEnd = ctx.dpi(12)
            })
        }
        val strip = HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = OVER_SCROLL_NEVER
            addView(stripRow, ViewGroup.LayoutParams(wc, wc))
        }
        content.addView(strip, LinearLayout.LayoutParams(mp, wc))
    }

    private fun continueBook(entry: LibraryEntry) {
        val source = SourceStore.byId(ctx, entry.sourceId)
        if (source == null) {
            toast("This book's extension is not installed")
            return
        }
        toast("Loading chapters…")
        SourceEngine.chapters(ctx, source, entry.toBook()) { chapters, error ->
            val idx = chapters.indexOfFirst { it.url == entry.lastChapterUrl }
            if (error == null && idx >= 0) {
                onOpenChapter(source, entry.toBook(), chapters, idx)
            } else if (ChapterDownloads.isDownloaded(ctx, entry.sourceId, entry.lastChapterUrl)) {
                // Offline: open the stored chapter on its own.
                val single = listOf(SourceChapter(entry.lastChapterTitle, entry.lastChapterUrl))
                onOpenChapter(source, entry.toBook(), single, 0)
            } else {
                toast(error ?: "Could not load the chapter list")
            }
        }
    }

    private fun renderUpdates() {
        continueReadingBlock()
        val entries = SourceStore.library(ctx)
            .filter { it.kind == kind }
            .sortedByDescending { it.lastCheckedAt }
        val withNew = entries.filter { it.newCount > 0 }
        val checkBtn = outlineButton(
            if (checkingUpdates) "Checking for new chapters…" else "Check for new chapters",
            enabled = !checkingUpdates
        ) { checkUpdates(silent = false) }
        content.addView(checkBtn, LinearLayout.LayoutParams(mp, ctx.dpi(44)).also {
            it.setMargins(ctx.dpi(16), ctx.dpi(12), ctx.dpi(16), ctx.dpi(4))
        })
        if (entries.isEmpty()) {
            content.addView(emptyState(
                "Nothing here yet",
                "Search in extensions, open a ${kindWord()}, and add it to your Library. " +
                    "New chapters will show up here.",
                "Browse books"
            ) { section = Section.BROWSE; render() })
            return
        }
        if (withNew.isEmpty()) {
            content.addView(bodyText("No new chapters. Your library is up to date."),
                LinearLayout.LayoutParams(mp, wc))
        } else {
            content.addView(heading("New chapters"))
            withNew.forEach { e ->
                content.addView(bookRow(
                    e.toBook(),
                    "${sourceName(e.sourceId)} · ${e.latestChapterTitle}",
                    if (e.newCount > 99) "+99" else "+${e.newCount}"
                ), LinearLayout.LayoutParams(mp, wc))
            }
        }
        val rest = entries.filter { it.newCount == 0 }
        if (rest.isNotEmpty()) {
            content.addView(heading("In your library"))
            rest.forEach { e ->
                val sub = when {
                    e.lastChapterTitle.isNotBlank() -> "Last read: ${e.lastChapterTitle}"
                    e.latestChapterTitle.isNotBlank() -> "Latest: ${e.latestChapterTitle}"
                    else -> sourceName(e.sourceId)
                }
                content.addView(bookRow(e.toBook(), sub), LinearLayout.LayoutParams(mp, wc))
            }
        }
        content.addView(View(ctx), LinearLayout.LayoutParams(1, ctx.dpi(16)))
    }

    private fun renderLibrary() {
        continueStrip()
        val entries = SourceStore.library(ctx).filter { it.kind == kind }
        if (entries.isEmpty()) {
            content.addView(emptyState(
                "Your ${kindWord()} library is empty",
                "Books you add will stay here with your reading position.",
                "Browse books"
            ) { section = Section.BROWSE; render() })
            return
        }
        content.addView(heading("Library · ${entries.size}"))
        val byKey = entries.associateBy { it.sourceId + "|" + it.url }
        content.addView(bookGrid(
            entries.map { it.toBook() },
            // Last read chapter if there is one, else author, else source.
            sub = { book ->
                val e = byKey[book.sourceId + "|" + book.url]
                when {
                    e != null && e.lastChapterTitle.isNotBlank() ->
                        "Last read: ${e.lastChapterTitle}"
                    book.author.isNotBlank() -> book.author
                    else -> sourceName(book.sourceId)
                }
            },
            badge = { book ->
                val n = byKey[book.sourceId + "|" + book.url]?.newCount ?: 0
                if (n > 99) "+99" else if (n > 0) "+$n" else ""
            }
        ), LinearLayout.LayoutParams(mp, wc))
        content.addView(View(ctx), LinearLayout.LayoutParams(1, ctx.dpi(16)))
    }

    // ---------------------------------------------------------------- extensions

    private fun renderExtensions() {
        val sources = SourceStore.all(ctx).filter { it.kind == kind }
        content.addView(heading("Installed"))
        if (sources.isEmpty()) {
            content.addView(bodyText("No ${kindWord()} extensions installed."),
                LinearLayout.LayoutParams(mp, wc))
        }
        sources.forEach { source -> content.addView(sourceRow(source), LinearLayout.LayoutParams(mp, wc)) }

        // The extension store: ready-made sources bundled with the app, so
        // the list is visible offline. Installing copies the script into
        // the installed list above, where it can be switched on/off or
        // deleted like any other extension.
        val installedIds = SourceStore.all(ctx).map { it.id }.toSet()
        val available = SourceCatalog.entries(kind).filter { it.id !in installedIds }
        content.addView(heading("Available"))
        if (available.isEmpty()) {
            content.addView(bodyText("Every available ${kindWord()} extension is already installed."),
                LinearLayout.LayoutParams(mp, wc))
        }
        available.forEach { entry ->
            content.addView(catalogRow(entry), LinearLayout.LayoutParams(mp, wc))
        }

        content.addView(addExtensionRow("Add extension (paste script)") { addSourceDialog() },
            LinearLayout.LayoutParams(mp, ctx.dpi(44)).also {
                it.setMargins(ctx.dpi(16), ctx.dpi(16), ctx.dpi(16), 0)
            })
        content.addView(addExtensionRow("Add extension from URL") { addSourceFromUrlDialog() },
            LinearLayout.LayoutParams(mp, ctx.dpi(44)).also {
                it.setMargins(ctx.dpi(16), ctx.dpi(8), ctx.dpi(16), 0)
            })
        content.addView(TextView(ctx).apply {
            text = "An extension is a small script that knows how to list books, chapters and pages on one site. " +
                "Paste one as JSON, or give the address of a script file to download. " +
                "Scripts only run on their own site, never on chatbot or login pages."
            textSize = 13f
            setTextColor(UiTheme.dim)
            setLineSpacing(ctx.dpf(3), 1f)
            setPadding(ctx.dpi(16), ctx.dpi(12), ctx.dpi(16), ctx.dpi(4))
        }, LinearLayout.LayoutParams(mp, wc))

        content.addView(heading("Library settings"))
        val bgRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = ctx.dpi(56)
            setPadding(ctx.dpi(16), ctx.dpi(6), ctx.dpi(16), ctx.dpi(6))
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(ctx).apply {
                    text = "Background update check"
                    textSize = 15f
                    typeface = medium
                    setTextColor(UiTheme.text)
                })
                addView(TextView(ctx).apply {
                    text = "Check the library for new chapters about every 12 hours, even when the app is closed"
                    textSize = 12f
                    setTextColor(UiTheme.faint)
                    setPadding(0, ctx.dpi(2), 0, 0)
                })
            }, LinearLayout.LayoutParams(0, wc, 1f))
            addView(toggleView(UpdateCheckJob.isEnabled(ctx)) {
                UpdateCheckJob.setEnabled(ctx, !UpdateCheckJob.isEnabled(ctx))
                render(preserveScroll = true)
            }, LinearLayout.LayoutParams(ctx.dpi(54), ctx.dpi(44)).also { it.marginStart = ctx.dpi(12) })
        }
        content.addView(bgRow, LinearLayout.LayoutParams(mp, wc))
        val dlCount = ChapterDownloads.count(ctx)
        if (dlCount > 0) {
            val mb = ChapterDownloads.totalBytes(ctx) / (1024.0 * 1024.0)
            val dlRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = ctx.dpi(44)
                setPadding(ctx.dpi(16), 0, ctx.dpi(16), 0)
                addView(TextView(ctx).apply {
                    text = "Downloaded chapters: $dlCount (${"%.1f".format(mb)} MB)"
                    textSize = 14f
                    setTextColor(UiTheme.text)
                }, LinearLayout.LayoutParams(0, wc, 1f))
                addView(TextView(ctx).apply {
                    text = "Delete all"
                    textSize = 13f
                    typeface = bold
                    setTextColor(UiTheme.danger)
                    gravity = Gravity.CENTER
                    setPadding(ctx.dpi(12), 0, 0, 0)
                    background = Glass.ripple(ctx, null, 8)
                    isClickable = true
                    setOnClickListener {
                        AlertDialog.Builder(ctx)
                            .setTitle("Delete all downloads?")
                            .setMessage("Downloaded chapters will be removed from this phone. Your library stays.")
                            .setPositiveButton("Delete") { _, _ ->
                                ChapterDownloads.deleteAll(ctx)
                                render(preserveScroll = true)
                            }
                            .setNegativeButton("Cancel", null)
                            .show()
                    }
                }, LinearLayout.LayoutParams(wc, ctx.dpi(44)))
            }
            content.addView(dlRow, LinearLayout.LayoutParams(mp, wc))
        }

        // The standalone reader apps the old home screen launched stay reachable.
        content.addView(heading("Other readers"))
        listOf(Hub.Part.WEBTOON, Hub.Part.NOVEL).forEach { part ->
            val installed = Hub.installedPackage(ctx, part) != null
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = ctx.dpi(52)
                setPadding(ctx.dpi(16), ctx.dpi(12), ctx.dpi(16), ctx.dpi(12))
                isClickable = true
                background = Glass.ripple(ctx, null, 8)
                addView(TextView(ctx).apply {
                    text = part.title
                    textSize = 15f
                    typeface = medium
                    setTextColor(UiTheme.text)
                }, LinearLayout.LayoutParams(0, wc, 1f))
                addView(TextView(ctx).apply {
                    text = if (installed) "Open" else "Download"
                    textSize = 13f
                    typeface = bold
                    setTextColor(UiTheme.accent)
                })
                setOnClickListener {
                    val activity = ctx as? Activity
                    if (activity != null) Hub.open(activity, part)
                }
            }
            content.addView(row, LinearLayout.LayoutParams(mp, wc))
            content.addView(divider(16))
        }
        content.addView(View(ctx), LinearLayout.LayoutParams(1, ctx.dpi(16)))
    }

    private fun addExtensionRow(label: String, onClick: () -> Unit): View =
        LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = Glass.ripple(ctx, Glass.solid(ctx, UiTheme.surface, 8, UiTheme.strokeSoft), 8)
            isClickable = true
            addView(ImageView(ctx).apply {
                setImageDrawable(IconDrawable(Ic.PLUS, UiTheme.dim))
            }, LinearLayout.LayoutParams(ctx.dpi(18), ctx.dpi(18)).also { it.marginStart = ctx.dpi(12) })
            addView(TextView(ctx).apply {
                text = label
                textSize = 14f
                typeface = medium
                setTextColor(UiTheme.text)
            }, LinearLayout.LayoutParams(wc, wc).also { it.marginStart = ctx.dpi(12) })
            setOnClickListener { onClick() }
        }

    private fun sourceIconFrame(name: String, host: String): View {
        val frame = FrameLayout(ctx)
        frame.background = GradientDrawable().apply {
            setColor(UiTheme.surfaceHigh)
            cornerRadius = ctx.dpf(8)
        }
        frame.clipToOutline = true
        frame.outlineProvider = ViewOutlineProvider.BACKGROUND
        val letter = TextView(ctx).apply {
            text = name.take(1).uppercase()
            textSize = 16f
            typeface = bold
            setTextColor(UiTheme.dim)
            gravity = Gravity.CENTER
        }
        val img = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            visibility = View.GONE
            val pad = ctx.dpi(7)
            setPadding(pad, pad, pad, pad)
        }
        frame.addView(letter, FrameLayout.LayoutParams(mp, mp))
        frame.addView(img, FrameLayout.LayoutParams(mp, mp))
        Favicons.load(ctx, host) { bmp ->
            if (bmp != null) {
                img.setImageBitmap(bmp)
                img.visibility = View.VISIBLE
                letter.visibility = View.GONE
            }
        }
        return frame
    }

    private fun catalogRow(entry: SourceCatalog.Entry): View {
        val host = try { Uri.parse(entry.baseUrl).host?.removePrefix("www.") ?: entry.baseUrl }
        catch (_: Exception) { entry.baseUrl }
        val texts = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(ctx).apply {
                text = entry.name
                textSize = 15f
                typeface = medium
                setTextColor(UiTheme.text)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            addView(TextView(ctx).apply {
                text = "$host · ${entry.lang.uppercase()} · ${if (entry.kind == SourceKind.NOVEL) "Novel" else "Webtoon"}" +
                    if (entry.verified) "" else " · not yet phone-verified"
                textSize = 12f
                setTextColor(UiTheme.faint)
                setPadding(0, ctx.dpi(2), 0, 0)
            })
            if (entry.note.isNotBlank()) {
                addView(TextView(ctx).apply {
                    text = entry.note
                    textSize = 12f
                    setTextColor(UiTheme.dim)
                    setPadding(0, ctx.dpi(2), 0, 0)
                })
            }
        }
        val install = TextView(ctx).apply {
            text = "Install"
            textSize = 13f
            typeface = bold
            gravity = Gravity.CENTER
            setTextColor(UiTheme.accent)
            minWidth = ctx.dpi(64)
            setPadding(ctx.dpi(12), 0, ctx.dpi(12), 0)
            background = Glass.ripple(ctx, null, 8)
            isClickable = true
            setOnClickListener {
                SourceStore.addUserSource(ctx, entry.toSourceDef())
                toast("${entry.name} installed")
                render(preserveScroll = true)
            }
        }
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = ctx.dpi(64)
            setPadding(ctx.dpi(16), ctx.dpi(10), ctx.dpi(16), ctx.dpi(10))
            addView(sourceIconFrame(entry.name, host),
                LinearLayout.LayoutParams(ctx.dpi(40), ctx.dpi(40)).also { it.marginEnd = ctx.dpi(12) })
            addView(texts, LinearLayout.LayoutParams(0, wc, 1f))
            addView(install, LinearLayout.LayoutParams(wc, ctx.dpi(44)))
        }
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(row, LinearLayout.LayoutParams(mp, wc))
            addView(divider(68))
        }
    }

    private fun sourceRow(source: SourceDef): View {
        val host = try { Uri.parse(source.baseUrl).host?.removePrefix("www.") ?: source.baseUrl }
        catch (_: Exception) { source.baseUrl }
        val texts = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(ctx).apply {
                text = source.name
                textSize = 15f
                typeface = medium
                setTextColor(UiTheme.text)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            addView(TextView(ctx).apply {
                text = "$host · ${source.lang.uppercase()}${if (source.builtin) " · built-in" else ""}"
                textSize = 12f
                setTextColor(UiTheme.faint)
                setPadding(0, ctx.dpi(2), 0, 0)
            })
        }
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = ctx.dpi(64)
            setPadding(ctx.dpi(16), ctx.dpi(10), ctx.dpi(16), ctx.dpi(10))
            addView(sourceIconFrame(source.name, host),
                LinearLayout.LayoutParams(ctx.dpi(40), ctx.dpi(40)).also { it.marginEnd = ctx.dpi(12) })
            addView(texts, LinearLayout.LayoutParams(0, wc, 1f))
            addView(toggleView(source.enabled) {
                SourceStore.setEnabled(ctx, source, !source.enabled)
                render(preserveScroll = true)
            }, LinearLayout.LayoutParams(ctx.dpi(54), ctx.dpi(44)))
            if (!source.builtin) {
                addView(TextView(ctx).apply {
                    text = "Delete"
                    textSize = 13f
                    typeface = bold
                    setTextColor(UiTheme.danger)
                    gravity = Gravity.CENTER
                    minWidth = ctx.dpi(56)
                    setPadding(ctx.dpi(12), 0, 0, 0)
                    background = Glass.ripple(ctx, null, 8)
                    isClickable = true
                    setOnClickListener {
                        AlertDialog.Builder(ctx)
                            .setTitle("Delete ${source.name}?")
                            .setMessage("Books from this extension stay in your library, but they cannot be opened or checked until it is added again.")
                            .setPositiveButton("Delete") { _, _ ->
                                SourceStore.removeUserSource(ctx, source.id)
                                render(preserveScroll = true)
                            }
                            .setNegativeButton("Cancel", null)
                            .show()
                    }
                }, LinearLayout.LayoutParams(wc, ctx.dpi(44)))
            }
        }
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(row, LinearLayout.LayoutParams(mp, wc))
            addView(divider(68))
        }
    }

    // ---------------------------------------------------------------- search

    private fun submitSearch() {
        val query = searchInput.text.toString().trim()
        if (query.isEmpty()) return
        hideKeyboard()
        if (section == Section.DETAIL && detailReturnSection == Section.SEARCH) {
            // This search replaces the results this book page was opened
            // from, so Back from the book page can no longer return to
            // them; fall back to where that earlier search started.
            // (Without this, searchReturnSection = DETAIL and
            // detailReturnSection = SEARCH point at each other and Back
            // loops between the book page and the new results.)
            detailReturnSection = fallbackSection(detailReturnFallback)
        }
        searchSuspendedByDetail = false
        searchQuery = query
        searchSections = browseSources().map { SearchSection(it) }
        section = Section.SEARCH
        val token = ++searchToken
        render()
        searchSections.forEach { sec -> runSearch(sec, token) }
    }

    private fun runSearch(sec: SearchSection, token: Int) {
        SourceEngine.search(ctx, sec.source, searchQuery) { books, error ->
            if (token != searchToken) return@search
            sec.books = books
            sec.error = error
            sec.done = true
            if (section == Section.SEARCH) render(preserveScroll = true)
        }
    }

    private fun retrySearch(sec: SearchSection) {
        sec.books = emptyList()
        sec.error = null
        sec.done = false
        render(preserveScroll = true)
        runSearch(sec, searchToken)
    }

    private fun renderSearch() {
        content.addView(TextView(ctx).apply {
            text = "Results for “$searchQuery”"
            textSize = 15f
            typeface = medium
            setTextColor(UiTheme.text)
            setPadding(ctx.dpi(16), ctx.dpi(16), ctx.dpi(16), ctx.dpi(4))
        }, LinearLayout.LayoutParams(mp, wc))
        if (searchSections.isEmpty()) {
            content.addView(emptyState(
                "No ${kindWord()} extension is switched on",
                "Turn one on in the Extensions section, then search again.",
                "Open Extensions", topPadDp = 16
            ) {
                collapseSearch()
                section = Section.EXTENSIONS
                render()
            }, LinearLayout.LayoutParams(mp, wc))
            return
        }
        searchSections.forEach { sec ->
            val status = when {
                !sec.done -> "Searching…"
                sec.error != null -> "Failed"
                sec.books.size == 1 -> "1 result"
                else -> "${sec.books.size} results"
            }
            content.addView(sourceHeading(sec.source.name, status), LinearLayout.LayoutParams(mp, wc))
            when {
                !sec.done -> content.addView(bodyText("Searching ${sec.source.name}…"),
                    LinearLayout.LayoutParams(mp, wc))
                sec.error != null -> {
                    content.addView(bodyText("Could not search ${sec.source.name}. ${sec.error}"),
                        LinearLayout.LayoutParams(mp, wc))
                    content.addView(TextView(ctx).apply {
                        text = "Try again"
                        textSize = 14f
                        typeface = bold
                        setTextColor(UiTheme.accent)
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(ctx.dpi(16), 0, ctx.dpi(12), 0)
                        background = Glass.ripple(ctx, null, 8)
                        isClickable = true
                        setOnClickListener { retrySearch(sec) }
                    }, LinearLayout.LayoutParams(wc, ctx.dpi(44)))
                }
                sec.books.isEmpty() -> content.addView(bodyText("No results on ${sec.source.name}."),
                    LinearLayout.LayoutParams(mp, wc))
                else -> content.addView(bookGrid(sec.books, sub = { book ->
                    if (book.author.isNotBlank()) book.author else sec.source.name
                }), LinearLayout.LayoutParams(mp, wc))
            }
        }
        if (searchSections.all { it.done }) {
            content.addView(TextView(ctx).apply {
                text = "Search only looks inside your extensions. To search the whole web, use Workspace."
                textSize = 12f
                setTextColor(UiTheme.faint)
                setLineSpacing(ctx.dpf(2), 1f)
                setPadding(ctx.dpi(16), ctx.dpi(16), ctx.dpi(16), ctx.dpi(16))
            }, LinearLayout.LayoutParams(mp, wc))
        }
    }

    // ---------------------------------------------------------------- detail

    private fun openDetail(book: SourceBook) {
        if (section != Section.DETAIL) {
            if (section == Section.SEARCH && searchReturnSection == Section.DETAIL) {
                // These results were searched from a book page that this
                // book is about to replace, so Back from the results can
                // no longer return to it; fall back to where that book
                // page was opened from.
                searchReturnSection = fallbackSection(detailReturnSection)
            }
            detailReturnSection = section
        }
        // The expanded search bar belongs to the section underneath, not
        // the book page; suspend it and bring it back when Back leaves
        // the book page. searchExpanded itself goes false so handleBack
        // does not spend the first Back collapsing an invisible bar.
        if (searchExpanded) {
            searchExpanded = false
            searchSuspendedByDetail = true
            showExpandedBar(false)
        }
        detailBook = book
        detailChapters = emptyList()
        detailError = ""
        detailLoading = true
        downloadProgress = ""
        section = Section.DETAIL
        render()
        val source = SourceStore.byId(ctx, book.sourceId)
        if (source == null) {
            detailLoading = false
            detailError = "This book's extension (${book.sourceId}) is not installed."
            render()
            return
        }
        SourceEngine.chapters(ctx, source, book) { chapters, error ->
            if (detailBook?.url != book.url || section != Section.DETAIL) return@chapters
            detailLoading = false
            detailChapters = chapters
            detailDownloaded = ChapterDownloads.downloadedChapterUrls(ctx, book.sourceId, book.url)
            detailError = error ?: if (chapters.isEmpty()) "No chapters were found for this book." else ""
            // Opening the book counts as seeing the new chapters.
            SourceStore.libraryEntry(ctx, book)?.let { entry ->
                if (error == null && chapters.isNotEmpty()) {
                    entry.knownChapterCount = chapters.size
                    entry.latestChapterTitle = chapters.last().title
                    entry.newCount = 0
                    entry.lastCheckedAt = System.currentTimeMillis()
                    SourceStore.upsertLibrary(ctx, entry)
                }
            }
            render()
        }
    }

    /**
     * Back handling: search results return to the section search started
     * from, a visibly expanded search bar collapses (the bar's own back
     * arrow does the same), and a book page returns to the section it was
     * opened from — the same leaveDetail() as its Back button, restoring
     * a suspended search bar on the way. Returns true if it handled the
     * press.
     */
    fun handleBack(): Boolean {
        return when {
            section == Section.SEARCH -> {
                collapseSearch()
                section = searchReturnSection
                render()
                true
            }
            searchExpanded -> {
                collapseSearch()
                true
            }
            section == Section.DETAIL -> {
                leaveDetail()
                true
            }
            else -> false
        }
    }

    private fun leaveDetail() {
        section = detailReturnSection
        if (section == Section.SEARCH && searchReturnSection == Section.DETAIL) {
            // Search was expanded on this book page but never submitted,
            // so searchReturnSection still points here; point it back at
            // where the results underneath actually started, or Back
            // would loop between the results and this book page.
            searchReturnSection = fallbackSection(detailReturnFallback)
        }
        if (searchSuspendedByDetail) {
            searchSuspendedByDetail = false
            searchExpanded = true
            showExpandedBar(true)
        }
        render()
    }

    private fun renderDetail() {
        val book = detailBook ?: run {
            section = Section.BROWSE
            refreshSectionTabs()
            browseBar.visibility = View.VISIBLE
            renderBrowse()
            return
        }
        val back = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.dpi(16), 0, ctx.dpi(16), 0)
            isClickable = true
            background = Glass.ripple(ctx, null, 8)
            contentDescription = "Back"
            addView(ImageView(ctx).apply {
                setImageDrawable(IconDrawable(Ic.BACK, UiTheme.accent))
            }, LinearLayout.LayoutParams(ctx.dpi(20), ctx.dpi(20)))
            addView(TextView(ctx).apply {
                text = "Back"
                textSize = 14f
                typeface = bold
                setTextColor(UiTheme.accent)
            }, LinearLayout.LayoutParams(wc, wc).also { it.marginStart = ctx.dpi(4) })
            setOnClickListener { leaveDetail() }
        }
        content.addView(back, LinearLayout.LayoutParams(wc, ctx.dpi(44)))

        val texts = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(ctx).apply {
                text = book.title
                textSize = 19f
                typeface = bold
                setTextColor(UiTheme.text)
                setLineSpacing(0f, 1f)
            })
            addView(TextView(ctx).apply {
                text = buildString {
                    append(sourceName(book.sourceId))
                    if (book.author.isNotBlank()) append(" · ").append(book.author)
                    append(" · ").append(if (book.kind == SourceKind.NOVEL) "Novel" else "Webtoon")
                }
                textSize = 13f
                setTextColor(UiTheme.dim)
                setPadding(0, ctx.dpi(5), 0, 0)
            })
        }
        val head = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(ctx.dpi(16), ctx.dpi(8), ctx.dpi(16), ctx.dpi(8))
            addView(coverView(book, 84, 126, 6).also {
                (it.layoutParams as LinearLayout.LayoutParams).marginEnd = ctx.dpi(14)
            })
            addView(texts, LinearLayout.LayoutParams(0, wc, 1f))
        }
        content.addView(head, LinearLayout.LayoutParams(mp, wc))

        val entry = SourceStore.libraryEntry(ctx, book)
        val actions = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(ctx.dpi(16), ctx.dpi(12), ctx.dpi(16), 0)
        }
        val libraryBtn = TextView(ctx).apply {
            text = if (entry != null) "In Library ✓" else "Add to Library"
            textSize = 14f
            typeface = bold
            gravity = Gravity.CENTER
            setTextColor(if (entry != null) UiTheme.text else UiTheme.accent)
            background = Glass.ripple(
                ctx,
                if (entry != null) Glass.solid(ctx, UiTheme.surfaceHigh, 8, UiTheme.strokeSoft)
                else Glass.solid(ctx, accentTint, 8),
                8
            )
            isClickable = true
            setOnClickListener {
                if (entry != null) {
                    AlertDialog.Builder(ctx)
                        .setTitle("Remove from Library?")
                        .setMessage("“${book.title}” and its reading position will be removed. Updates for it will stop.")
                        .setPositiveButton("Remove") { _, _ ->
                            SourceStore.removeFromLibrary(ctx, book)
                            render()
                        }
                        .setNegativeButton("Cancel", null)
                        .show()
                } else {
                    val e = LibraryEntry(book.sourceId, book.kind, book.title, book.url, book.cover, book.author)
                    if (detailChapters.isNotEmpty()) {
                        e.knownChapterCount = detailChapters.size
                        e.latestChapterTitle = detailChapters.last().title
                        e.lastCheckedAt = System.currentTimeMillis()
                    }
                    SourceStore.upsertLibrary(ctx, e)
                    toast("Added to Library")
                    render()
                }
            }
        }
        actions.addView(libraryBtn, LinearLayout.LayoutParams(0, ctx.dpi(44), 1f))
        val continueIdx = if (entry != null && entry.lastChapterUrl.isNotBlank())
            detailChapters.indexOfFirst { it.url == entry.lastChapterUrl } else -1
        if (continueIdx >= 0) {
            actions.addView(outlineButton("Continue") { openChapter(book, continueIdx) },
                LinearLayout.LayoutParams(0, ctx.dpi(44), 1f).also { it.marginStart = ctx.dpi(10) })
        }
        content.addView(actions, LinearLayout.LayoutParams(mp, wc))
        if (detailChapters.isNotEmpty()) {
            val dlBtn = outlineButton(
                if (downloading) "Downloading…" else "Download next 10 chapters",
                enabled = !downloading
            ) { downloadNextTen(book) }
            content.addView(dlBtn, LinearLayout.LayoutParams(mp, ctx.dpi(44)).also {
                it.setMargins(ctx.dpi(16), ctx.dpi(8), ctx.dpi(16), ctx.dpi(4))
            })
            if (downloading && downloadProgress.isNotBlank()) {
                downloadStatusTv = TextView(ctx).apply {
                    text = downloadProgress
                    textSize = 12f
                    setTextColor(UiTheme.faint)
                    setPadding(ctx.dpi(16), ctx.dpi(4), ctx.dpi(16), 0)
                }
                content.addView(downloadStatusTv, LinearLayout.LayoutParams(mp, wc))
            } else {
                downloadStatusTv = null
            }
        }

        when {
            detailLoading -> {
                content.addView(bodyText("Loading chapters from ${sourceName(book.sourceId)}…"),
                    LinearLayout.LayoutParams(mp, wc))
                repeat(5) {
                    val placeholder = FrameLayout(ctx).apply {
                        addView(View(ctx).apply {
                            background = Glass.solid(ctx, UiTheme.surfaceHigh, 4)
                        }, FrameLayout.LayoutParams(ctx.dpi(160), ctx.dpi(12), Gravity.CENTER_VERTICAL).also {
                            it.marginStart = ctx.dpi(16)
                        })
                    }
                    content.addView(placeholder, LinearLayout.LayoutParams(mp, ctx.dpi(48)))
                    content.addView(divider(16))
                }
            }
            detailError.isNotBlank() -> content.addView(emptyState(
                "Could not load chapters",
                detailError,
                "Try again", topPadDp = 16
            ) { openDetail(book) }, LinearLayout.LayoutParams(mp, wc))
            else -> {
                val orderRow = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(ctx.dpi(16), ctx.dpi(4), ctx.dpi(4), 0)
                    addView(TextView(ctx).apply {
                        text = "${detailChapters.size} chapters"
                        textSize = 13f
                        setTextColor(UiTheme.dim)
                    }, LinearLayout.LayoutParams(0, wc, 1f))
                    addView(TextView(ctx).apply {
                        text = if (latestFirst) "Latest first" else "First chapter first"
                        textSize = 13f
                        typeface = bold
                        setTextColor(UiTheme.accent)
                        gravity = Gravity.CENTER
                        setPadding(ctx.dpi(12), 0, ctx.dpi(12), 0)
                        background = Glass.ripple(ctx, null, 8)
                        isClickable = true
                        setOnClickListener { latestFirst = !latestFirst; render() }
                    }, LinearLayout.LayoutParams(wc, ctx.dpi(44)))
                }
                content.addView(orderRow, LinearLayout.LayoutParams(mp, wc))
                val indices = detailChapters.indices.toList()
                    .let { if (latestFirst) it.reversed() else it }
                indices.forEach { i ->
                    val chapter = detailChapters[i]
                    val isLastRead = entry != null && entry.lastChapterUrl == chapter.url
                    val row = LinearLayout(ctx).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        minimumHeight = ctx.dpi(48)
                        setPadding(ctx.dpi(16), ctx.dpi(2), ctx.dpi(16), ctx.dpi(2))
                        isClickable = true
                        background = Glass.ripple(ctx, null, 8)
                        addView(TextView(ctx).apply {
                            text = chapter.title
                            textSize = 14f
                            setTextColor(if (isLastRead) UiTheme.accent else UiTheme.text)
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                        }, LinearLayout.LayoutParams(0, wc, 1f))
                        if (isLastRead) {
                            addView(TextView(ctx).apply {
                                text = "Last read"
                                textSize = 11f
                                typeface = bold
                                setTextColor(UiTheme.accent)
                            }, LinearLayout.LayoutParams(wc, wc).also { it.marginEnd = ctx.dpi(10) })
                        }
                        val isDownloaded = chapter.url in detailDownloaded
                        addView(TextView(ctx).apply {
                            text = if (isDownloaded) "Saved ✓" else "Download"
                            textSize = 12f
                            typeface = bold
                            setTextColor(if (isDownloaded) UiTheme.accent else UiTheme.dim)
                            gravity = Gravity.CENTER
                            minWidth = ctx.dpi(44)
                            setPadding(ctx.dpi(8), 0, 0, 0)
                            background = Glass.ripple(ctx, null, 8)
                            isClickable = true
                            setOnClickListener {
                                if (isDownloaded) {
                                    AlertDialog.Builder(ctx)
                                        .setTitle("Delete download?")
                                        .setMessage("“${chapter.title}” will be removed from this phone.")
                                        .setPositiveButton("Delete") { _, _ ->
                                            ChapterDownloads.delete(ctx, book.sourceId, chapter.url)
                                            detailDownloaded = ChapterDownloads
                                                .downloadedChapterUrls(ctx, book.sourceId, book.url)
                                            render()
                                        }
                                        .setNegativeButton("Cancel", null)
                                        .show()
                                } else {
                                    downloadChapters(book, listOf(chapter))
                                }
                            }
                        }, LinearLayout.LayoutParams(wc, ctx.dpi(44)))
                        setOnClickListener { openChapter(book, i) }
                    }
                    content.addView(row, LinearLayout.LayoutParams(mp, wc))
                    content.addView(divider(16))
                }
            }
        }
        content.addView(View(ctx), LinearLayout.LayoutParams(1, ctx.dpi(16)))
    }

    private fun downloadNextTen(book: SourceBook) {
        val entry = SourceStore.libraryEntry(ctx, book)
        val startIdx = if (entry != null && entry.lastChapterUrl.isNotBlank())
            detailChapters.indexOfFirst { it.url == entry.lastChapterUrl } else -1
        val from = if (startIdx >= 0) startIdx else 0
        val run = detailChapters.drop(from)
            .filter { it.url !in detailDownloaded }
            .take(10)
        if (run.isEmpty()) {
            toast("Nothing to download here")
            return
        }
        downloadChapters(book, run)
    }

    private fun downloadChapters(book: SourceBook, chapters: List<SourceChapter>) {
        val source = SourceStore.byId(ctx, book.sourceId)
        if (source == null) {
            toast("This book's extension is not installed")
            return
        }
        if (downloading) {
            toast("A download is already running")
            return
        }
        downloading = true
        downloadProgress = "0 of ${chapters.size} downloaded"
        render()
        toast("Downloading ${chapters.size} chapter(s)…")
        ChapterDownloads.downloadRun(ctx, source, book, chapters,
            progress = { doneCount, total ->
                downloadProgress = "$doneCount of $total downloaded"
                if (section == Section.DETAIL && detailBook?.url == book.url) {
                    detailDownloaded = ChapterDownloads
                        .downloadedChapterUrls(ctx, book.sourceId, book.url)
                    downloadStatusTv?.text = downloadProgress
                    if (doneCount == total) render(preserveScroll = true)
                }
            },
            done = { ok, failed ->
                downloading = false
                downloadProgress = ""
                detailDownloaded = ChapterDownloads
                    .downloadedChapterUrls(ctx, book.sourceId, book.url)
                toast(
                    if (failed == 0) "Downloaded $ok chapter(s). They open offline."
                    else "Downloaded $ok, failed $failed"
                )
                if (section == Section.DETAIL) render(preserveScroll = true)
            })
    }

    private fun openChapter(book: SourceBook, index: Int) {
        val source = SourceStore.byId(ctx, book.sourceId)
        if (source == null) {
            toast("This book's extension is not installed")
            return
        }
        if (index !in detailChapters.indices) return
        onOpenChapter(source, book, detailChapters, index)
    }

    // ---------------------------------------------------------------- add source

    private fun addSourceDialog() {
        val input = EditText(ctx).apply {
            hint = "{\n  \"name\": \"My Site\",\n  \"kind\": \"NOVEL\",\n  \"baseUrl\": \"https://example.com/\",\n  \"searchUrl\": \"https://example.com/search?q={query}\"\n}"
            minLines = 8
            gravity = Gravity.TOP
            textSize = 13f
        }
        AlertDialog.Builder(ctx)
            .setTitle("Add extension")
            .setMessage(
                "Paste an extension script as JSON. name, kind (NOVEL or WEBTOON), baseUrl and searchUrl " +
                    "are enough for many sites; scriptSearch, scriptChapters and scriptPages can be added " +
                    "for sites that need custom handling."
            )
            .setView(input)
            .setPositiveButton("Add") { _, _ -> installSourceJson(input.text.toString()) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun addSourceFromUrlDialog() {
        val input = EditText(ctx).apply {
            hint = "https://example.com/my-extension.json"
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        }
        AlertDialog.Builder(ctx)
            .setTitle("Add extension from URL")
            .setMessage("The address of an extension script file (JSON). It will be downloaded and installed.")
            .setView(input)
            .setPositiveButton("Download") { _, _ ->
                val url = input.text.toString().trim()
                if (!url.startsWith("http")) {
                    toast("Enter a valid address")
                    return@setPositiveButton
                }
                toast("Downloading extension…")
                Thread {
                    val text = try {
                        val c = URL(url).openConnection() as HttpURLConnection
                        c.connectTimeout = 12000
                        c.readTimeout = 12000
                        c.instanceFollowRedirects = true
                        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14; Mobile)")
                        if (c.responseCode != 200) null
                        else c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
                    } catch (_: Exception) { null }
                    Handler(Looper.getMainLooper()).post {
                        if (text == null) toast("Download failed")
                        else installSourceJson(text)
                    }
                }.start()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun installSourceJson(text: String) {
        val source = try {
            val o = JSONObject(text.trim())
            if (o.optString("id").isBlank()) {
                val slug = o.optString("name").lowercase()
                    .replace(Regex("[^a-z0-9]+"), "-").trim('-')
                o.put("id", "user-" + slug.ifBlank { System.currentTimeMillis().toString() })
            }
            o.put("builtin", false)
            SourceDef.fromJson(o)
        } catch (_: Exception) { null }
        if (source == null) {
            toast("That script could not be read. Check the JSON and try again.")
            return
        }
        val host = try { Uri.parse(source.baseUrl).host } catch (_: Exception) { null }
        if (ScriptCore.isProtectedHost(host)) {
            toast("Chatbot and login sites cannot be extensions")
            return
        }
        SourceStore.addUserSource(ctx, source)
        kind = source.kind
        storeKind()
        section = Section.EXTENSIONS
        refreshKindTabs()
        render()
        toast("${source.name} installed")
    }
}
