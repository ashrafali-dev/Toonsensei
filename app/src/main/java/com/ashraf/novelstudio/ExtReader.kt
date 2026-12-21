package com.ashraf.novelstudio

/**
 * Reader view for extension chapters.
 *
 * The chapter is rendered as a clean page inside the existing reader pane,
 * so the whole dock (Novel/Scan/Live capsule, split, back, Translate, next,
 * menu), the chatbot translation engine and the Scan/Live bubble overlay all
 * keep working exactly as they do in Workspace. Novel chapters use the same
 * .chapter-content structure the extractor already understands, so Translate
 * reads the clean text and writes the translation back in place. Webtoon
 * chapters are plain stacked images, which is what Scan/Live OCR expects.
 */
object ExtReader {

    enum class PageMode(val label: String) {
        LONG("Long scroll"),
        PAGES_RTL("Pages (right to left)"),
        PAGES_LTR("Pages (left to right)")
    }

    fun nextMode(mode: PageMode): PageMode = when (mode) {
        PageMode.LONG -> PageMode.PAGES_RTL
        PageMode.PAGES_RTL -> PageMode.PAGES_LTR
        PageMode.PAGES_LTR -> PageMode.LONG
    }

    private fun esc(s: String): String = s
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;")

    fun buildHtml(
        book: SourceBook,
        chapter: SourceChapter,
        content: ExtContent,
        mode: PageMode
    ): String {
        val title = content.title.ifBlank { chapter.title }
        val head = """
<!DOCTYPE html><html><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>${esc(title)}</title>
<style>
  html,body{margin:0;padding:0;background:#111318;color:#E3E6EB;
    font-family:sans-serif;-webkit-text-size-adjust:100%;}
  .reader-head{padding:18px 18px 4px;}
  .reader-book{font-size:13px;color:#80868B;}
  .reader-title{font-size:19px;font-weight:700;line-height:1.35;margin-top:4px;}
  .reader-foot{padding:22px 18px 34px;color:#80868B;font-size:13px;text-align:center;}
  .chapter-content{padding:6px 18px 10px;}
  .chapter-content h1{font-size:19px;line-height:1.4;}
  .chapter-content .content p{font-size:18px;line-height:1.9;margin:0 0 1.1em;}
  .pages-long img{display:block;width:100%;height:auto;}
  .pages-paged{display:flex;overflow-x:auto;overflow-y:hidden;height:100vh;
    scroll-snap-type:x mandatory;-webkit-overflow-scrolling:touch;}
  .pages-paged .page{flex:0 0 100vw;height:100vh;scroll-snap-align:center;
    display:flex;align-items:center;justify-content:center;}
  .pages-paged img{max-width:100vw;max-height:100vh;object-fit:contain;}
</style></head><body>
""".trimIndent()
        val foot = """
<div class="reader-foot">${esc(book.title)} · ${esc(chapter.title)}<br>
Use the dock below: back / next chapter, Translate in the middle.</div>
</body></html>
""".trimIndent()

        if (content.images.isNotEmpty()) {
            val body = when (mode) {
                PageMode.LONG -> buildString {
                    append("<div class=\"reader-head\"><div class=\"reader-book\">")
                    append(esc(book.title)).append("</div><div class=\"reader-title\">")
                    append(esc(title)).append("</div></div>")
                    append("<div class=\"pages-long\">")
                    content.images.forEach { append("<img src=\"").append(esc(it)).append("\">") }
                    append("</div>")
                }
                PageMode.PAGES_RTL, PageMode.PAGES_LTR -> buildString {
                    val dir = if (mode == PageMode.PAGES_RTL) "rtl" else "ltr"
                    append("<div class=\"pages-paged\" dir=\"").append(dir).append("\">")
                    content.images.forEach {
                        append("<div class=\"page\"><img src=\"").append(esc(it)).append("\"></div>")
                    }
                    append("</div>")
                }
            }
            return head + body + foot
        }

        val paragraphs = content.text.split(Regex("\n\\s*\n"))
            .map { it.trim() }.filter { it.isNotEmpty() }
        val body = buildString {
            append("<div class=\"reader-head\"><div class=\"reader-book\">")
            append(esc(book.title)).append("</div></div>")
            append("<div id=\"chapterWarp\"><div class=\"chapter-content\">")
            append("<h1>").append(esc(title)).append("</h1>")
            append("<div class=\"content\">")
            paragraphs.forEach { append("<p>").append(esc(it)).append("</p>") }
            append("</div></div></div>")
        }
        return head + body + foot
    }
}
