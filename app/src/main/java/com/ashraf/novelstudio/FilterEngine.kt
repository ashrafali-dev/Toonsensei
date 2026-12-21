package com.ashraf.novelstudio

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

/**
 * Filter subscriptions (EasyList & friends) + custom ABP filters, layered on top
 * of the existing AdBlock. AdBlock keeps its built-in hosts/patterns, user rules,
 * AI scan and exempt hosts; this engine only adds subscription/custom matching.
 *
 * Lists are downloaded to filesDir/filters/<id>.txt, parsed on a background
 * thread into one merged FilterCore.Parsed (host maps + token index), and swapped
 * in atomically. Until parsing finishes the existing AdBlock behaviour is
 * unchanged, so page loads never wait on a big list.
 */
object FilterEngine {

    data class Subscription(
        val id: String,
        var name: String,
        var url: String,
        var enabled: Boolean,
        var filterCount: Int = 0,
        var updatedAt: Long = 0L,
        var builtin: Boolean = false
    )

    /**
     * Default ON: EasyList (core ads), Adblock Warning Removal (small),
     * AdGuard Mobile Ads (mobile-sized). Default OFF: EasyPrivacy (tracker
     * rules overlap and can break logins/embeds) and uBlock filters (the
     * heaviest list, many scriptlets we do not run). The user can flip any.
     */
    fun defaultSubscriptions(): List<Subscription> = listOf(
        Subscription("easylist", "EasyList", "https://easylist.to/easylist/easylist.txt", true, builtin = true),
        Subscription("easyprivacy", "EasyPrivacy", "https://easylist.to/easylist/easyprivacy.txt", false, builtin = true),
        Subscription(
            "antiadblock", "Adblock Warning Removal List",
            "https://easylist-downloads.adblockplus.org/antiadblockfilters.txt", true, builtin = true
        ),
        Subscription(
            "ublock", "uBlock filters",
            "https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filters/filters.txt", false, builtin = true
        ),
        Subscription(
            "adguard-mobile", "AdGuard Mobile Ads filter",
            "https://filters.adtidy.org/android/filters/11_optimized.txt", true, builtin = true
        )
    )

    @Volatile private var subsCache: List<Subscription>? = null
    @Volatile private var parsed: FilterCore.Parsed = FilterCore.Parsed()
    @Volatile private var loading = false

    /** Requests blocked on the current reader page (reset by MainActivity per page). */
    @Volatile var pageBlockedCount = 0

    fun subscriptions(ctx: Context): List<Subscription> {
        subsCache?.let { return it }
        val list = loadSubs(ctx)
        subsCache = list
        return list
    }

    private fun subsFile(ctx: Context) = File(ctx.applicationContext.filesDir, "filter-subscriptions.json")
    private fun listFile(ctx: Context, id: String) =
        File(File(ctx.applicationContext.filesDir, "filters").apply { mkdirs() }, "$id.txt")

