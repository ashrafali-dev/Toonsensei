package com.ashraf.novelstudio

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Via-browser-style screens for user scripts and ad blocking. Plain bottom
 * sheets in the app's neutral theme: no animation, English labels, the dock
 * stays visible underneath (Sheets lifts the sheet above it).
 */
object BrowserToolsUi {

    const val IMPORT_REQUEST = 4711
    private var pendingImport: ((String, String) -> Unit)? = null

    private fun Activity.dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private val MP = ViewGroup.LayoutParams.MATCH_PARENT
    private val WC = ViewGroup.LayoutParams.WRAP_CONTENT

    private fun Activity.toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_SHORT).show()

    private fun Activity.title(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 20f
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        setTextColor(UiTheme.text)
        setPadding(dp(6), dp(2), dp(6), dp(4))
    }

    private fun Activity.subtitle(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 12.5f
        setTextColor(UiTheme.dim)
        setPadding(dp(6), 0, dp(6), dp(10))
    }

    private fun Activity.section(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 11.5f
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        letterSpacing = 0.12f
        setTextColor(UiTheme.faint)
        setPadding(dp(6), dp(16), dp(6), dp(7))
    }

    private fun Activity.group(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = Glass.solid(this@group, 0x0FFFFFFF, 20, UiTheme.strokeSoft)
    }

    private fun Activity.handle(): View = View(this).apply {
        background = Glass.solid(this@handle, 0x47FFFFFF, 2)
        layoutParams = LinearLayout.LayoutParams(dp(40), dp(4)).also {
            it.gravity = Gravity.CENTER_HORIZONTAL
            it.bottomMargin = dp(12)
        }
    }

    /** One row: title + optional subtitle on the left, optional ON/OFF chip on the right. */
    private fun Activity.row(
        titleText: String,
        subText: String?,
        chipOn: Boolean?,
        onChip: (() -> Unit)?,
        onClick: () -> Unit
    ): View {
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(this@row).apply {
                text = titleText
                textSize = 14.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(UiTheme.text)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            if (!subText.isNullOrBlank()) addView(TextView(this@row).apply {
                text = subText
                textSize = 12f
                setTextColor(UiTheme.dim)
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
        }
        val inner = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(10), dp(14), dp(10))
            minimumHeight = dp(52)
            background = Glass.ripple(this@row, null, 0)
            isClickable = true
            setOnClickListener { onClick() }
            addView(texts, LinearLayout.LayoutParams(0, WC, 1f))
            if (chipOn != null) {
                val chip = TextView(this@row).apply {
                    text = if (chipOn) "ON" else "OFF"
                    textSize = 11.5f
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                    gravity = Gravity.CENTER
                    setPadding(dp(12), dp(4), dp(12), dp(4))
                    if (chipOn) {
                        setTextColor(0xFF06210F.toInt())
                        background = Glass.solid(this@row, UiTheme.ok, 12)
                    } else {
                        setTextColor(UiTheme.faint)
                        background = Glass.solid(this@row, 0x14FFFFFF, 12)
                    }
                    isClickable = true
                    setOnClickListener { onChip?.invoke() }
                }
                addView(chip, LinearLayout.LayoutParams(WC, WC).also { it.marginStart = dp(8) })
            }
        }
        return inner
    }

    private fun Activity.divider(): View = View(this).apply {
        setBackgroundColor(0x10FFFFFF)
        layoutParams = LinearLayout.LayoutParams(MP, dp(1)).also { it.marginStart = dp(16) }
    }

    private fun Activity.sheet(col: LinearLayout): Dialog {
        val scroll = MaxHeightScroll(this, (resources.displayMetrics.heightPixels * 0.74f).toInt()).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            background = Sheets.sheetBackground(this@sheet)
            addView(col, ViewGroup.LayoutParams(MP, WC))
        }
        return Sheets.create(this, scroll).also { it.show() }
    }

    private fun Activity.column(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(10), dp(14), dp(20))
        addView(handle())
    }

    private fun Activity.field(hint: String, value: String, lines: Int = 1): EditText = EditText(this).apply {
        this.hint = hint
        setText(value)
        textSize = 14f
        setTextColor(UiTheme.text)
        setHintTextColor(UiTheme.faint)
        setPadding(dp(12), dp(10), dp(12), dp(10))
        background = Glass.solid(this@field, 0x14FFFFFF, 14, UiTheme.strokeSoft)
        if (lines <= 1) {
            setSingleLine(true)
        } else {
            minLines = lines
            gravity = Gravity.TOP or Gravity.START
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
    }

    private fun Activity.label(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 12.5f
        setTextColor(UiTheme.dim)
        setPadding(dp(2), dp(12), dp(2), dp(5))
    }

    // ================================================================ Scripts

    fun showScripts(activity: Activity, onChanged: () -> Unit) {
        with(activity) {
            val col = column()
            col.addView(title("Scripts"))
            col.addView(subtitle("User scripts run on the novel/webtoon page only — never on the chatbot page."))
            val listGroup = group()
            col.addView(listGroup)
            col.addView(section("ADD"))
            val addGroup = group()
            col.addView(addGroup)
            lateinit var dlg: Dialog

            fun rebuild() {
                listGroup.removeAllViews()
                val scripts = UserScripts.all(this)
                if (scripts.isEmpty()) {
                    listGroup.addView(row("No scripts yet", "Add one below", null, null) {})
                }
                scripts.forEachIndexed { i, s ->
                    val sites = if (s.sites.isEmpty() || s.sites == listOf("*")) "All sites"
                        else s.sites.joinToString(", ")
                    listGroup.addView(row(
                        s.name,
                        "$sites · ${s.runAt}" + if (s.description.isNotBlank()) "\n${s.description}" else "",
                        s.enabled,
                        onChip = {
                            s.enabled = !s.enabled
                            UserScripts.upsert(this, s)
                            onChanged()
                            rebuild()
                        }
                    ) { dlg.dismiss(); editScript(this, s, onChanged) })
                    if (i != scripts.lastIndex) listGroup.addView(divider())
                }
            }
            rebuild()

            addGroup.addView(row("Add script", "Paste code (Greasy Fork scripts work)", null, null) {
                dlg.dismiss()
                editScript(this, ScriptCore.UserScript(UserScripts.newId(), "", ""), onChanged)
            })
            addGroup.addView(divider())
            addGroup.addView(row("Import from file", "Pick a .user.js file", null, null) {
                pendingImport = { code, name ->
                    val s = ScriptCore.fromCode(UserScripts.newId(), code, name)
                    editScript(this, s, onChanged)
                }
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                }
                try {
                    dlg.dismiss()
                    startActivityForResult(intent, IMPORT_REQUEST)
                } catch (_: Exception) {
                    toast("No file picker available")
                }
            })
            addGroup.addView(divider())
            addGroup.addView(row("Import from URL", "Raw .user.js link", null, null) {
                dlg.dismiss()
                val urlField = field("https://…/script.user.js", "")
                AlertDialog.Builder(this)
                    .setTitle("Import script from URL")
                    .setView(LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(dp(16), dp(8), dp(16), 0)
                        addView(urlField)
                    })
                    .setPositiveButton("Import") { _, _ ->
                        val url = urlField.text.toString().trim()
                        if (!url.startsWith("http")) { toast("Enter a valid URL"); return@setPositiveButton }
                        toast("Downloading script…")
                        UserScripts.importFromUrl(this, url) { script, error ->
                            if (script == null) toast("Import failed: $error")
                            else editScript(this, script, onChanged)
                        }
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            })
            dlg = sheet(col)
        }
    }

    private fun editScript(activity: Activity, script: ScriptCore.UserScript, onChanged: () -> Unit) {
        with(activity) {
            val col = column()
            col.addView(title(if (script.name.isBlank()) "Add script" else "Edit script"))
            val nameField = field("Script name", script.name)
            val sitesField = field("Sites — one per line, * = all sites", script.sites.joinToString("\n"), 2)
            val codeField = field("Paste JavaScript code", script.code, 10)
            val enabledBox = CheckBox(this).apply {
                text = "Enabled"
                isChecked = script.enabled
                setTextColor(UiTheme.text)
            }
            var runAt = script.runAt
            lateinit var runAtRow: View
            val runGroup = group()
            fun rebuildRunAt() {
                runGroup.removeAllViews()
                runAtRow = row("Run at", runAt, null, null) {
                    runAt = if (runAt == "document-start") "document-end" else "document-start"
                    rebuildRunAt()
                }
                runGroup.addView(runAtRow)
            }
            rebuildRunAt()

            col.addView(label("Name")); col.addView(nameField)
            col.addView(label("Sites (domain, @match pattern, or * for all sites)")); col.addView(sitesField)
            col.addView(label("Timing")); col.addView(runGroup)
            col.addView(enabledBox)
            col.addView(label("Code")); col.addView(codeField)
            val actions = group()
            col.addView(section("ACTIONS"))
            col.addView(actions)
            lateinit var dlg: Dialog
            actions.addView(row("Save script", null, null, null) {
                val code = codeField.text.toString()
                if (code.isBlank()) { toast("Paste the script code first"); return@row }
                // Metadata in the code wins for name/sites when the fields were left as imported.
                val meta = ScriptCore.parseMetadata(code)
                script.name = nameField.text.toString().trim()
                    .ifBlank { meta.name.ifBlank { "Untitled script" } }
                script.code = code
                script.sites = sitesField.text.toString().lines()
                    .map { it.trim() }.filter { it.isNotEmpty() }
                    .ifEmpty { listOf("*") }
                script.excludes = meta.excludes
                script.runAt = runAt
                script.enabled = enabledBox.isChecked
                if (meta.description.isNotBlank()) script.description = meta.description
                if (meta.version.isNotBlank()) script.version = meta.version
                UserScripts.upsert(this, script)
                onChanged()
                dlg.dismiss()
                toast("Script saved")
                showScripts(this, onChanged)
            })
            if (UserScripts.all(this).any { it.id == script.id }) {
                actions.addView(divider())
                actions.addView(row("Delete script", null, null, null) {
                    AlertDialog.Builder(this)
                        .setMessage("Delete \"${script.name}\"?")
                        .setPositiveButton("Delete") { _, _ ->
                            UserScripts.remove(this, script.id)
                            onChanged()
                            dlg.dismiss()
                            toast("Script deleted")
                            showScripts(this, onChanged)
                        }
                        .setNegativeButton("Cancel", null)
                        .show()
                })
            }
            dlg = sheet(col)
        }
    }

    /** Called from MainActivity.onActivityResult for the script file picker. */
    fun handleImportResult(activity: Activity, uri: Uri?) {
        val cb = pendingImport ?: return
        pendingImport = null
        if (uri == null) return
        try {
            val text = activity.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
            if (text.isNullOrBlank()) {
                activity.toast("Could not read that file")
                return
            }
            cb(text, uri.lastPathSegment ?: "Imported script")
        } catch (e: Exception) {
            activity.toast("Import failed: ${e.message}")
        }
    }

    // ================================================================ Ad blocking

    fun showAdBlocking(activity: Activity, onMasterChanged: () -> Unit) {
        with(activity) {
            val col = column()
            col.addView(title("Ad blocking"))
            col.addView(subtitle("Blocked on this page: ${FilterEngine.pageBlockedCount}"))
            val mainGroup = group()
            col.addView(mainGroup)
            col.addView(section("FILTER SUBSCRIPTIONS"))
            val subsGroup = group()
            col.addView(subsGroup)
            col.addView(section("UPDATE"))
            val updateGroup = group()
            col.addView(updateGroup)
            lateinit var dlg: Dialog

            fun fmtTime(ms: Long): String =
                if (ms == 0L) "Never updated"
                else "Updated " + SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(ms))

            fun rebuild() {
                mainGroup.removeAllViews()
                mainGroup.addView(row(
                    "Ad blocking", "Block ads and trackers on the reader page",
                    Prefs.adblock(this),
                    onChip = {
                        Prefs.putBool(this, "noAdblock", Prefs.adblock(this))
                        onMasterChanged()
                        rebuild()
                    }
                ) {
                    Prefs.putBool(this, "noAdblock", Prefs.adblock(this))
                    onMasterChanged()
                    rebuild()
                })
                mainGroup.addView(divider())
                mainGroup.addView(row(
                    "Enable built-in filters", "Built-in ad hosts and patterns",
                    FilterEngine.builtinFiltersOn(this),
                    onChip = {
                        FilterEngine.setBuiltinFiltersOn(this, !FilterEngine.builtinFiltersOn(this))
                        rebuild()
                    }
                ) {
                    FilterEngine.setBuiltinFiltersOn(this, !FilterEngine.builtinFiltersOn(this))
                    rebuild()
                })
                mainGroup.addView(divider())
                mainGroup.addView(row("Custom filters", "Your own ABP/uBlock rules", null, null) {
                    dlg.dismiss()
                    editCustomFilters(this) { showAdBlocking(this, onMasterChanged) }
                })

                subsGroup.removeAllViews()
                val subs = FilterEngine.subscriptions(this)
                subs.forEachIndexed { i, sub ->
                    subsGroup.addView(row(
                        sub.name,
                        "${sub.filterCount} filters · ${fmtTime(sub.updatedAt)}",
                        sub.enabled,
                        onChip = {
                            sub.enabled = !sub.enabled
                            FilterEngine.saveSubs(this, subs)
                            if (sub.enabled && sub.updatedAt == 0L) {
                                toast("Downloading ${sub.name}…")
                                FilterEngine.update(this, setOf(sub.id)) { ok, _ ->
                                    toast(if (ok > 0) "${sub.name} updated" else "Update failed")
                                    rebuild()
                                }
                            } else {
                                FilterEngine.reloadAsync(this) { rebuild() }
                            }
                            rebuild()
                        }
                    ) { subscriptionDetail(this, sub) { rebuild() } })
                    if (i != subs.lastIndex) subsGroup.addView(divider())
                }
                subsGroup.addView(divider())
                subsGroup.addView(row("Add filter subscription", "Filter list URL", null, null) {
                    dlg.dismiss()
                    addSubscription(this) { showAdBlocking(this, onMasterChanged) }
                })

                updateGroup.removeAllViews()
                val days = FilterEngine.updateIntervalDays(this)
                updateGroup.addView(row(
                    "Update interval",
                    when (days) { 0 -> "Never"; 1 -> "Every day"; else -> "Every $days days" },
                    null, null
                ) {
                    val steps = intArrayOf(0, 1, 3, 7, 14)
                    val next = steps[(steps.indexOf(days).coerceAtLeast(0) + 1) % steps.size]
                    FilterEngine.setUpdateIntervalDays(this, next)
                    rebuild()
                })
                updateGroup.addView(divider())
                updateGroup.addView(row("Update now", "Download enabled filter lists", null, null) {
                    toast("Updating filter lists…")
                    FilterEngine.update(this, null) { ok, failed ->
                        toast("Updated $ok list(s)" + if (failed > 0) ", $failed failed" else "")
                        rebuild()
                    }
                })
            }
            rebuild()
            dlg = sheet(col)
        }
    }

    private fun subscriptionDetail(
        activity: Activity,
        sub: FilterEngine.Subscription,
        onChanged: () -> Unit
    ) {
        with(activity) {
            val items = arrayListOf("Update now")
            if (!sub.builtin) items.add("Delete subscription")
            AlertDialog.Builder(this)
                .setTitle(sub.name)
                .setMessage(sub.url)
                .setItems(items.toTypedArray()) { _, i ->
                    when (items[i]) {
                        "Update now" -> {
                            toast("Downloading ${sub.name}…")
                            FilterEngine.update(this, setOf(sub.id)) { ok, _ ->
                                toast(if (ok > 0) "${sub.name} updated" else "Update failed")
                                onChanged()
                            }
                        }
                        "Delete subscription" -> {
                            FilterEngine.removeSubscription(this, sub.id)
                            toast("Subscription deleted")
                            onChanged()
                        }
                    }
                }
                .setNegativeButton("Close", null)
                .show()
        }
    }

    private fun addSubscription(activity: Activity, onDone: () -> Unit) {
        with(activity) {
            val nameField = field("Name (optional)", "")
            val urlField = field("https://…/filters.txt", "")
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(8), dp(16), 0)
                addView(nameField)
                addView(urlField)
            }
            AlertDialog.Builder(this)
                .setTitle("Add filter subscription")
                .setView(col)
                .setPositiveButton("Add") { _, _ ->
                    val url = urlField.text.toString().trim()
                    if (!url.startsWith("http")) { toast("Enter a valid URL"); return@setPositiveButton }
                    val name = nameField.text.toString().trim()
                        .ifBlank { Uri.parse(url).host ?: "Filter list" }
                    val sub = FilterEngine.addSubscription(this, name, url)
                    toast("Downloading $name…")
                    FilterEngine.update(this, setOf(sub.id)) { ok, _ ->
                        toast(if (ok > 0) "$name added" else "Download failed — check the URL")
                        onDone()
                    }
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    private fun editCustomFilters(activity: Activity, onDone: () -> Unit) {
        with(activity) {
            val col = column()
            col.addView(title("Custom filters"))
            col.addView(subtitle("ABP/uBlock syntax, one rule per line. Example: ||ads.example.com^ or example.com##.ad-banner"))
            val textField = field("||ads.example.com^\nexample.com##.ad-banner", FilterEngine.customText(this), 12)
            col.addView(textField)
            val actions = group()
            col.addView(section("ACTIONS"))
            col.addView(actions)
            lateinit var dlg: Dialog
            actions.addView(row("Save custom filters", null, null, null) {
                FilterEngine.setCustomText(this, textField.text.toString())
                dlg.dismiss()
                toast("Custom filters saved")
                onDone()
            })
            dlg = sheet(col)
        }
    }
}
