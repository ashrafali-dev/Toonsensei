package com.ashraf.novelstudio

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.text.Editable
import android.text.TextWatcher
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.TextUtils
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/** Cover thumbnails for library/search rows: memory cache, fetched off the main thread. */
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
                // WEBTOON covers need a webtoons.com Referer or the CDN refuses.
                if (url.contains("pstatic.net") || url.contains("webtoon-phinf"))
                    c.setRequestProperty("Referer", "https://www.webtoons.com/")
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
 * Extensions home, Mihon-style: a plain top app bar, thin Novel | Webtoon
 * underline tabs, a slim search field that only searches the enabled
 * extension sources (never Google), cover grids for books, and a small
 * icon+label bottom navigation bar (Updates / Library / Extensions /
 * Workspace). This is the only screen without the reading dock; opening a
 * chapter brings the dock back (see MainActivity.openExtChapter).
 *
 * Accent is restrained: it colours selected icons/labels, tab underlines and
 * small text actions only -- no full-width accent-filled buttons. No
 * animation anywhere; every state change applies immediately.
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
    // System sans (Roboto) only, forced -- no decorative font on this screen.
    private val bold: Typeface = Typeface.create("sans-serif", Typeface.BOLD)
    private val medium: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val regular: Typeface = Typeface.create("sans-serif", Typeface.NORMAL)

    // Design spec colours (this screen only; the dock/reader keep UiTheme).
    private val cBg = 0xFF111318.toInt()
    private val cSheet = 0xFF1B1E24.toInt()
    private val cContainer = 0xFF22262F.toInt()
    private val cOutline = 0xFF2A2E36.toInt()
    private val cAccent = 0xFF8AB4F8.toInt()
    private val cIndicator = 0xFF2A3448.toInt()
    private val cText = 0xFFE3E2E6.toInt()
    private val cMuted = 0xFF9AA0A6.toInt()

    /** Pressed state: instant background change, no ripple. */
    private fun pressedBg(radiusDp: Int = 8, normal: Int = 0): StateListDrawable =
        StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed),
                Glass.solid(ctx, cContainer, radiusDp))
            addState(intArrayOf(), if (normal != 0) Glass.solid(ctx, normal, radiusDp)
                else Glass.solid(ctx, 0, radiusDp))
        }

    private var kind = SourceKind.NOVEL
    private var section = Section.BROWSE
    private var returnSection = Section.BROWSE
    private var browseLatest = false
    private var browseSections: List<BrowseSection> = emptyList()
    private var browseKey = ""
    private var detailBook: SourceBook? = null
    private var detailChapters: List<SourceChapter> = emptyList()
    private var detailLoading = false
    private var detailError = ""
    private var latestFirst = true
    private var searchToken = 0
    private var checkingUpdates = false
    private var detailDownloaded: Set<String> = emptySet()
    private var downloading = false
    private var autoCheckDone = false

    private val content = LinearLayout(ctx)
    private val scroll = ScrollView(ctx)
    private val searchInput = EditText(ctx)
    private val headerTitle = TextView(ctx)
    private val kindNovelTab = LinearLayout(ctx)
    private val kindWebtoonTab = LinearLayout(ctx)
    // Section tabs (Updates/Library/Browse/Extensions), rebuilt on refresh.
    private val sectionTabRow = LinearLayout(ctx)
    // Bottom nav: Extensions is this screen (selected), Workspace leaves it.
    private var bottomExtPill: FrameLayout? = null
    private var browseExpanded = HashSet<String>()

    init {
        isClickable = true
        setBackgroundColor(cBg)
        val root = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        root.addView(header(), LinearLayout.LayoutParams(mp, ctx.dpi(56)))
        root.addView(kindTabs(), LinearLayout.LayoutParams(mp, wc))
        root.addView(sectionTabs(), LinearLayout.LayoutParams(mp, ctx.dpi(48)))
        root.addView(searchBar(), LinearLayout.LayoutParams(mp, wc))
        root.addView(hairline(), LinearLayout.LayoutParams(mp, ctx.dpi(1)))
        content.orientation = LinearLayout.VERTICAL
        scroll.isVerticalScrollBarEnabled = false
        scroll.overScrollMode = OVER_SCROLL_NEVER
        scroll.addView(content, ViewGroup.LayoutParams(mp, wc))
        root.addView(scroll, LinearLayout.LayoutParams(mp, 0, 1f))
        root.addView(bottomBar(), LinearLayout.LayoutParams(mp, wc))
        addView(root, FrameLayout.LayoutParams(mp, mp))
    }

    // ---------------------------------------------------------------- chrome

    private fun hairline(): View = View(ctx).apply { setBackgroundColor(cOutline) }

    private fun header(): View {
        headerTitle.apply {
            text = "Browse"
            textSize = 22f
            typeface = medium
            setTextColor(cText)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val menu = ImageView(ctx).apply {
            setImageDrawable(IconDrawable(Ic.DOTS, cMuted))
            setPadding(ctx.dpi(12), ctx.dpi(12), ctx.dpi(12), ctx.dpi(12))
            background = pressedBg(24)
            contentDescription = "Menu"
            isClickable = true
            setOnClickListener { onMenu() }
        }
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.dpi(16), 0, ctx.dpi(4), 0)
            addView(headerTitle, LinearLayout.LayoutParams(0, wc, 1f))
            addView(menu, LinearLayout.LayoutParams(ctx.dpi(48), ctx.dpi(48)))
        }
    }

    /** One half of the Novel|Webtoon segmented control. */
    private fun kindTab(tab: LinearLayout, label: String, selected: Boolean, onClick: () -> Unit) {
        tab.removeAllViews()
        tab.orientation = LinearLayout.VERTICAL
        tab.gravity = Gravity.CENTER
        tab.isClickable = true
        tab.background = if (selected) Glass.solid(ctx, cIndicator, 20)
            else pressedBg(20)
        tab.addView(TextView(ctx).apply {
            text = label
            textSize = 14f
            typeface = medium
            gravity = Gravity.CENTER
            setTextColor(if (selected) cAccent else cMuted)
        }, LinearLayout.LayoutParams(mp, wc))
        tab.setOnClickListener { onClick() }
    }

    private fun kindTabs(): View {
        val seg = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            background = Glass.solid(ctx, 0, 20, cOutline, 1)
            setPadding(ctx.dpi(2), ctx.dpi(2), ctx.dpi(2), ctx.dpi(2))
        }
        seg.addView(kindNovelTab, LinearLayout.LayoutParams(0, mp, 1f))
        seg.addView(kindWebtoonTab, LinearLayout.LayoutParams(0, mp, 1f))
        refreshKindTabs()
        return FrameLayout(ctx).apply {
            setPadding(ctx.dpi(12), ctx.dpi(4), ctx.dpi(12), ctx.dpi(8))
            addView(seg, FrameLayout.LayoutParams(mp, ctx.dpi(40)))
        }
    }

    /** Section tabs: text only, 48dp, selected gets a 3dp accent underline. */
    private fun sectionTabs(): View {
        sectionTabRow.orientation = LinearLayout.HORIZONTAL
        refreshSectionTabs()
        return sectionTabRow
    }

    private fun refreshSectionTabs() {
        sectionTabRow.removeAllViews()
        val selected = when (section) {
            Section.DETAIL, Section.SEARCH -> returnSection
            else -> section
        }
        val updateCount = SourceStore.library(ctx).count { it.newCount > 0 }
        listOf(
            Section.UPDATES to "Updates", Section.LIBRARY to "Library",
            Section.BROWSE to "Browse", Section.EXTENSIONS to "Extensions"
        ).forEach { (sec, text) ->
            val on = sec == selected
            val tab = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                isClickable = true
                background = pressedBg(0)
                addView(TextView(ctx).apply {
                    this.text = if (sec == Section.UPDATES && updateCount > 0)
                        "$text  $updateCount" else text
                    textSize = 14f
                    typeface = medium
                    gravity = Gravity.CENTER
                    setTextColor(if (on) cText else cMuted)
                }, LinearLayout.LayoutParams(mp, 0, 1f).also {
                    it.topMargin = ctx.dpi(14)
                })
                addView(View(ctx).apply {
                    setBackgroundColor(if (on) cAccent else 0)
                }, LinearLayout.LayoutParams(mp, ctx.dpi(3)))
                setOnClickListener { section = sec; render() }
            }
            sectionTabRow.addView(tab, LinearLayout.LayoutParams(0, mp, 1f))
        }
    }

    private fun refreshKindTabs() {
        kindTab(kindNovelTab, "Novel", kind == SourceKind.NOVEL) {
            kind = SourceKind.NOVEL
            if (section == Section.DETAIL || section == Section.SEARCH) section = Section.BROWSE
            refreshKindTabs(); render()
        }
        kindTab(kindWebtoonTab, "Webtoon", kind == SourceKind.WEBTOON) {
            kind = SourceKind.WEBTOON
            if (section == Section.DETAIL || section == Section.SEARCH) section = Section.BROWSE
            refreshKindTabs(); render()
        }
    }

    private fun searchBar(): View {
        val icon = ImageView(ctx).apply {
            setImageDrawable(IconDrawable(Ic.SEARCH, cMuted))
        }
        val clear = ImageView(ctx).apply {
            setImageDrawable(IconDrawable(Ic.CLOSE, cMuted))
            setPadding(ctx.dpi(8), ctx.dpi(8), ctx.dpi(8), ctx.dpi(8))
            background = pressedBg(18)
            contentDescription = "Clear search"
            isClickable = true
            visibility = View.GONE
            setOnClickListener { searchInput.setText("") }
        }
        searchInput.apply {
            hint = "Search in extensions"
            setHintTextColor(cMuted)
            setTextColor(cText)
            textSize = 15f
            typeface = regular
            background = null
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setPadding(0, 0, 0, 0)
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEARCH) { submitSearch(); true } else false
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(c: CharSequence?, a: Int, b: Int, d: Int) {}
                override fun onTextChanged(c: CharSequence?, a: Int, b: Int, d: Int) {
                    clear.visibility = if (c.isNullOrEmpty()) View.GONE else View.VISIBLE
                }
                override fun afterTextChanged(c: Editable?) {}
            })
        }
        val bar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.dpi(16), 0, ctx.dpi(8), 0)
            background = Glass.solid(ctx, cContainer, 24)
            addView(icon, LinearLayout.LayoutParams(ctx.dpi(20), ctx.dpi(20)).also { it.marginEnd = ctx.dpi(10) })
            addView(searchInput, LinearLayout.LayoutParams(0, wc, 1f))
            addView(clear, LinearLayout.LayoutParams(ctx.dpi(36), ctx.dpi(36)))
        }
        return FrameLayout(ctx).apply {
            setPadding(ctx.dpi(16), ctx.dpi(8), ctx.dpi(16), ctx.dpi(12))
            addView(bar, FrameLayout.LayoutParams(mp, ctx.dpi(48)))
        }
    }

    /**
     * Bottom navigation, 64dp: Extensions (compass, this screen, selected
     * behind a 64x32dp rounded indicator) | Workspace (browser, leaves
     * this screen, never selected). 24dp icon + 12sp label.
     */
    private fun bottomBar(): View {
        val bar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(cSheet)
        }
        val ext = bottomItem("Extensions", Ic.GLOBE, selected = true) { render() }
        bottomExtPill = ext.second
        bar.addView(ext.first, LinearLayout.LayoutParams(0, mp, 1f))
        val work = bottomItem("Workspace", Ic.HOME, selected = false) {
            hideKeyboard(); onWorkspace()
        }
        bar.addView(work.first, LinearLayout.LayoutParams(0, mp, 1f))
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(hairline(), LinearLayout.LayoutParams(mp, ctx.dpi(1)))
            addView(bar, LinearLayout.LayoutParams(mp, ctx.dpi(64)))
        }
    }

    private fun bottomItem(
        label: String, ic: Ic, selected: Boolean, onClick: () -> Unit
    ): Pair<View, FrameLayout> {
        val icon = ImageView(ctx).apply {
            setImageDrawable(IconDrawable(ic, if (selected) cAccent else cMuted))
        }
        val pill = FrameLayout(ctx).apply {
            if (selected) background = Glass.solid(ctx, cIndicator, 16)
            addView(icon, FrameLayout.LayoutParams(ctx.dpi(24), ctx.dpi(24), Gravity.CENTER))
        }
        val item = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            isClickable = true
            background = pressedBg(0)
            setPadding(0, ctx.dpi(8), 0, ctx.dpi(6))
            addView(pill, LinearLayout.LayoutParams(ctx.dpi(64), ctx.dpi(32)))
            addView(TextView(ctx).apply {
                text = label
                textSize = 12f
                typeface = medium
                gravity = Gravity.CENTER
                setTextColor(if (selected) cText else cMuted)
                setPadding(0, ctx.dpi(2), 0, 0)
            }, LinearLayout.LayoutParams(wc, wc))
            setOnClickListener { onClick() }
        }
        return item to pill
    }

    /** Refresh the top-bar title and the section-tab selection. */
    private fun refreshChrome() {
        headerTitle.text = when (section) {
            Section.BROWSE -> "Browse"
            Section.UPDATES -> "Updates"
            Section.LIBRARY -> "Library"
            Section.EXTENSIONS -> "Extensions"
            Section.SEARCH -> "Search"
            Section.DETAIL -> detailBook?.title ?: "Library"
        }
        refreshSectionTabs()
    }

    fun hideKeyboard() {
        val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(windowToken, 0)
        searchInput.clearFocus()
    }

    // ---------------------------------------------------------------- helpers

    private fun toast(m: String) = Toast.makeText(ctx, m, Toast.LENGTH_SHORT).show()

    /** Section heading: sentence case, quiet, on the 16dp page margin. */
    private fun label(t: String): TextView = TextView(ctx).apply {
        text = t
        textSize = 13f
        setTextColor(UiTheme.dim)
        typeface = bold
        setPadding(ctx.dpi(16), ctx.dpi(20), ctx.dpi(16), ctx.dpi(8))
    }

    private fun emptyText(t: String): TextView = TextView(ctx).apply {
        text = t
        textSize = 14f
        setTextColor(UiTheme.dim)
        setPadding(ctx.dpi(16), ctx.dpi(12), ctx.dpi(16), ctx.dpi(12))
        setLineSpacing(0f, 1.4f)
    }

    /**
     * Centred empty state (icon, one line, one quiet explanation) so an empty
     * section reads as an invitation instead of blank black space.
     */
    internal fun emptyState(ic: Ic, title: String, body: String): View =
        LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(ctx.dpi(32), ctx.dpi(56), ctx.dpi(32), ctx.dpi(56))
            addView(ImageView(ctx).apply {
                setImageDrawable(IconDrawable(ic, UiTheme.faint))
            }, LinearLayout.LayoutParams(ctx.dpi(44), ctx.dpi(44)))
            addView(TextView(ctx).apply {
                text = title
                textSize = 16f
                typeface = medium
                setTextColor(UiTheme.text)
                gravity = Gravity.CENTER
                setPadding(0, ctx.dpi(14), 0, 0)
            })
            addView(TextView(ctx).apply {
                text = body
                textSize = 13f
                setTextColor(UiTheme.dim)
                gravity = Gravity.CENTER
                setLineSpacing(0f, 1.4f)
                setPadding(0, ctx.dpi(6), 0, 0)
            })
        }

    /** Cover with rounded, clipped corners. The caller sets its size. */
    internal fun coverView(book: SourceBook): View {
        val frame = FrameLayout(ctx)
        frame.background = GradientDrawable().apply {
            setColor(UiTheme.surfaceHigh)
            cornerRadius = ctx.dpf(8)
        }
        frame.clipToOutline = true
        frame.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, ctx.dpf(8))
            }
        }
        val letter = TextView(ctx).apply {
            text = book.title.trim().take(1).uppercase().ifBlank { "?" }
            textSize = 20f
            typeface = bold
            setTextColor(UiTheme.accent)
            gravity = Gravity.CENTER
        }
        val img = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = View.GONE
        }
        frame.addView(letter, FrameLayout.LayoutParams(mp, mp))
        frame.addView(img, FrameLayout.LayoutParams(mp, mp))
        if (book.cover.isNotBlank()) {
            CoverLoader.load(book.cover) { bmp ->
                if (bmp != null) {
                    img.setImageBitmap(bmp)
                    img.visibility = View.VISIBLE
                    letter.visibility = View.GONE
                }
            }
        }
        return frame
    }

    private fun bookRow(book: SourceBook, sub: String, badge: String = ""): View {
        val title = TextView(ctx).apply {
            text = book.title
            textSize = 15f
            typeface = medium
            setTextColor(UiTheme.text)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        val subTv = TextView(ctx).apply {
            text = sub
            textSize = 12f
            setTextColor(cMuted)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, ctx.dpi(3), 0, 0)
        }
        val texts = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(title)
            addView(subTv)
        }
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.dpi(16), ctx.dpi(8), ctx.dpi(16), ctx.dpi(8))
            isClickable = true
            background = pressedBg(8)
            addView(coverView(book),
                LinearLayout.LayoutParams(ctx.dpi(46), ctx.dpi(64)).also { it.marginEnd = ctx.dpi(12) })
            addView(texts, LinearLayout.LayoutParams(0, wc, 1f))
            if (badge.isNotBlank()) {
                addView(TextView(ctx).apply {
                    text = badge
                    textSize = 12f
                    typeface = bold
                    setTextColor(UiTheme.accent)
                    gravity = Gravity.CENTER
                    setPadding(ctx.dpi(8), ctx.dpi(3), ctx.dpi(8), ctx.dpi(3))
                    background = Glass.solid(ctx, 0x2E8AB4F8, 10)
                }, LinearLayout.LayoutParams(wc, wc).also { it.marginStart = ctx.dpi(8) })
            }
            setOnClickListener { openDetail(book) }
        }
        return row
    }

    /**
     * Cover grid, three across, Mihon-library style: 2:3 cover, title under
     * it (two lines), one quiet sub-line, optional small badge on the cover.
     *
     * This is the shared book-feed structure: Library, Updates and search
     * results render through it, and a Browse feed can drop its books in the
     * same way -- pass (book, sub-line, badge) triples and a click handler.
     */
    internal fun bookGrid(
        items: List<Triple<SourceBook, String, String>>,
        onClick: (SourceBook) -> Unit = { openDetail(it) }
    ): View {
        val grid = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.dpi(16), ctx.dpi(4), ctx.dpi(16), ctx.dpi(8))
        }
        // Cover height from the real column width, so covers stay 2:3.
        val colW = (ctx.resources.displayMetrics.widthPixels - ctx.dpi(24) - ctx.dpi(16)) / 3
        val coverH = colW * 3 / 2
        items.chunked(3).forEach { rowItems ->
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            rowItems.forEachIndexed { i, (book, sub, badge) ->
                row.addView(coverCard(book, sub, badge, coverH) { onClick(book) },
                    LinearLayout.LayoutParams(0, wc, 1f).also {
                        if (i < 2) it.marginEnd = ctx.dpi(8)
                    })
            }
            repeat(3 - rowItems.size) { i ->
                row.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f).also {
                    if (rowItems.size + i < 2) it.marginEnd = ctx.dpi(8)
                })
            }
            grid.addView(row, LinearLayout.LayoutParams(mp, wc).also { it.bottomMargin = ctx.dpi(12) })
        }
        return grid
    }

    private fun coverCard(
        book: SourceBook,
        sub: String,
        badge: String,
        coverHeightPx: Int,
        onClick: () -> Unit
    ): View {
        val coverBox = FrameLayout(ctx)
        coverBox.addView(coverView(book), FrameLayout.LayoutParams(mp, coverHeightPx))
        if (badge.isNotBlank()) {
            coverBox.addView(TextView(ctx).apply {
                text = badge
                textSize = 11f
                typeface = bold
                setTextColor(UiTheme.onAccent)
                gravity = Gravity.CENTER
                setPadding(ctx.dpi(6), ctx.dpi(2), ctx.dpi(6), ctx.dpi(2))
                background = Glass.accent(ctx, 8)
            }, FrameLayout.LayoutParams(wc, wc, Gravity.TOP or Gravity.END).also {
                it.setMargins(0, ctx.dpi(6), ctx.dpi(6), 0)
            })
        }
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            background = pressedBg(8)
            addView(coverBox, LinearLayout.LayoutParams(mp, wc))
            addView(TextView(ctx).apply {
                text = book.title
                textSize = 13f
                typeface = medium
                setTextColor(UiTheme.text)
                maxLines = 2
                minLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setLineSpacing(0f, 1.25f)
                setPadding(0, ctx.dpi(6), 0, 0)
            })
            if (sub.isNotBlank()) {
                addView(TextView(ctx).apply {
                    text = sub
                    textSize = 11f
                    setTextColor(cMuted)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(0, ctx.dpi(2), 0, 0)
                })
            }
            setOnClickListener { onClick() }
        }
    }

    /** 52x32dp switch: track + thumb, instant state change, no animation. */
    private fun switchView(on: Boolean, onToggle: () -> Unit): View {
        val thumb = View(ctx).apply {
            background = Glass.solid(ctx, if (on) cAccent else cMuted, 12)
        }
        return FrameLayout(ctx).apply {
            background = Glass.solid(ctx, if (on) cIndicator else cContainer, 16,
                if (on) 0 else cOutline, 1)
            isClickable = true
            contentDescription = if (on) "On" else "Off"
            addView(thumb, FrameLayout.LayoutParams(ctx.dpi(24), ctx.dpi(24),
                Gravity.CENTER_VERTICAL or if (on) Gravity.END else Gravity.START).also {
                it.marginStart = ctx.dpi(4); it.marginEnd = ctx.dpi(4)
            })
            setOnClickListener { onToggle() }
        }.also { it.layoutParams = LinearLayout.LayoutParams(ctx.dpi(52), ctx.dpi(32)) }
    }

    private fun sourceName(id: String): String =
        SourceStore.byId(ctx, id)?.name ?: id

    // ---------------------------------------------------------------- sections

    fun refresh() = render()

    /** Called once when the app opens: library new chapters land in Updates. */
    fun autoCheckUpdates() {
        if (autoCheckDone) return
        autoCheckDone = true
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
            render()
        }
    }

    private fun render() {
        refreshChrome()
        val keepScrollY = if (section == Section.BROWSE) scroll.scrollY else 0
        content.removeAllViews()
        when (section) {
            Section.BROWSE -> renderBrowse()
            Section.UPDATES -> renderUpdates()
            Section.LIBRARY -> renderLibrary()
            Section.EXTENSIONS -> renderExtensions()
            Section.SEARCH -> { /* search fills content itself */ }
            Section.DETAIL -> renderDetail()
        }
        when {
            // Browse re-renders as each source answers; keep the reader's place.
            section == Section.BROWSE && keepScrollY > 0 ->
                scroll.post { scroll.scrollTo(0, keepScrollY) }
            section != Section.SEARCH -> scroll.scrollTo(0, 0)
        }
    }

    // ---------------------------------------------------------------- browse

    /**
     * Start loading the current kind+feed if it is not already loaded or
     * loading. Returns true when a load started (its first snapshot
     * re-renders Browse, so the caller should stop drawing).
     */
    private fun ensureBrowse(force: Boolean = false): Boolean {
        val key = "$kind|$browseLatest"
        if (!force && browseKey == key) return false
        browseKey = key
        BrowseFeedLoader.load(ctx, kind, browseLatest, force) { sections ->
            if (browseKey != key) return@load
            browseSections = sections
            if (section == Section.BROWSE) render()
        }
        return true
    }

    private fun renderBrowse() {
        if (ensureBrowse()) return
        // Popular | Latest underline toggle + Refresh, same quiet style as
        // the Novel|Webtoon tabs. Plain state changes, no animation.
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.dpi(16), ctx.dpi(12), ctx.dpi(16), ctx.dpi(2))
        }
        listOf(false to "Popular", true to "Latest").forEach { (latest, text) ->
            val selected = browseLatest == latest
            val tab = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                isClickable = true
                background = pressedBg(8)
                addView(TextView(ctx).apply {
                    this.text = text
                    textSize = 15f
                    typeface = if (selected) bold else medium
                    setTextColor(if (selected) UiTheme.text else UiTheme.dim)
                    setPadding(0, ctx.dpi(4), 0, ctx.dpi(6))
                }, LinearLayout.LayoutParams(wc, wc))
                addView(View(ctx).apply {
                    setBackgroundColor(if (selected) UiTheme.accent else 0)
                }, LinearLayout.LayoutParams(mp, ctx.dpi(2)))
                setOnClickListener {
                    if (browseLatest != latest) {
                        browseLatest = latest
                        browseSections = emptyList()
                        render()
                    }
                }
            }
            row.addView(tab, LinearLayout.LayoutParams(wc, wc).also { it.marginEnd = ctx.dpi(24) })
        }
        row.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
        row.addView(TextView(ctx).apply {
            text = "Refresh"
            textSize = 14f
            typeface = medium
            setTextColor(UiTheme.accent)
            setPadding(ctx.dpi(10), ctx.dpi(6), ctx.dpi(2), ctx.dpi(6))
            background = pressedBg(8)
            isClickable = true
            setOnClickListener { ensureBrowse(force = true) }
        }, LinearLayout.LayoutParams(wc, wc))
        content.addView(row, LinearLayout.LayoutParams(mp, wc))

        if (browseSections.isEmpty()) {
            content.addView(emptyState(
                Ic.GLOBE, "Nothing to browse yet",
                "No ${if (kind == SourceKind.NOVEL) "novel" else "webtoon"} extension is switched on. " +
                    "Install or switch one on in Extensions, and its popular books will show up here."
            ), LinearLayout.LayoutParams(mp, wc))
            return
        }
        browseSections.forEach { browseSection ->
            content.addView(label(browseSection.headerText()))
            when {
                browseSection.books.isNotEmpty() -> {
                    if (browseSection.message.isNotBlank()) {
                        content.addView(emptyText(browseSection.message))
                    }
                    val expanded = browseSection.source.id in browseExpanded
                    val shown = if (expanded) browseSection.books
                        else browseSection.books.take(6)
                    content.addView(bookGrid(shown.map { book ->
                        Triple(book, browseSection.source.name, "")
                    }), LinearLayout.LayoutParams(mp, wc))
                    if (browseSection.books.size > 6) {
                        content.addView(TextView(ctx).apply {
                            text = if (expanded) "See less" else "See all"
                            textSize = 14f
                            typeface = medium
                            setTextColor(cAccent)
                            setPadding(ctx.dpi(12), ctx.dpi(8), ctx.dpi(12), ctx.dpi(8))
                            background = pressedBg(8)
                            isClickable = true
                            setOnClickListener {
                                if (expanded) browseExpanded.remove(browseSection.source.id)
                                else browseExpanded.add(browseSection.source.id)
                                render()
                            }
                        }, LinearLayout.LayoutParams(wc, wc))
                    }
                }
                browseSection.status == BrowseStatus.LOADING -> {
                    // Static placeholder cells while a source loads. No animation.
                    val cells = LinearLayout(ctx).apply {
                        orientation = LinearLayout.HORIZONTAL
                        setPadding(ctx.dpi(12), ctx.dpi(2), ctx.dpi(12), ctx.dpi(6))
                    }
                    repeat(3) { i ->
                        cells.addView(FrameLayout(ctx).apply {
                            background = GradientDrawable().apply {
                                setColor(UiTheme.surfaceHigh)
                                cornerRadius = ctx.dpf(8)
                            }
                        }, LinearLayout.LayoutParams(0, ctx.dpi(150), 1f).also {
                            if (i < 2) it.marginEnd = ctx.dpi(8)
                        })
                    }
                    content.addView(cells, LinearLayout.LayoutParams(mp, wc))
                    content.addView(emptyText("Loading books…"))
                }
                else -> content.addView(emptyText(
                    browseSection.message.ifBlank {
                        "No books came back from ${browseSection.source.name}."
                    }
                ))
            }
        }
    }

    private fun continueReadingBlock() {
        val recent = SourceStore.library(ctx)
            .filter { it.kind == kind && it.lastReadAt > 0 && it.lastChapterUrl.isNotBlank() }
            .sortedByDescending { it.lastReadAt }
            .take(5)
        if (recent.isEmpty()) return
        content.addView(label("Continue reading"))
        recent.forEach { e ->
            val row = bookRow(e.toBook(), "Continue: ${e.lastChapterTitle}")
            row.setOnClickListener { continueBook(e) }
            content.addView(row, LinearLayout.LayoutParams(mp, wc))
        }
    }

    private fun continueBook(entry: LibraryEntry) {
        val source = SourceStore.byId(ctx, entry.sourceId)
        if (source == null) {
            toast("This book's extension is not installed")
            return
        }
        toast("⏳ Loading chapters…")
        SourceEngine.chapters(ctx, source, entry.toBook()) { chapters, error ->
            val idx = chapters.indexOfFirst { it.url == entry.lastChapterUrl }
            if (error == null && idx >= 0) {
                onOpenChapter(source, entry.toBook(), chapters, idx)
            } else if (ChapterDownloads.isDownloaded(ctx, entry.sourceId, entry.lastChapterUrl)) {
                // Offline: open the stored chapter on its own.
                val single = listOf(SourceChapter(entry.lastChapterTitle, entry.lastChapterUrl))
                onOpenChapter(source, entry.toBook(), single, 0)
            } else {
                toast("❌ ${error ?: "Could not load the chapter list"}")
            }
        }
    }

    private fun renderUpdates() {
        continueReadingBlock()
        val entries = SourceStore.library(ctx)
            .filter { it.kind == kind }
            .sortedByDescending { it.lastCheckedAt }
        val withNew = entries.filter { it.newCount > 0 }
        val checkBtn = TextView(ctx).apply {
            text = if (checkingUpdates) "Checking for new chapters…" else "Check for new chapters"
            textSize = 14f
            typeface = medium
            gravity = Gravity.CENTER
            setTextColor(UiTheme.accent)
            setPadding(ctx.dpi(14), ctx.dpi(10), ctx.dpi(14), ctx.dpi(10))
            background = Glass.solid(ctx, UiTheme.surface, 12, UiTheme.strokeSoft)
            isClickable = !checkingUpdates
            setOnClickListener { checkUpdates(silent = false) }
        }
        content.addView(checkBtn, LinearLayout.LayoutParams(mp, wc).also {
            it.setMargins(ctx.dpi(16), ctx.dpi(12), ctx.dpi(16), ctx.dpi(2))
        })
        if (entries.isEmpty()) {
            content.addView(emptyState(
                Ic.CLOCK, "Nothing here yet",
                "Browse popular books, open a ${if (kind == SourceKind.NOVEL) "novel" else "webtoon"}, " +
                    "and add it to your Library. New chapters will show up here when the app opens."
            ), LinearLayout.LayoutParams(mp, wc))
            return
        }
        if (withNew.isEmpty()) {
            content.addView(emptyText("No new chapters. Your library is up to date."))
        } else {
            content.addView(label("New chapters"))
            content.addView(bookGrid(withNew.map { e ->
                Triple(e.toBook(), e.latestChapterTitle, "+${e.newCount}")
            }), LinearLayout.LayoutParams(mp, wc))
        }
        val rest = entries.filter { it.newCount == 0 }
        if (rest.isNotEmpty()) {
            content.addView(label("In your library"))
            rest.forEach { e ->
                val sub = when {
                    e.lastChapterTitle.isNotBlank() -> "Last read: ${e.lastChapterTitle}"
                    e.latestChapterTitle.isNotBlank() -> "Latest: ${e.latestChapterTitle}"
                    else -> sourceName(e.sourceId)
                }
                content.addView(bookRow(e.toBook(), sub), LinearLayout.LayoutParams(mp, wc))
            }
        }
    }

    private fun renderLibrary() {
        continueReadingBlock()
        val entries = SourceStore.library(ctx).filter { it.kind == kind }
        if (entries.isEmpty()) {
            content.addView(emptyState(
                Ic.BOOK, "Your ${if (kind == SourceKind.NOVEL) "novel" else "webtoon"} library is empty",
                "Browse popular books or search in extensions, then add a book. It will stay here with its reading position."
            ), LinearLayout.LayoutParams(mp, wc))
            content.addView(TextView(ctx).apply {
                text = "Browse books"
                textSize = 14f
                typeface = medium
                gravity = Gravity.CENTER
                setTextColor(cAccent)
                setPadding(ctx.dpi(20), ctx.dpi(10), ctx.dpi(20), ctx.dpi(10))
                background = Glass.solid(ctx, cIndicator, 20)
                isClickable = true
                setOnClickListener { section = Section.BROWSE; render() }
            }, LinearLayout.LayoutParams(wc, wc).also {
                it.gravity = Gravity.CENTER_HORIZONTAL
            })
            return
        }
        content.addView(label("${entries.size} in library"))
        content.addView(bookGrid(entries.map { e ->
            val sub = when {
                e.lastChapterTitle.isNotBlank() -> "Last read: ${e.lastChapterTitle}"
                e.author.isNotBlank() -> e.author
                else -> sourceName(e.sourceId)
            }
            Triple(e.toBook(), sub, if (e.newCount > 0) "+${e.newCount}" else "")
        }), LinearLayout.LayoutParams(mp, wc))
    }

    private fun renderExtensions() {
        val sources = SourceStore.all(ctx).filter { it.kind == kind }
        content.addView(label("Installed"))
        if (sources.isEmpty()) {
            content.addView(emptyText("No ${if (kind == SourceKind.NOVEL) "novel" else "webtoon"} extensions installed."))
        }
        sources.forEach { source -> content.addView(sourceRow(source), LinearLayout.LayoutParams(mp, wc)) }

        // The extension store: ready-made sources bundled with the app, so
        // the list is visible offline. Installing copies the script into
        // the installed list above, where it can be switched on/off or
        // deleted like any other extension.
        val installedIds = SourceStore.all(ctx).map { it.id }.toSet()
        val available = SourceCatalog.entries(kind).filter { it.id !in installedIds }
        content.addView(label("Available"))
        if (available.isEmpty()) {
            content.addView(emptyText("Every available ${if (kind == SourceKind.NOVEL) "novel" else "webtoon"} extension is already installed."))
        }
        available.forEach { entry ->
            content.addView(catalogRow(entry), LinearLayout.LayoutParams(mp, wc))
        }

        val addBtn = TextView(ctx).apply {
            text = "Add extension (paste script)"
            textSize = 14f
            typeface = bold
            gravity = Gravity.CENTER
            setTextColor(UiTheme.text)
            setPadding(ctx.dpi(14), ctx.dpi(12), ctx.dpi(14), ctx.dpi(12))
            background = Glass.solid(ctx, UiTheme.surface, 12, UiTheme.strokeSoft)
            isClickable = true
            setOnClickListener { addSourceDialog() }
        }
        content.addView(addBtn, LinearLayout.LayoutParams(mp, wc).also {
            it.setMargins(ctx.dpi(16), ctx.dpi(14), ctx.dpi(16), ctx.dpi(8))
        })
        val addUrlBtn = TextView(ctx).apply {
            text = "Add extension from URL"
            textSize = 14f
            typeface = bold
            gravity = Gravity.CENTER
            setTextColor(UiTheme.text)
            setPadding(ctx.dpi(14), ctx.dpi(12), ctx.dpi(14), ctx.dpi(12))
            background = Glass.solid(ctx, UiTheme.surface, 12, UiTheme.strokeSoft)
            isClickable = true
            setOnClickListener { addSourceFromUrlDialog() }
        }
        content.addView(addUrlBtn, LinearLayout.LayoutParams(mp, wc).also {
            it.setMargins(ctx.dpi(16), 0, ctx.dpi(16), ctx.dpi(6))
        })
        content.addView(emptyText(
            "An extension is a small script that knows how to list books, chapters and pages on one site. " +
                "Paste one as JSON, or give the address of a script file to download. " +
                "Scripts only run on their own site, never on chatbot or login pages."
        ))

        content.addView(label("Library"))
        val bgRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.dpi(16), ctx.dpi(10), ctx.dpi(16), ctx.dpi(10))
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
                    setTextColor(cMuted)
                    setPadding(0, ctx.dpi(2), 0, 0)
                })
            }, LinearLayout.LayoutParams(0, wc, 1f))
            val on = UpdateCheckJob.isEnabled(ctx)
            addView(TextView(ctx).apply {
                text = if (on) "ON" else "OFF"
                textSize = 12f
                typeface = bold
                gravity = Gravity.CENTER
                setTextColor(if (on) UiTheme.accent else UiTheme.faint)
                setPadding(ctx.dpi(12), ctx.dpi(6), ctx.dpi(12), ctx.dpi(6))
                background = if (on) Glass.solid(ctx, 0x2E8AB4F8, 10)
                else Glass.solid(ctx, UiTheme.surface, 10, UiTheme.strokeSoft)
                isClickable = true
                setOnClickListener {
                    UpdateCheckJob.setEnabled(ctx, !UpdateCheckJob.isEnabled(ctx))
                    render()
                }
            }, LinearLayout.LayoutParams(wc, wc))
        }
        content.addView(bgRow, LinearLayout.LayoutParams(mp, wc))
        val dlCount = ChapterDownloads.count(ctx)
        if (dlCount > 0) {
            val mb = ChapterDownloads.totalBytes(ctx) / (1024.0 * 1024.0)
            val dlRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(ctx.dpi(16), ctx.dpi(10), ctx.dpi(16), ctx.dpi(10))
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
                    isClickable = true
                    setOnClickListener {
                        AlertDialog.Builder(ctx)
                            .setTitle("Delete all downloads?")
                            .setMessage("Downloaded chapters will be removed from this phone. Your library stays.")
                            .setPositiveButton("Delete") { _, _ ->
                                ChapterDownloads.deleteAll(ctx)
                                render()
                            }
                            .setNegativeButton("Cancel", null)
                            .show()
                    }
                })
            }
            content.addView(dlRow, LinearLayout.LayoutParams(mp, wc))
        }

        // The standalone reader apps the old home screen launched stay reachable.
        content.addView(label("Other readers"))
        listOf(Hub.Part.WEBTOON, Hub.Part.NOVEL).forEach { part ->
            val installed = Hub.installedPackage(ctx, part) != null
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(ctx.dpi(16), ctx.dpi(12), ctx.dpi(16), ctx.dpi(12))
                isClickable = true
                background = pressedBg(8)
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
        }
    }

    private fun catalogRow(entry: SourceCatalog.Entry): View {
        val host = try { Uri.parse(entry.baseUrl).host?.removePrefix("www.") ?: entry.baseUrl }
        catch (_: Exception) { entry.baseUrl }
        val title = TextView(ctx).apply {
            text = entry.name
            textSize = 15f
            typeface = medium
            setTextColor(UiTheme.text)
        }
        val sub = TextView(ctx).apply {
            text = "$host · ${entry.lang.uppercase()} · ${if (entry.kind == SourceKind.NOVEL) "Novel" else "Webtoon"}" +
                if (entry.verified) "" else " · not yet phone-verified"
            textSize = 12f
            setTextColor(cMuted)
            setPadding(0, ctx.dpi(2), 0, 0)
        }
        val texts = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(title)
            addView(sub)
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
            typeface = medium
            gravity = Gravity.CENTER
            setTextColor(cAccent)
            setPadding(ctx.dpi(16), 0, ctx.dpi(16), 0)
            background = Glass.solid(ctx, cIndicator, 16)
            isClickable = true
            setOnClickListener {
                SourceStore.addUserSource(ctx, entry.toSourceDef())
                toast("${entry.name} installed")
                render()
            }
        }
        val iconFrame = FrameLayout(ctx)
        iconFrame.background = GradientDrawable().apply {
            setColor(UiTheme.surfaceHigh)
            cornerRadius = ctx.dpf(8)
        }
        val iconLetter = TextView(ctx).apply {
            text = entry.name.take(1).uppercase()
            textSize = 16f
            typeface = bold
            setTextColor(UiTheme.accent)
            gravity = Gravity.CENTER
        }
        val iconImg = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            visibility = View.GONE
            val pad = ctx.dpi(7)
            setPadding(pad, pad, pad, pad)
        }
        iconFrame.addView(iconLetter, FrameLayout.LayoutParams(mp, mp))
        iconFrame.addView(iconImg, FrameLayout.LayoutParams(mp, mp))
        Favicons.load(ctx, host) { bmp ->
            if (bmp != null) {
                iconImg.setImageBitmap(bmp)
                iconImg.visibility = View.VISIBLE
                iconLetter.visibility = View.GONE
            }
        }
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.dpi(16), 0, ctx.dpi(16), 0)
            addView(iconFrame, LinearLayout.LayoutParams(ctx.dpi(40), ctx.dpi(40)).also { it.marginEnd = ctx.dpi(12) })
            addView(texts, LinearLayout.LayoutParams(0, wc, 1f))
            addView(install, LinearLayout.LayoutParams(wc, ctx.dpi(32)))
        }
        return FrameLayout(ctx).apply {
            addView(row, FrameLayout.LayoutParams(mp, ctx.dpi(64)))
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
                setTextColor(cText)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            addView(TextView(ctx).apply {
                text = "$host · ${source.lang.uppercase()}${if (source.builtin) " · built-in" else ""}"
                textSize = 12f
                setTextColor(cMuted)
                setPadding(0, ctx.dpi(2), 0, 0)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
        }
        val iconFrame = FrameLayout(ctx)
        iconFrame.background = GradientDrawable().apply {
            setColor(cContainer)
            cornerRadius = ctx.dpf(8)
        }
        val iconLetter = TextView(ctx).apply {
            text = source.name.take(1).uppercase()
            textSize = 16f
            typeface = bold
            setTextColor(cAccent)
            gravity = Gravity.CENTER
        }
        val iconImg = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            visibility = View.GONE
            val pad = ctx.dpi(7)
            setPadding(pad, pad, pad, pad)
        }
        iconFrame.addView(iconLetter, FrameLayout.LayoutParams(mp, mp))
        iconFrame.addView(iconImg, FrameLayout.LayoutParams(mp, mp))
        Favicons.load(ctx, host) { bmp ->
            if (bmp != null) {
                iconImg.setImageBitmap(bmp)
                iconImg.visibility = View.VISIBLE
                iconLetter.visibility = View.GONE
            }
        }
        fun confirmDelete() {
            AlertDialog.Builder(ctx)
                .setTitle("Delete ${source.name}?")
                .setMessage("Books from this extension stay in your library, but they cannot be opened or checked until it is added again.")
                .setPositiveButton("Delete") { _, _ ->
                    SourceStore.removeUserSource(ctx, source.id)
                    render()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.dpi(16), 0, ctx.dpi(8), 0)
            background = pressedBg(0)
            addView(iconFrame, LinearLayout.LayoutParams(ctx.dpi(40), ctx.dpi(40)).also { it.marginEnd = ctx.dpi(12) })
            addView(texts, LinearLayout.LayoutParams(0, wc, 1f))
            addView(switchView(source.enabled) {
                SourceStore.setEnabled(ctx, source, !source.enabled)
                render()
            })
            if (!source.builtin) {
                // Delete lives in the overflow (and on long-press), not as a
                // permanent red label in the row.
                addView(ImageView(ctx).apply {
                    setImageDrawable(IconDrawable(Ic.DOTS, cMuted))
                    setPadding(ctx.dpi(10), ctx.dpi(10), ctx.dpi(10), ctx.dpi(10))
                    background = pressedBg(20)
                    contentDescription = "More options for ${source.name}"
                    isClickable = true
                    setOnClickListener { confirmDelete() }
                }, LinearLayout.LayoutParams(ctx.dpi(40), ctx.dpi(40)))
                setOnLongClickListener { confirmDelete(); true }
            }
        }
        return FrameLayout(ctx).apply {
            addView(row, FrameLayout.LayoutParams(mp, ctx.dpi(64)))
        }
    }

    // ---------------------------------------------------------------- search

    private fun submitSearch() {
        val query = searchInput.text.toString().trim()
        if (query.isEmpty()) return
        hideKeyboard()
        val sources = SourceStore.all(ctx).filter { it.kind == kind && it.enabled }
        section = Section.SEARCH
        refreshChrome()
        content.removeAllViews()
        scroll.scrollTo(0, 0)
        val token = ++searchToken
        content.addView(label("Searching extensions for “$query”"))
        if (sources.isEmpty()) {
            content.addView(emptyText(
                "No ${if (kind == SourceKind.NOVEL) "novel" else "webtoon"} extension is switched on. " +
                    "Turn one on in the Extensions section."
            ))
            return
        }
        var remaining = sources.size
        sources.forEach { source ->
            val header = label("${source.name} · Searching…")
            content.addView(header, LinearLayout.LayoutParams(mp, wc))
            SourceEngine.search(ctx, source, query) { books, error ->
                if (token != searchToken) return@search
                remaining--
                header.text = source.name +
                    if (error != null) " · Failed" else " · ${books.size} result${if (books.size == 1) "" else "s"}"
                val insertAt = content.indexOfChild(header) + 1
                if (error != null) {
                    content.addView(emptyText("Could not search ${source.name}: $error"),
                        insertAt, LinearLayout.LayoutParams(mp, wc))
                } else if (books.isEmpty()) {
                    content.addView(emptyText("No results on ${source.name}."),
                        insertAt, LinearLayout.LayoutParams(mp, wc))
                } else {
                    content.addView(bookGrid(books.map { book ->
                        Triple(book, if (book.author.isNotBlank()) book.author else source.name, "")
                    }), insertAt, LinearLayout.LayoutParams(mp, wc))
                }
                if (remaining == 0) {
                    content.addView(emptyText("Search only looks inside your extensions. " +
                        "To search the whole web, use Workspace."),
                        LinearLayout.LayoutParams(mp, wc))
                }
            }
        }
    }

    // ---------------------------------------------------------------- detail

    private fun openDetail(book: SourceBook) {
        if (section != Section.DETAIL) returnSection = section
        detailBook = book
        detailChapters = emptyList()
        detailError = ""
        detailLoading = true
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

    /** Back from a book page to the section list. Returns true if it handled the press. */
    fun handleBack(): Boolean {
        if (section == Section.DETAIL || section == Section.SEARCH) {
            section = returnSection
            render()
            return true
        }
        return false
    }

    private fun renderDetail() {
        val book = detailBook ?: run { section = returnSection; render(); return }
        val back = TextView(ctx).apply {
            text = "‹  Back"
            textSize = 14f
            typeface = bold
            setTextColor(UiTheme.accent)
            setPadding(ctx.dpi(16), ctx.dpi(12), ctx.dpi(16), ctx.dpi(4))
            isClickable = true
            setOnClickListener { section = returnSection; render() }
        }
        content.addView(back, LinearLayout.LayoutParams(mp, wc))

        val title = TextView(ctx).apply {
            text = book.title
            textSize = 20f
            typeface = bold
            setTextColor(UiTheme.text)
            setLineSpacing(0f, 1.2f)
        }
        val meta = TextView(ctx).apply {
            text = buildString {
                append(sourceName(book.sourceId))
                if (book.author.isNotBlank()) append(" · ").append(book.author)
                append(" · ").append(if (book.kind == SourceKind.NOVEL) "Novel" else "Webtoon")
            }
            textSize = 13f
            setTextColor(UiTheme.dim)
            setPadding(0, ctx.dpi(5), 0, 0)
        }
        val texts = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(title)
            addView(meta)
        }
        val head = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(ctx.dpi(16), ctx.dpi(8), ctx.dpi(16), ctx.dpi(8))
            addView(coverView(book),
                LinearLayout.LayoutParams(ctx.dpi(84), ctx.dpi(118)).also { it.marginEnd = ctx.dpi(14) })
            addView(texts, LinearLayout.LayoutParams(0, wc, 1f))
        }
        content.addView(head, LinearLayout.LayoutParams(mp, wc))

        val entry = SourceStore.libraryEntry(ctx, book)
        val actions = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(ctx.dpi(16), ctx.dpi(6), ctx.dpi(16), ctx.dpi(4))
        }
        val libraryBtn = TextView(ctx).apply {
            text = if (entry != null) "In Library ✓" else "Add to Library"
            textSize = 14f
            typeface = bold
            gravity = Gravity.CENTER
            setTextColor(if (entry != null) UiTheme.text else UiTheme.accent)
            setPadding(ctx.dpi(12), ctx.dpi(11), ctx.dpi(12), ctx.dpi(11))
            background = if (entry != null) Glass.solid(ctx, UiTheme.surfaceHigh, 12, UiTheme.strokeSoft)
            else Glass.solid(ctx, 0x2E8AB4F8, 12)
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
        actions.addView(libraryBtn, LinearLayout.LayoutParams(0, wc, 1f))
        val continueIdx = if (entry != null && entry.lastChapterUrl.isNotBlank())
            detailChapters.indexOfFirst { it.url == entry.lastChapterUrl } else -1
        if (continueIdx >= 0) {
            val continueBtn = TextView(ctx).apply {
                text = "Continue"
                textSize = 14f
                typeface = bold
                gravity = Gravity.CENTER
                setTextColor(UiTheme.text)
                setPadding(ctx.dpi(12), ctx.dpi(11), ctx.dpi(12), ctx.dpi(11))
                background = Glass.solid(ctx, UiTheme.surface, 12, UiTheme.strokeSoft)
                isClickable = true
                setOnClickListener { openChapter(book, continueIdx) }
            }
            actions.addView(continueBtn, LinearLayout.LayoutParams(0, wc, 1f).also { it.marginStart = ctx.dpi(10) })
        }
        content.addView(actions, LinearLayout.LayoutParams(mp, wc))
        if (detailChapters.isNotEmpty()) {
            val dlBtn = TextView(ctx).apply {
                text = if (downloading) "Downloading…" else "Download next 10 chapters"
                textSize = 14f
                typeface = bold
                gravity = Gravity.CENTER
                setTextColor(UiTheme.text)
                setPadding(ctx.dpi(12), ctx.dpi(11), ctx.dpi(12), ctx.dpi(11))
                background = Glass.solid(ctx, UiTheme.surface, 12, UiTheme.strokeSoft)
                isClickable = !downloading
                setOnClickListener { downloadNextTen(book) }
            }
            content.addView(dlBtn, LinearLayout.LayoutParams(mp, wc).also {
                it.setMargins(ctx.dpi(16), ctx.dpi(6), ctx.dpi(16), ctx.dpi(2))
            })
        }

        when {
            detailLoading -> content.addView(emptyText("Loading chapters from ${sourceName(book.sourceId)}…"))
            detailError.isNotBlank() -> content.addView(emptyText(detailError))
            else -> {
                val orderRow = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(ctx.dpi(16), ctx.dpi(12), ctx.dpi(16), ctx.dpi(4))
                    addView(TextView(ctx).apply {
                        text = "${detailChapters.size} chapters"
                        textSize = 13f
                        typeface = bold
                        setTextColor(UiTheme.dim)
                    }, LinearLayout.LayoutParams(0, wc, 1f))
                    addView(TextView(ctx).apply {
                        text = if (latestFirst) "Latest first" else "First chapter first"
                        textSize = 13f
                        typeface = bold
                        setTextColor(UiTheme.accent)
                        isClickable = true
                        setOnClickListener { latestFirst = !latestFirst; render() }
                    })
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
                        setPadding(ctx.dpi(16), ctx.dpi(11), ctx.dpi(16), ctx.dpi(11))
                        isClickable = true
                        background = pressedBg(8)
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
                                setPadding(0, 0, ctx.dpi(10), 0)
                            })
                        }
                        val isDownloaded = chapter.url in detailDownloaded
                        addView(TextView(ctx).apply {
                            text = if (isDownloaded) "Saved ✓" else "Download"
                            textSize = 12f
                            typeface = bold
                            setTextColor(if (isDownloaded) UiTheme.accent else UiTheme.dim)
                            setPadding(ctx.dpi(8), ctx.dpi(6), 0, ctx.dpi(6))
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
                        })
                        setOnClickListener { openChapter(book, i) }
                    }
                    content.addView(row, LinearLayout.LayoutParams(mp, wc))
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
            toast("⏳ A download is already running")
            return
        }
        downloading = true
        render()
        toast("Downloading ${chapters.size} chapter(s)…")
        ChapterDownloads.downloadRun(ctx, source, book, chapters,
            progress = { doneCount, total ->
                if (section == Section.DETAIL && detailBook?.url == book.url) {
                    detailDownloaded = ChapterDownloads
                        .downloadedChapterUrls(ctx, book.sourceId, book.url)
                    if (doneCount == total) render()
                }
            },
            done = { ok, failed ->
                downloading = false
                detailDownloaded = ChapterDownloads
                    .downloadedChapterUrls(ctx, book.sourceId, book.url)
                toast(
                    if (failed == 0) "Downloaded $ok chapter(s). They open offline."
                    else "Downloaded $ok, failed $failed"
                )
                if (section == Section.DETAIL) render()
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
                // WEBTOON covers need a webtoons.com Referer or the CDN refuses.
                if (url.contains("pstatic.net") || url.contains("webtoon-phinf"))
                    c.setRequestProperty("Referer", "https://www.webtoons.com/")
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
        section = Section.EXTENSIONS
        refreshKindTabs()
        render()
        toast("${source.name} installed")
    }
}
