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
import android.text.InputType
import android.text.TextUtils
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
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
 * Extensions home: Novel | Webtoon on top, Updates / Library / Extensions
 * sections, search that only searches the enabled extension sources (never
 * Google), and the Extensions | Workspace bar pinned at the bottom. This is
 * the only screen without the reading dock; opening a chapter brings the
 * dock back (see MainActivity.openExtChapter).
 *
 * Section layout follows Mihon's library/updates/extensions structure
 * (Apache-2.0); the code here is original.
 */
class ExtensionsView(private val ctx: Context) : FrameLayout(ctx) {

    var onWorkspace: () -> Unit = {}
    var onMenu: () -> Unit = {}
    var onOpenChapter: (SourceDef, SourceBook, List<SourceChapter>, Int) -> Unit = { _, _, _, _ -> }

    private enum class Section { UPDATES, LIBRARY, EXTENSIONS, SEARCH, DETAIL }

    private val mp = ViewGroup.LayoutParams.MATCH_PARENT
    private val wc = ViewGroup.LayoutParams.WRAP_CONTENT
    private val bold: Typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    private val medium: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)

    private var kind = SourceKind.NOVEL
    private var section = Section.UPDATES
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
    private val kindNovelBtn = TextView(ctx)
    private val kindWebtoonBtn = TextView(ctx)
    private val sectionBtns = HashMap<Section, TextView>()

    init {
        isClickable = true
        setBackgroundColor(UiTheme.bg)
        val root = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        root.addView(header(), LinearLayout.LayoutParams(mp, wc))
        root.addView(kindTabs(), LinearLayout.LayoutParams(mp, wc))
        root.addView(searchBar(), LinearLayout.LayoutParams(mp, wc))
        root.addView(sectionTabs(), LinearLayout.LayoutParams(mp, wc))
        content.orientation = LinearLayout.VERTICAL
        scroll.isVerticalScrollBarEnabled = false
        scroll.overScrollMode = OVER_SCROLL_NEVER
        scroll.addView(content, ViewGroup.LayoutParams(mp, wc))
        root.addView(scroll, LinearLayout.LayoutParams(mp, 0, 1f))
        root.addView(bottomBar(), LinearLayout.LayoutParams(mp, wc))
        addView(root, FrameLayout.LayoutParams(mp, mp))
    }

    // ---------------------------------------------------------------- chrome

    private fun header(): View {
        val title = TextView(ctx).apply {
            text = "Extensions"
            textSize = 22f
            typeface = bold
            setTextColor(UiTheme.text)
        }
        val menu = ImageView(ctx).apply {
            setImageDrawable(IconDrawable(Ic.DOTS, UiTheme.iconIdle))
            setPadding(ctx.dpi(10), ctx.dpi(10), ctx.dpi(10), ctx.dpi(10))
            contentDescription = "Menu"
            isClickable = true
            setOnClickListener { onMenu() }
        }
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.dpi(18), ctx.dpi(14), ctx.dpi(10), ctx.dpi(6))
            addView(title, LinearLayout.LayoutParams(0, wc, 1f))
            addView(menu, LinearLayout.LayoutParams(ctx.dpi(42), ctx.dpi(42)))
        }
    }

    private fun segmentButton(btn: TextView, label: String, selected: Boolean, onClick: () -> Unit): TextView {
        btn.apply {
            text = label
            textSize = 14f
            typeface = bold
            gravity = Gravity.CENTER
            setTextColor(if (selected) UiTheme.onAccent else UiTheme.dim)
            background = if (selected) Glass.accent(ctx, 20)
            else Glass.solid(ctx, UiTheme.surface, 20, UiTheme.strokeSoft)
            isClickable = true
            setOnClickListener { onClick() }
        }
        return btn
    }

    private fun kindTabs(): View {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(ctx.dpi(14), ctx.dpi(4), ctx.dpi(14), ctx.dpi(8))
        }
        row.addView(kindNovelBtn, LinearLayout.LayoutParams(0, ctx.dpi(42), 1f).also { it.marginEnd = ctx.dpi(8) })
        row.addView(kindWebtoonBtn, LinearLayout.LayoutParams(0, ctx.dpi(42), 1f))
        refreshKindTabs()
        return row
    }

    private fun refreshKindTabs() {
        segmentButton(kindNovelBtn, "Novel", kind == SourceKind.NOVEL) {
            kind = SourceKind.NOVEL
            if (section == Section.DETAIL || section == Section.SEARCH) section = Section.LIBRARY
            refreshKindTabs(); render()
        }
        segmentButton(kindWebtoonBtn, "Webtoon", kind == SourceKind.WEBTOON) {
            kind = SourceKind.WEBTOON
            if (section == Section.DETAIL || section == Section.SEARCH) section = Section.LIBRARY
            refreshKindTabs(); render()
        }
    }

    private fun searchBar(): View {
        val icon = ImageView(ctx).apply {
            setImageDrawable(IconDrawable(Ic.SEARCH, UiTheme.faint))
        }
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
        }
        val go = TextView(ctx).apply {
            text = "Search"
            textSize = 13f
            typeface = bold
            setTextColor(UiTheme.onAccent)
            gravity = Gravity.CENTER
            setPadding(ctx.dpi(14), ctx.dpi(8), ctx.dpi(14), ctx.dpi(8))
            background = Glass.accent(ctx, 18)
            isClickable = true
            setOnClickListener { submitSearch() }
        }
        val bar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.dpi(14), ctx.dpi(4), ctx.dpi(6), ctx.dpi(4))
            background = Glass.solid(ctx, UiTheme.surface, 24, UiTheme.strokeSoft)
            addView(icon, LinearLayout.LayoutParams(ctx.dpi(20), ctx.dpi(20)).also { it.marginEnd = ctx.dpi(10) })
            addView(searchInput, LinearLayout.LayoutParams(0, wc, 1f))
            addView(go, LinearLayout.LayoutParams(wc, wc))
        }
        return FrameLayout(ctx).apply {
            setPadding(ctx.dpi(14), 0, ctx.dpi(14), ctx.dpi(8))
            addView(bar, FrameLayout.LayoutParams(mp, ctx.dpi(50)))
        }
    }

    private fun sectionTabs(): View {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(ctx.dpi(14), 0, ctx.dpi(14), ctx.dpi(6))
        }
        listOf(
            Section.UPDATES to "Updates",
            Section.LIBRARY to "Library",
            Section.EXTENSIONS to "Extensions"
        ).forEach { (sec, label) ->
            val btn = TextView(ctx)
            sectionBtns[sec] = btn
            row.addView(btn, LinearLayout.LayoutParams(0, ctx.dpi(38), 1f).also { it.marginEnd = ctx.dpi(8) })
            btn.setOnClickListener { section = sec; render() }
            btn.text = label
        }
        return row
    }

    private fun refreshSectionTabs() {
        val updateCount = SourceStore.library(ctx).count { it.newCount > 0 }
        sectionBtns.forEach { (sec, btn) ->
            val label = when (sec) {
                Section.UPDATES -> if (updateCount > 0) "Updates ($updateCount)" else "Updates"
                Section.LIBRARY -> "Library"
                else -> "Extensions"
            }
            val selected = section == sec
            btn.apply {
                text = label
                textSize = 13f
                typeface = bold
                gravity = Gravity.CENTER
                setTextColor(if (selected) UiTheme.text else UiTheme.faint)
                background = if (selected) Glass.solid(ctx, UiTheme.surfaceHigh, 19, UiTheme.strokeSoft) else null
            }
        }
    }

    /** The only bottom bar on this screen: Extensions | Workspace. */
    private fun bottomBar(): View {
        val ext = TextView(ctx).apply {
            text = "Extensions"
            textSize = 15f
            typeface = bold
            gravity = Gravity.CENTER
            setTextColor(UiTheme.onAccent)
            background = Glass.accent(ctx, 24)
        }
        val work = TextView(ctx).apply {
            text = "Workspace"
            textSize = 15f
            typeface = bold
            gravity = Gravity.CENTER
            setTextColor(UiTheme.text)
            background = Glass.solid(ctx, UiTheme.surface, 24, UiTheme.strokeSoft)
            isClickable = true
            setOnClickListener { hideKeyboard(); onWorkspace() }
        }
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(ctx.dpi(14), ctx.dpi(8), ctx.dpi(14), ctx.dpi(14))
            setBackgroundColor(UiTheme.bg)
            addView(ext, LinearLayout.LayoutParams(0, ctx.dpi(50), 1f).also { it.marginEnd = ctx.dpi(10) })
            addView(work, LinearLayout.LayoutParams(0, ctx.dpi(50), 1f))
        }
    }

    fun hideKeyboard() {
        val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(windowToken, 0)
        searchInput.clearFocus()
    }

    // ---------------------------------------------------------------- helpers

    private fun toast(m: String) = Toast.makeText(ctx, m, Toast.LENGTH_SHORT).show()

    private fun label(t: String): TextView = TextView(ctx).apply {
        text = t
        textSize = 12f
        letterSpacing = 0.04f
        setTextColor(UiTheme.faint)
        typeface = bold
        setPadding(ctx.dpi(18), ctx.dpi(16), ctx.dpi(18), ctx.dpi(8))
    }

    private fun emptyText(t: String): TextView = TextView(ctx).apply {
        text = t
        textSize = 14f
        setTextColor(UiTheme.dim)
        setPadding(ctx.dpi(18), ctx.dpi(18), ctx.dpi(18), ctx.dpi(18))
        setLineSpacing(0f, 1.35f)
    }

    private fun coverView(book: SourceBook, wDp: Int, hDp: Int): View {
        val frame = FrameLayout(ctx)
        frame.background = GradientDrawable().apply {
            setColor(UiTheme.surfaceHigh)
            cornerRadius = ctx.dpf(10)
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
        frame.layoutParams = LinearLayout.LayoutParams(ctx.dpi(wDp), ctx.dpi(hDp))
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
            setTextColor(UiTheme.faint)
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
            background = Glass.ripple(ctx, null, 12)
            addView(coverView(book, 46, 64).also {
                (it.layoutParams as LinearLayout.LayoutParams).marginEnd = ctx.dpi(12)
            })
            addView(texts, LinearLayout.LayoutParams(0, wc, 1f))
            if (badge.isNotBlank()) {
                addView(TextView(ctx).apply {
                    text = badge
                    textSize = 12f
                    typeface = bold
                    setTextColor(UiTheme.onAccent)
                    gravity = Gravity.CENTER
                    setPadding(ctx.dpi(9), ctx.dpi(4), ctx.dpi(9), ctx.dpi(4))
                    background = Glass.accent(ctx, 14)
                }, LinearLayout.LayoutParams(wc, wc).also { it.marginStart = ctx.dpi(8) })
            }
            setOnClickListener { openDetail(book) }
        }
        return row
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
        refreshSectionTabs()
        content.removeAllViews()
        when (section) {
            Section.UPDATES -> renderUpdates()
            Section.LIBRARY -> renderLibrary()
            Section.EXTENSIONS -> renderExtensions()
            Section.SEARCH -> { /* search fills content itself */ }
            Section.DETAIL -> renderDetail()
        }
        if (section != Section.SEARCH) scroll.scrollTo(0, 0)
    }

    private fun continueReadingBlock() {
        val recent = SourceStore.library(ctx)
            .filter { it.kind == kind && it.lastReadAt > 0 && it.lastChapterUrl.isNotBlank() }
            .sortedByDescending { it.lastReadAt }
            .take(5)
        if (recent.isEmpty()) return
        content.addView(label("CONTINUE READING"))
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
            typeface = bold
            gravity = Gravity.CENTER
            setTextColor(UiTheme.text)
            setPadding(ctx.dpi(14), ctx.dpi(11), ctx.dpi(14), ctx.dpi(11))
            background = Glass.solid(ctx, UiTheme.surface, 20, UiTheme.strokeSoft)
            isClickable = !checkingUpdates
            setOnClickListener { checkUpdates(silent = false) }
        }
        content.addView(checkBtn, LinearLayout.LayoutParams(mp, wc).also {
            it.setMargins(ctx.dpi(14), ctx.dpi(10), ctx.dpi(14), ctx.dpi(2))
        })
        if (entries.isEmpty()) {
            content.addView(emptyText(
                "Nothing here yet.\n\nSearch above, open a ${if (kind == SourceKind.NOVEL) "novel" else "webtoon"}, " +
                    "and add it to your Library. New chapters will show up here when the app opens."
            ))
            return
        }
        if (withNew.isEmpty()) {
            content.addView(emptyText("No new chapters. Your library is up to date."))
        } else {
            content.addView(label("NEW CHAPTERS"))
            withNew.forEach { e ->
                content.addView(bookRow(
                    e.toBook(),
                    "${sourceName(e.sourceId)} · ${e.latestChapterTitle}",
                    "+${e.newCount}"
                ), LinearLayout.LayoutParams(mp, wc))
            }
        }
        val rest = entries.filter { it.newCount == 0 }
        if (rest.isNotEmpty()) {
            content.addView(label("IN YOUR LIBRARY"))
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
            content.addView(emptyText(
                "Your ${if (kind == SourceKind.NOVEL) "novel" else "webtoon"} library is empty.\n\n" +
                    "Search in extensions above and add a book. It will stay here with its reading position."
            ))
            return
        }
        content.addView(label("${entries.size} IN LIBRARY"))
        entries.forEach { e ->
            val sub = buildString {
                append(sourceName(e.sourceId))
                if (e.author.isNotBlank()) append(" · ").append(e.author)
                if (e.lastChapterTitle.isNotBlank()) append("\nLast read: ").append(e.lastChapterTitle)
            }
            content.addView(bookRow(e.toBook(), sub,
                if (e.newCount > 0) "+${e.newCount}" else ""), LinearLayout.LayoutParams(mp, wc))
        }
    }

    private fun renderExtensions() {
        val sources = SourceStore.all(ctx).filter { it.kind == kind }
        content.addView(label("INSTALLED"))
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
        content.addView(label("AVAILABLE"))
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
            background = Glass.solid(ctx, UiTheme.surface, 20, UiTheme.strokeSoft)
            isClickable = true
            setOnClickListener { addSourceDialog() }
        }
        content.addView(addBtn, LinearLayout.LayoutParams(mp, wc).also {
            it.setMargins(ctx.dpi(14), ctx.dpi(14), ctx.dpi(14), ctx.dpi(6))
        })
        val addUrlBtn = TextView(ctx).apply {
            text = "Add extension from URL"
            textSize = 14f
            typeface = bold
            gravity = Gravity.CENTER
            setTextColor(UiTheme.text)
            setPadding(ctx.dpi(14), ctx.dpi(12), ctx.dpi(14), ctx.dpi(12))
            background = Glass.solid(ctx, UiTheme.surface, 20, UiTheme.strokeSoft)
            isClickable = true
            setOnClickListener { addSourceFromUrlDialog() }
        }
        content.addView(addUrlBtn, LinearLayout.LayoutParams(mp, wc).also {
            it.setMargins(ctx.dpi(14), 0, ctx.dpi(14), ctx.dpi(6))
        })
        content.addView(emptyText(
            "An extension is a small script that knows how to list books, chapters and pages on one site. " +
                "Paste one as JSON, or give the address of a script file to download. " +
                "Scripts only run on their own site, never on chatbot or login pages."
        ))

        content.addView(label("LIBRARY"))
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
                    setTextColor(UiTheme.faint)
                    setPadding(0, ctx.dpi(2), 0, 0)
                })
            }, LinearLayout.LayoutParams(0, wc, 1f))
            val on = UpdateCheckJob.isEnabled(ctx)
            addView(TextView(ctx).apply {
                text = if (on) "ON" else "OFF"
                textSize = 12f
                typeface = bold
                gravity = Gravity.CENTER
                setTextColor(if (on) UiTheme.onAccent else UiTheme.faint)
                setPadding(ctx.dpi(12), ctx.dpi(6), ctx.dpi(12), ctx.dpi(6))
                background = if (on) Glass.accent(ctx, 15)
                else Glass.solid(ctx, UiTheme.surface, 15, UiTheme.strokeSoft)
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
        content.addView(label("OTHER READERS"))
        listOf(Hub.Part.WEBTOON, Hub.Part.NOVEL).forEach { part ->
            val installed = Hub.installedPackage(ctx, part) != null
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(ctx.dpi(16), ctx.dpi(12), ctx.dpi(16), ctx.dpi(12))
                isClickable = true
                background = Glass.ripple(ctx, null, 12)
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
            setTextColor(UiTheme.faint)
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
            typeface = bold
            gravity = Gravity.CENTER
            setTextColor(UiTheme.onAccent)
            setPadding(ctx.dpi(14), ctx.dpi(7), ctx.dpi(14), ctx.dpi(7))
            background = Glass.accent(ctx, 15)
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
            cornerRadius = ctx.dpf(10)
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
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.dpi(16), ctx.dpi(10), ctx.dpi(16), ctx.dpi(10))
            addView(iconFrame, LinearLayout.LayoutParams(ctx.dpi(40), ctx.dpi(40)).also { it.marginEnd = ctx.dpi(12) })
            addView(texts, LinearLayout.LayoutParams(0, wc, 1f))
            addView(install, LinearLayout.LayoutParams(wc, wc))
        }
    }

    private fun sourceRow(source: SourceDef): View {
        val host = try { Uri.parse(source.baseUrl).host?.removePrefix("www.") ?: source.baseUrl }
        catch (_: Exception) { source.baseUrl }
        val title = TextView(ctx).apply {
            text = source.name
            textSize = 15f
            typeface = medium
            setTextColor(UiTheme.text)
        }
        val sub = TextView(ctx).apply {
            text = "$host · ${source.lang.uppercase()}${if (source.builtin) " · built-in" else ""}"
            textSize = 12f
            setTextColor(UiTheme.faint)
            setPadding(0, ctx.dpi(2), 0, 0)
        }
        val texts = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(title)
            addView(sub)
        }
        val toggle = TextView(ctx).apply {
            text = if (source.enabled) "ON" else "OFF"
            textSize = 12f
            typeface = bold
            gravity = Gravity.CENTER
            setTextColor(if (source.enabled) UiTheme.onAccent else UiTheme.faint)
            setPadding(ctx.dpi(12), ctx.dpi(6), ctx.dpi(12), ctx.dpi(6))
            background = if (source.enabled) Glass.accent(ctx, 15)
            else Glass.solid(ctx, UiTheme.surface, 15, UiTheme.strokeSoft)
            isClickable = true
            setOnClickListener {
                SourceStore.setEnabled(ctx, source, !source.enabled)
                render()
            }
        }
        val iconFrame = FrameLayout(ctx)
        iconFrame.background = GradientDrawable().apply {
            setColor(UiTheme.surfaceHigh)
            cornerRadius = ctx.dpf(10)
        }
        val iconLetter = TextView(ctx).apply {
            text = source.name.take(1).uppercase()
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
            setPadding(ctx.dpi(16), ctx.dpi(10), ctx.dpi(16), ctx.dpi(10))
            addView(iconFrame, LinearLayout.LayoutParams(ctx.dpi(40), ctx.dpi(40)).also { it.marginEnd = ctx.dpi(12) })
            addView(texts, LinearLayout.LayoutParams(0, wc, 1f))
            addView(toggle, LinearLayout.LayoutParams(wc, wc))
            if (!source.builtin) {
                addView(TextView(ctx).apply {
                    text = "Delete"
                    textSize = 13f
                    typeface = bold
                    setTextColor(UiTheme.danger)
                    setPadding(ctx.dpi(12), ctx.dpi(6), 0, ctx.dpi(6))
                    isClickable = true
                    setOnClickListener {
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
                }, LinearLayout.LayoutParams(wc, wc))
            }
        }
        return row
    }

    // ---------------------------------------------------------------- search

    private fun submitSearch() {
        val query = searchInput.text.toString().trim()
        if (query.isEmpty()) return
        hideKeyboard()
        val sources = SourceStore.all(ctx).filter { it.kind == kind && it.enabled }
        section = Section.SEARCH
        refreshSectionTabs()
        content.removeAllViews()
        scroll.scrollTo(0, 0)
        val token = ++searchToken
        content.addView(label("SEARCHING EXTENSIONS FOR “$query”"))
        if (sources.isEmpty()) {
            content.addView(emptyText(
                "No ${if (kind == SourceKind.NOVEL) "novel" else "webtoon"} extension is switched on. " +
                    "Turn one on in the Extensions section."
            ))
            return
        }
        var remaining = sources.size
        sources.forEach { source ->
            val header = label("${source.name.uppercase()} · SEARCHING…")
            content.addView(header, LinearLayout.LayoutParams(mp, wc))
            SourceEngine.search(ctx, source, query) { books, error ->
                if (token != searchToken) return@search
                remaining--
                header.text = source.name.uppercase() +
                    if (error != null) " · FAILED" else " · ${books.size} RESULT${if (books.size == 1) "" else "S"}"
                val insertAt = content.indexOfChild(header) + 1
                if (error != null) {
                    content.addView(emptyText("Could not search ${source.name}: $error"),
                        insertAt, LinearLayout.LayoutParams(mp, wc))
                } else if (books.isEmpty()) {
                    content.addView(emptyText("No results on ${source.name}."),
                        insertAt, LinearLayout.LayoutParams(mp, wc))
                } else {
                    books.forEachIndexed { i, book ->
                        val sub = if (book.author.isNotBlank()) book.author else source.name
                        content.addView(bookRow(book, sub), insertAt + i, LinearLayout.LayoutParams(mp, wc))
                    }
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
            section = Section.LIBRARY
            render()
            return true
        }
        return false
    }

    private fun renderDetail() {
        val book = detailBook ?: run { section = Section.LIBRARY; renderLibrary(); return }
        val back = TextView(ctx).apply {
            text = "‹  Back"
            textSize = 14f
            typeface = bold
            setTextColor(UiTheme.accent)
            setPadding(ctx.dpi(16), ctx.dpi(12), ctx.dpi(16), ctx.dpi(4))
            isClickable = true
            setOnClickListener { section = Section.LIBRARY; render() }
        }
        content.addView(back, LinearLayout.LayoutParams(mp, wc))

        val title = TextView(ctx).apply {
            text = book.title
            textSize = 19f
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
            addView(coverView(book, 84, 118).also {
                (it.layoutParams as LinearLayout.LayoutParams).marginEnd = ctx.dpi(14)
            })
            addView(texts, LinearLayout.LayoutParams(0, wc, 1f))
        }
        content.addView(head, LinearLayout.LayoutParams(mp, wc))

        val entry = SourceStore.libraryEntry(ctx, book)
        val actions = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(ctx.dpi(14), ctx.dpi(6), ctx.dpi(14), ctx.dpi(4))
        }
        val libraryBtn = TextView(ctx).apply {
            text = if (entry != null) "In Library ✓" else "Add to Library"
            textSize = 14f
            typeface = bold
            gravity = Gravity.CENTER
            setTextColor(if (entry != null) UiTheme.text else UiTheme.onAccent)
            setPadding(ctx.dpi(12), ctx.dpi(11), ctx.dpi(12), ctx.dpi(11))
            background = if (entry != null) Glass.solid(ctx, UiTheme.surfaceHigh, 20, UiTheme.strokeSoft)
            else Glass.accent(ctx, 20)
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
                background = Glass.solid(ctx, UiTheme.surface, 20, UiTheme.strokeSoft)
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
                background = Glass.solid(ctx, UiTheme.surface, 20, UiTheme.strokeSoft)
                isClickable = !downloading
                setOnClickListener { downloadNextTen(book) }
            }
            content.addView(dlBtn, LinearLayout.LayoutParams(mp, wc).also {
                it.setMargins(ctx.dpi(14), ctx.dpi(6), ctx.dpi(14), ctx.dpi(2))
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
                        text = "${detailChapters.size} CHAPTERS"
                        textSize = 12f
                        letterSpacing = 0.04f
                        typeface = bold
                        setTextColor(UiTheme.faint)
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
                        background = Glass.ripple(ctx, null, 10)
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
