package com.ashraf.novelstudio

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors

/**
 * Offline chapter downloads for extension books.
 *
 * A downloaded chapter is a folder under filesDir/ext-downloads/<hash>/ with
 * a meta.json (book/chapter identity, novel text) and, for webtoon chapters,
 * the page images as local files. Opening a downloaded chapter never touches
 * the network: MainActivity asks here first and only falls back to the
 * source engine when nothing is stored.
 */
object ChapterDownloads {
    private val ui = Handler(Looper.getMainLooper())
    private val pool = Executors.newFixedThreadPool(2)

    private fun root(ctx: Context): File =
        File(ctx.filesDir, "ext-downloads").apply { mkdirs() }

    private fun key(sourceId: String, chapterUrl: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$sourceId|$chapterUrl".toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(32)
    }

    private fun dir(ctx: Context, sourceId: String, chapterUrl: String): File =
        File(root(ctx), key(sourceId, chapterUrl))

    private fun metaFile(ctx: Context, sourceId: String, chapterUrl: String): File =
        File(dir(ctx, sourceId, chapterUrl), "meta.json")

    fun isDownloaded(ctx: Context, sourceId: String, chapterUrl: String): Boolean =
        metaFile(ctx, sourceId, chapterUrl).isFile

    /** Chapter URLs already downloaded for one book (for list badges). */
    fun downloadedChapterUrls(ctx: Context, sourceId: String, bookUrl: String): Set<String> {
        val out = HashSet<String>()
        root(ctx).listFiles()?.forEach { folder ->
            val meta = File(folder, "meta.json")
            if (!meta.isFile) return@forEach
            try {
                val o = JSONObject(meta.readText(Charsets.UTF_8))
                if (o.optString("sourceId") == sourceId && o.optString("bookUrl") == bookUrl) {
                    o.optString("chapterUrl").takeIf { it.isNotBlank() }?.let { out.add(it) }
                }
            } catch (_: Exception) {}
        }
        return out
    }

    fun count(ctx: Context): Int =
        root(ctx).listFiles()?.count { File(it, "meta.json").isFile } ?: 0

    fun totalBytes(ctx: Context): Long {
        var total = 0L
        root(ctx).walkTopDown().forEach { if (it.isFile) total += it.length() }
        return total
    }

    /** Load a stored chapter, or null when it is not downloaded / unreadable. */
    fun load(ctx: Context, sourceId: String, chapterUrl: String): ExtContent? {
        val folder = dir(ctx, sourceId, chapterUrl)
        val meta = File(folder, "meta.json")
        if (!meta.isFile) return null
        return try {
            val o = JSONObject(meta.readText(Charsets.UTF_8))
            val images = ArrayList<String>()
            val arr = o.optJSONArray("images") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val f = File(folder, arr.optString(i))
                if (f.isFile) images.add("file://" + f.absolutePath)
            }
            val text = o.optString("text")
            if (images.isEmpty() && text.isBlank()) null
            else ExtContent(o.optString("title"), images, text)
        } catch (_: Exception) { null }
    }

    fun delete(ctx: Context, sourceId: String, chapterUrl: String) {
        dir(ctx, sourceId, chapterUrl).deleteRecursively()
    }

    fun deleteAll(ctx: Context) {
        root(ctx).deleteRecursively()
        root(ctx)
    }

    /**
     * Download one chapter: fetch it through the source engine, then store
     * the text and every page image locally. Image requests carry the
     * chapter page as Referer, which most webtoon CDNs require.
     */
    fun download(
        ctx: Context,
        source: SourceDef,
        book: SourceBook,
        chapter: SourceChapter,
        done: (Boolean, String?) -> Unit
    ) {
        if (isDownloaded(ctx, source.id, chapter.url)) {
            ui.post { done(true, null) }
            return
        }
        SourceEngine.pages(ctx, source, chapter) { content, error ->
            if (content == null) {
                done(false, error ?: "Chapter failed to load")
                return@pages
            }
            pool.execute {
                val result = runCatching {
                    val folder = dir(ctx, source.id, chapter.url)
                    folder.mkdirs()
                    val names = JSONArray()
                    content.images.forEachIndexed { i, imageUrl ->
                        val ext = imageUrl.substringBefore('?')
                            .substringAfterLast('.', "jpg").lowercase()
                            .takeIf { it in setOf("jpg", "jpeg", "png", "webp", "gif", "avif") } ?: "jpg"
                        val name = "page-%04d.%s".format(i + 1, ext)
                        val bytes = fetchBytes(imageUrl, chapter.url)
                            ?: throw IllegalStateException("Page ${i + 1} could not be downloaded")
                        File(folder, name).writeBytes(bytes)
                        names.put(name)
                    }
                    val meta = JSONObject().apply {
                        put("sourceId", source.id)
                        put("bookUrl", book.url)
                        put("bookTitle", book.title)
                        put("chapterUrl", chapter.url)
                        put("chapterTitle", chapter.title)
                        put("kind", book.kind.name)
                        put("title", content.title)
                        put("text", content.text)
                        put("images", names)
                        put("downloadedAt", System.currentTimeMillis())
                    }
                    File(folder, "meta.json").writeText(meta.toString(), Charsets.UTF_8)
                }
                ui.post {
                    if (result.isSuccess) done(true, null)
                    else {
                        dir(ctx, source.id, chapter.url).deleteRecursively()
                        done(false, result.exceptionOrNull()?.message ?: "Download failed")
                    }
                }
            }
        }
    }

    /** Download a run of chapters one after another, reporting progress. */
    fun downloadRun(
        ctx: Context,
        source: SourceDef,
        book: SourceBook,
        chapters: List<SourceChapter>,
        progress: (doneCount: Int, total: Int) -> Unit,
        done: (downloaded: Int, failed: Int) -> Unit
    ) {
        if (chapters.isEmpty()) {
            ui.post { done(0, 0) }
            return
        }
        var index = 0
        var ok = 0
        var failed = 0
        fun step() {
            if (index >= chapters.size) {
                done(ok, failed)
                return
            }
            val chapter = chapters[index++]
            download(ctx, source, book, chapter) { success, _ ->
                if (success) ok++ else failed++
                progress(ok + failed, chapters.size)
                step()
            }
        }
        step()
    }

    private fun fetchBytes(url: String, referer: String): ByteArray? {
        return try {
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = 15000
            c.readTimeout = 30000
            c.instanceFollowRedirects = true
            c.setRequestProperty(
                "User-Agent",
                "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Mobile Safari/537.36"
            )
            c.setRequestProperty("Referer", referer)
            if (c.responseCode != 200) {
                c.disconnect()
                null
            } else {
                val bytes = c.inputStream.use { it.readBytes() }
                c.disconnect()
                bytes
            }
        } catch (_: Exception) { null }
    }
}