    private fun loadSubs(ctx: Context): List<Subscription> {
        val f = subsFile(ctx)
        if (!f.exists()) {
            val seeded = defaultSubscriptions()
            saveSubs(ctx, seeded)
            return seeded
        }
        return try {
            val arr = JSONArray(f.readText())
            val out = ArrayList<Subscription>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                out.add(
                    Subscription(
                        id = o.optString("id", UUID.randomUUID().toString()),
                        name = o.optString("name", "Filter list"),
                        url = o.optString("url", ""),
                        enabled = o.optBoolean("enabled", false),
                        filterCount = o.optInt("filterCount", 0),
                        updatedAt = o.optLong("updatedAt", 0L),
                        builtin = o.optBoolean("builtin", false)
                    )
                )
            }
            // New built-in lists added by an app update appear without wiping user state.
            for (d in defaultSubscriptions()) if (out.none { it.id == d.id }) out.add(d)
            out
        } catch (_: Exception) {
            defaultSubscriptions()
        }
    }

    fun saveSubs(ctx: Context, subs: List<Subscription>) {
        subsCache = subs
        try {
            val arr = JSONArray()
            for (s in subs) {
                arr.put(
                    JSONObject().put("id", s.id).put("name", s.name).put("url", s.url)
                        .put("enabled", s.enabled).put("filterCount", s.filterCount)
                        .put("updatedAt", s.updatedAt).put("builtin", s.builtin)
                )
            }
            subsFile(ctx).writeText(arr.toString())
        } catch (_: Exception) {
        }
    }

    fun addSubscription(ctx: Context, name: String, url: String): Subscription {
        val sub = Subscription("custom-" + UUID.randomUUID().toString(), name, url, true)
        saveSubs(ctx, subscriptions(ctx) + sub)
        return sub
    }

    fun removeSubscription(ctx: Context, id: String) {
        saveSubs(ctx, subscriptions(ctx).filter { it.id != id })
        try { listFile(ctx, id).delete() } catch (_: Exception) {}
        reloadAsync(ctx)
    }

    // ------------------------------------------------------------ custom filters

    fun customText(ctx: Context): String = Prefs.get(ctx, "customFilters", "")

    fun setCustomText(ctx: Context, text: String) {
        Prefs.put(ctx, "customFilters", text)
        reloadAsync(ctx)
    }

    // ------------------------------------------------------------ settings

    /** Via's "Enable built-in filters": the original AdBlock hosts/patterns/cosmetic. */
    fun builtinFiltersOn(ctx: Context): Boolean = Prefs.get(ctx, "builtinFilters", "1") == "1"
    fun setBuiltinFiltersOn(ctx: Context, on: Boolean) {
        Prefs.put(ctx, "builtinFilters", if (on) "1" else "0")
        AdBlock.builtinFiltersOn = on
    }

    /** Auto-update interval in days; 0 = never. Default 3 (Via's default). */
    fun updateIntervalDays(ctx: Context): Int =
        (Prefs.get(ctx, "filterUpdateDays", "3").toIntOrNull() ?: 3).coerceIn(0, 30)

    fun setUpdateIntervalDays(ctx: Context, days: Int) =
        Prefs.put(ctx, "filterUpdateDays", days.toString())

    // ------------------------------------------------------------ loading / updating

    /** Parse enabled lists + custom filters in the background; swap in when ready. */
    fun reloadAsync(ctx: Context, onDone: (() -> Unit)? = null) {
        val app = ctx.applicationContext
        synchronized(this) {
            if (loading) return
            loading = true
        }
        Thread {
            try {
                val merged = FilterCore.Parsed()
                for (sub in subscriptions(app)) {
                    if (!sub.enabled) continue
                    val f = listFile(app, sub.id)
                    if (f.exists()) FilterCore.parse(f.readText(), merged)
                }
                val custom = customText(app)
                if (custom.isNotBlank()) FilterCore.parse(custom, merged)
                merged.buildIndex()
                parsed = merged
            } catch (_: Exception) {
            } finally {
                synchronized(this) { loading = false }
                if (onDone != null) Handler(Looper.getMainLooper()).post { onDone() }
            }
        }.start()
    }

    private fun isDue(sub: Subscription, intervalDays: Int): Boolean {
        if (!sub.enabled) return false
        if (sub.updatedAt == 0L) return true
        if (intervalDays <= 0) return false
        return System.currentTimeMillis() - sub.updatedAt > intervalDays * 24L * 60 * 60 * 1000
    }

    /** Called at app start: download enabled lists that are missing or stale. */
    fun updateIfDue(ctx: Context) {
        val days = updateIntervalDays(ctx)
        val due = subscriptions(ctx).filter { isDue(it, days) }
        if (due.isEmpty()) {
            reloadAsync(ctx)
            return
        }
        update(ctx, due.map { it.id }.toSet(), null)
    }

    /**
     * Downloads the given subscriptions (null = every enabled one), recounts
     * their filters, then re-parses. Callback: (updated, failed) on main thread.
     */
    fun update(ctx: Context, ids: Set<String>?, cb: ((Int, Int) -> Unit)?) {
        val app = ctx.applicationContext
        Thread {
            var updated = 0
            var failed = 0
            val subs = subscriptions(app)
            for (sub in subs) {
                if (ids != null && sub.id !in ids) continue
                if (ids == null && !sub.enabled) continue
                try {
                    val conn = URL(sub.url).openConnection() as HttpURLConnection
                    conn.connectTimeout = 20000
                    conn.readTimeout = 30000
                    conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 13) ToonSensei")
                    conn.instanceFollowRedirects = true
                    val text = conn.inputStream.bufferedReader().use { it.readText() }
                    if (text.length < 100) throw IllegalStateException("empty list")
                    listFile(app, sub.id).writeText(text)
                    sub.filterCount = FilterCore.parse(text).total
                    sub.updatedAt = System.currentTimeMillis()
                    updated++
                } catch (_: Exception) {
                    failed++
                }
            }
            saveSubs(app, subs)
            reloadAsync(app) {
                if (cb != null) cb(updated, failed)
            }
        }.start()
    }

    // ------------------------------------------------------------ matching (called by AdBlock)

    /** Matching subscription/custom rule for a request, or null. */
    fun blockReason(url: String, pageHost: String?): String? {
        // Never filter chatbot/login pages, even inside the reader pane.
        if (ScriptCore.isProtectedHost(pageHost)) return null
        val rule = FilterCore.match(parsed, url, pageHost) ?: return null
        return "filter:$rule"
    }

    /** True when a subscription/custom @@ exception allows this request. */
    fun isExcepted(url: String, pageHost: String?): Boolean {
        // match() returns null both for "no rule" and "exception wins"; the
        // host-exception set is the part that must also override AdBlock's
        // built-in patterns, so check it directly.
        val host = ScriptCore.hostOf(url)
        if (host.isEmpty()) return false
        var h = host
        while (true) {
            if (parsed.hostOnlyExceptions.contains(h)) return true
            val dot = h.indexOf('.')
            if (dot < 0) return false
            h = h.substring(dot + 1)
        }
    }

    fun cosmeticSelectors(pageHost: String?): List<String> {
        if (ScriptCore.isProtectedHost(pageHost)) return emptyList()
        return FilterCore.cosmeticSelectors(parsed, pageHost)
    }

    fun totalActiveFilters(): Int = parsed.total
}
