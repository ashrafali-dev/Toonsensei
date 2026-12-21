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
 * Storage + import for user scripts. Scripts live in filesDir/userscripts.json.
 * Injection itself happens in MainActivity, which only ever hands this code the
 * reader WebView; ScriptCore.shouldRun is the gate (reader pane only, never the
 * chatbot pane, never a chatbot/login host).
 */
object UserScripts {

    @Volatile private var cache: List<ScriptCore.UserScript>? = null

    fun all(ctx: Context): List<ScriptCore.UserScript> {
        cache?.let { return it }
        val list = load(ctx)
        cache = list
        return list
    }

    private fun file(ctx: Context) = File(ctx.applicationContext.filesDir, "userscripts.json")

    private fun load(ctx: Context): List<ScriptCore.UserScript> {
        val f = file(ctx)
        if (!f.exists()) {
            val seeded = ScriptCore.builtins()
            save(ctx, seeded)
            return seeded
        }
        return try {
            val arr = JSONArray(f.readText())
            val out = ArrayList<ScriptCore.UserScript>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                out.add(
                    ScriptCore.UserScript(
                        id = o.optString("id", UUID.randomUUID().toString()),
                        name = o.optString("name", "Untitled script"),
                        code = o.optString("code", ""),
                        enabled = o.optBoolean("enabled", false),
                        sites = o.optJSONArray("sites")?.let { a ->
                            (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() }
                        }?.ifEmpty { listOf("*") } ?: listOf("*"),
                        excludes = o.optJSONArray("excludes")?.let { a ->
                            (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() }
                        } ?: emptyList(),
                        runAt = o.optString("runAt", "document-end"),
                        description = o.optString("description", ""),
                        version = o.optString("version", ""),
                        builtin = o.optBoolean("builtin", false)
                    )
                )
            }
            out
        } catch (_: Exception) {
            ScriptCore.builtins()
        }
    }

    fun save(ctx: Context, scripts: List<ScriptCore.UserScript>) {
        cache = scripts
        try {
            val arr = JSONArray()
            for (s in scripts) {
                arr.put(
                    JSONObject()
                        .put("id", s.id).put("name", s.name).put("code", s.code)
                        .put("enabled", s.enabled)
                        .put("sites", JSONArray(s.sites))
                        .put("excludes", JSONArray(s.excludes))
                        .put("runAt", s.runAt).put("description", s.description)
                        .put("version", s.version).put("builtin", s.builtin)
                )
            }
            file(ctx).writeText(arr.toString())
        } catch (_: Exception) {
        }
    }

    fun upsert(ctx: Context, script: ScriptCore.UserScript) {
        val list = all(ctx).toMutableList()
        val i = list.indexOfFirst { it.id == script.id }
        if (i >= 0) list[i] = script else list.add(script)
        save(ctx, list)
    }

    fun remove(ctx: Context, id: String) {
        save(ctx, all(ctx).filter { it.id != id })
    }

    fun newId(): String = "script-" + UUID.randomUUID().toString()

    /** Downloads a .user.js (e.g. a Greasy Fork raw link) and parses its metadata. */
    fun importFromUrl(ctx: Context, url: String, cb: (ScriptCore.UserScript?, String) -> Unit) {
        Thread {
            var script: ScriptCore.UserScript? = null
            var error = ""
            try {
                val conn = URL(url.trim()).openConnection() as HttpURLConnection
                conn.connectTimeout = 15000
                conn.readTimeout = 20000
                conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 13) ToonSensei")
                conn.instanceFollowRedirects = true
                val text = conn.inputStream.bufferedReader().use { it.readText() }
                if (text.length > 2_000_000) {
                    error = "Script is too large"
                } else if (text.isBlank()) {
                    error = "Empty response"
                } else {
                    script = ScriptCore.fromCode(newId(), text, url.substringAfterLast('/'))
                }
            } catch (e: Exception) {
                error = e.message ?: "Download failed"
            }
            Handler(Looper.getMainLooper()).post { cb(script, error) }
        }.start()
    }
}
