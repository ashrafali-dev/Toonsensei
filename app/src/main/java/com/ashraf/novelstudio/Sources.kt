package com.ashraf.novelstudio

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/**
 * Extension source system (the Mihon/LNReader idea, adapted to this app).
 *
 * A source is a small JavaScript script, in the same spirit as the existing
 * user-script system: the script runs inside a dedicated, invisible WebView
 * loaded on the source site itself, so it can read the page DOM or call the
 * site's own API with the site's origin. It never runs in the chatbot pane,
 * the prefetch pane, or on a chatbot/login host (ScriptCore's protected-host
 * list is reused as the gate), and user scripts are never injected into the
 * source WebView.
 *
 * Script contract: the script is the body of an async function. Three string
 * variables are provided: QUERY (search text), BOOK_URL and CHAPTER_URL.
 * It must `return` one of:
 *   search:   [{title, url, cover, author}, ...]
 *   popular / latest (Browse, no search text): same book list shape
 *   chapters: [{title, url}, ...]            oldest first
 *   pages:    {title, images: [url, ...]}    webtoon/manga chapter
 *             {title, text: "para\n\npara"}  novel chapter
 * Returning a Promise is fine (the wrapper awaits it).
 *
 * Layout/section ideas (Library / Updates / Extensions, Novel | Webtoon)
 * follow Mihon's reader structure (Apache-2.0); no Mihon code is copied.
 */

enum class SourceKind { NOVEL, WEBTOON }

data class SourceDef(
    val id: String,
    var name: String,
    var kind: SourceKind,
    var lang: String,
    var baseUrl: String,
    /** Page loaded before the search script runs; {query} is replaced. */
    var searchUrl: String,
    var scriptSearch: String,
    var scriptChapters: String,
    var scriptPages: String,
    /** Browse: the site's popular / latest list page. Blank = the source has no such list. */
    var popularUrl: String = "",
    var latestUrl: String = "",
    /** Browse scripts; blank = reuse scriptSearch with an empty QUERY on the list page. */
    var scriptPopular: String = "",
    var scriptLatest: String = "",
    var builtin: Boolean = false,
    var enabled: Boolean = true
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("name", name); put("kind", kind.name); put("lang", lang)
        put("baseUrl", baseUrl); put("searchUrl", searchUrl)
        put("scriptSearch", scriptSearch); put("scriptChapters", scriptChapters)
        put("scriptPages", scriptPages); put("builtin", builtin); put("enabled", enabled)
        put("popularUrl", popularUrl); put("latestUrl", latestUrl)
        put("scriptPopular", scriptPopular); put("scriptLatest", scriptLatest)
    }

    companion object {
        fun fromJson(o: JSONObject): SourceDef? {
            val id = o.optString("id").trim()
            val name = o.optString("name").trim()
            val base = o.optString("baseUrl").trim()
            if (id.isEmpty() || name.isEmpty() || !base.startsWith("http")) return null
            val kind = if (o.optString("kind").uppercase() == "WEBTOON") SourceKind.WEBTOON else SourceKind.NOVEL
            return SourceDef(
                id = id, name = name, kind = kind,
                lang = o.optString("lang", "en"),
                baseUrl = base,
                searchUrl = o.optString("searchUrl", base),
                scriptSearch = o.optString("scriptSearch", SourceScripts.genericSearch),
                scriptChapters = o.optString("scriptChapters", SourceScripts.genericChapters),
                scriptPages = o.optString("scriptPages", SourceScripts.genericPages(kind)),
                // Older stored sources have no Browse fields: a custom source
                // browses its home page with the generic harvester; installed
                // store sources get their curated lists merged in SourceStore.all.
                popularUrl = o.optString("popularUrl", base),
                latestUrl = o.optString("latestUrl", ""),
                scriptPopular = o.optString("scriptPopular", ""),
                scriptLatest = o.optString("scriptLatest", ""),
                builtin = o.optBoolean("builtin", false),
                enabled = o.optBoolean("enabled", true)
            )
        }
    }
}

data class SourceBook(
    val sourceId: String,
    val kind: SourceKind,
    val title: String,
    val url: String,
    val cover: String = "",
    val author: String = ""
)

data class SourceChapter(val title: String, val url: String)

data class ExtContent(val title: String, val images: List<String>, val text: String)

data class LibraryEntry(
    val sourceId: String,
    val kind: SourceKind,
    val title: String,
    val url: String,
    val cover: String,
    val author: String,
    var addedAt: Long = System.currentTimeMillis(),
    var lastChapterUrl: String = "",
    var lastChapterTitle: String = "",
    var knownChapterCount: Int = 0,
    var latestChapterTitle: String = "",
    var newCount: Int = 0,
    var lastCheckedAt: Long = 0L,
    var lastReadAt: Long = 0L
) {
    fun key(): String = "$sourceId|$url"
    fun toBook(): SourceBook = SourceBook(sourceId, kind, title, url, cover, author)
    fun toJson(): JSONObject = JSONObject().apply {
        put("sourceId", sourceId); put("kind", kind.name); put("title", title); put("url", url)
        put("cover", cover); put("author", author); put("addedAt", addedAt)
        put("lastChapterUrl", lastChapterUrl); put("lastChapterTitle", lastChapterTitle)
        put("knownChapterCount", knownChapterCount); put("latestChapterTitle", latestChapterTitle)
        put("newCount", newCount); put("lastCheckedAt", lastCheckedAt)
        put("lastReadAt", lastReadAt)
    }

    companion object {
        fun fromJson(o: JSONObject): LibraryEntry? {
            val url = o.optString("url").trim()
            if (url.isEmpty()) return null
            return LibraryEntry(
                sourceId = o.optString("sourceId"),
                kind = if (o.optString("kind") == "WEBTOON") SourceKind.WEBTOON else SourceKind.NOVEL,
                title = o.optString("title"), url = url,
                cover = o.optString("cover"), author = o.optString("author"),
                addedAt = o.optLong("addedAt"), lastChapterUrl = o.optString("lastChapterUrl"),
                lastChapterTitle = o.optString("lastChapterTitle"),
                knownChapterCount = o.optInt("knownChapterCount"),
                latestChapterTitle = o.optString("latestChapterTitle"),
                newCount = o.optInt("newCount"), lastCheckedAt = o.optLong("lastCheckedAt"),
                lastReadAt = o.optLong("lastReadAt")
            )
        }
    }
}

// ============================================================================ built-in scripts

object SourceScripts {

    /** Fallback search: harvest book-like links from whatever page searchUrl loaded. */
    const val genericSearch = """
var seen={}, out=[];
var links=document.querySelectorAll('a[href]');
for(var i=0;i<links.length && out.length<40;i++){
  var a=links[i], href=a.href||'', t=(a.innerText||a.textContent||'').trim().replace(/\s+/g,' ');
  if(!href.startsWith('http')||t.length<2||t.length>120||seen[href])continue;
  if(/login|register|sign|chapter|next|prev|home|search|category|tag/i.test(t))continue;
  var img=a.querySelector('img')||(a.parentElement?a.parentElement.querySelector('img'):null);
  seen[href]=1;
  out.push({title:t,url:href,cover:img?(img.src||img.getAttribute('data-src')||''):'',author:''});
}
return out;
"""

    /** Fallback chapter list: chapter-looking links, oldest first as listed. */
    const val genericChapters = """
var seen={}, out=[];
var links=document.querySelectorAll('a[href]');
for(var i=0;i<links.length && out.length<3000;i++){
  var a=links[i], href=a.href||'', t=(a.innerText||a.textContent||'').trim().replace(/\s+/g,' ');
  if(!href.startsWith('http')||!t||seen[href])continue;
  if(!/chapter|episode|ep\.|ch\.|第.+[章节回话]|^\d+[\s.:-]/i.test(t+' '+href))continue;
  seen[href]=1; out.push({title:t,url:href});
}
return out;
"""

    fun genericPages(kind: SourceKind): String = if (kind == SourceKind.WEBTOON) """
var imgs=[], seen={};
var list=document.querySelectorAll('img');
for(var i=0;i<list.length;i++){
  var s=list[i].src||list[i].getAttribute('data-src')||list[i].getAttribute('data-original')||'';
  if(s.startsWith('http')&&!seen[s]&&!/logo|icon|avatar|banner|ads/i.test(s)){seen[s]=1;imgs.push(s);}
}
return {title:(document.title||'').trim(),images:imgs};
""" else """
var root=document.querySelector('.chapter-content,#content,.article-content,article,main')||document.body;
var ps=root.querySelectorAll('p');
var lines=[];
for(var i=0;i<ps.length;i++){var t=(ps[i].innerText||ps[i].textContent||'').trim();if(t)lines.push(t);}
if(lines.join('').length<200){var t2=(root.innerText||'').trim();if(t2.length>lines.join('').length)lines=[t2];}
return {title:(document.title||'').trim(),text:lines.join('\n\n')};
"""

    // ---------------------------------------------------------------- MangaDex (webtoon)
    // Public API, called from the mangadex.org origin (its CORS policy allows
    // that origin). Verified live 2026-12-21: search, chapter feed and the
    // at-home page server all answered with the shapes parsed below.

    const val mangadexSearch = """
var u='https://api.mangadex.org/manga?limit=24&order[relevance]=desc'
  +'&includes[]=cover_art&includes[]=author'
  +'&contentRating[]=safe&contentRating[]=suggestive&contentRating[]=erotica'
  +'&title='+encodeURIComponent(QUERY);
var j=await (await fetch(u)).json();
function pickTitle(t){if(!t)return '';return t.en||t['ja-ro']||t['ko-ro']||t.zh||Object.values(t)[0]||'';}
return (j.data||[]).map(function(m){
  var cover='',author='';
  (m.relationships||[]).forEach(function(r){
    if(r.type==='cover_art'&&r.attributes&&r.attributes.fileName)
      cover='https://uploads.mangadex.org/covers/'+m.id+'/'+r.attributes.fileName+'.512.jpg';
    if(r.type==='author'&&r.attributes&&r.attributes.name)author=r.attributes.name;
  });
  return {title:pickTitle(m.attributes&&m.attributes.title),
          url:'https://mangadex.org/title/'+m.id,cover:cover,author:author};
}).filter(function(b){return b.title;});
"""

    // Browse lists: most-followed = Popular, newest chapter = Latest.
    // One API request per feed, cached 30 min by BrowseFeedLoader, so the
    // ~5 req/s MangaDex throttle is never approached from Browse.
    // Verified live 2026-12-21 against api.mangadex.org (200, cover_art included).
    const val mangadexPopular = """
var u='https://api.mangadex.org/manga?limit=30&order[followedCount]=desc'
  +'&includes[]=cover_art&includes[]=author'
  +'&contentRating[]=safe&contentRating[]=suggestive&contentRating[]=erotica';
var j=await (await fetch(u)).json();
function pickTitle(t){if(!t)return '';return t.en||t['ja-ro']||t['ko-ro']||t.zh||Object.values(t)[0]||'';}
return (j.data||[]).map(function(m){
  var cover='',author='';
  (m.relationships||[]).forEach(function(r){
    if(r.type==='cover_art'&&r.attributes&&r.attributes.fileName)
      cover='https://uploads.mangadex.org/covers/'+m.id+'/'+r.attributes.fileName+'.512.jpg';
    if(r.type==='author'&&r.attributes&&r.attributes.name)author=r.attributes.name;
  });
  return {title:pickTitle(m.attributes&&m.attributes.title),
          url:'https://mangadex.org/title/'+m.id,cover:cover,author:author};
}).filter(function(b){return b.title;});
"""

    const val mangadexLatest = """
var u='https://api.mangadex.org/manga?limit=30&order[latestUploadedChapter]=desc'
  +'&includes[]=cover_art&includes[]=author'
  +'&contentRating[]=safe&contentRating[]=suggestive&contentRating[]=erotica';
var j=await (await fetch(u)).json();
function pickTitle(t){if(!t)return '';return t.en||t['ja-ro']||t['ko-ro']||t.zh||Object.values(t)[0]||'';}
return (j.data||[]).map(function(m){
  var cover='',author='';
  (m.relationships||[]).forEach(function(r){
    if(r.type==='cover_art'&&r.attributes&&r.attributes.fileName)
      cover='https://uploads.mangadex.org/covers/'+m.id+'/'+r.attributes.fileName+'.512.jpg';
    if(r.type==='author'&&r.attributes&&r.attributes.name)author=r.attributes.name;
  });
  return {title:pickTitle(m.attributes&&m.attributes.title),
          url:'https://mangadex.org/title/'+m.id,cover:cover,author:author};
}).filter(function(b){return b.title;});
"""

    const val mangadexChapters = """
var id=(BOOK_URL.match(/title\/([0-9a-f-]{36})/)||[])[1];
if(!id)throw new Error('MangaDex book id not found in URL');
var out=[], seen={}, offset=0;
for(var page=0;page<4;page++){
  var u='https://api.mangadex.org/manga/'+id+'/feed?limit=500&offset='+offset
    +'&translatedLanguage[]=en&order[chapter]=asc'
    +'&contentRating[]=safe&contentRating[]=suggestive&contentRating[]=erotica&contentRating[]=pornographic';
  var j=await (await fetch(u)).json();
  var data=j.data||[];
  data.forEach(function(c){
    var a=c.attributes||{};
    if(a.externalUrl||a.isUnavailable)return;
    var key='ch:'+(a.chapter||c.id);
    if(seen[key])return; seen[key]=1;
    var label='Chapter '+(a.chapter||'?')+(a.title?' - '+a.title:'');
    out.push({title:label,url:'https://mangadex.org/chapter/'+c.id});
  });
  offset+=data.length;
  if(data.length<500||offset>=(j.total||0))break;
}
return out;
"""

    const val mangadexPages = """
var id=(CHAPTER_URL.match(/chapter\/([0-9a-f-]{36})/)||[])[1];
if(!id)throw new Error('MangaDex chapter id not found in URL');
var j=await (await fetch('https://api.mangadex.org/at-home/server/'+id)).json();
if(!j.baseUrl||!j.chapter)throw new Error('MangaDex page server gave no pages');
var hash=j.chapter.hash;
var files=(j.chapter.data&&j.chapter.data.length)?j.chapter.data:(j.chapter.dataSaver||[]);
var folder=(j.chapter.data&&j.chapter.data.length)?'data':'data-saver';
return {title:'',images:files.map(function(f){return j.baseUrl+'/'+folder+'/'+hash+'/'+f;})};
"""

    // ---------------------------------------------------------------- Novel543 (novel)
    // Book page /<id>/, catalog /<id>/dir, chapter /<id>/<n>.html with split
    // pages linked as "next page" in the foot nav. Catalog + chapter shapes
    // verified live 2026-12-21; the search form harvest is best-effort.

    const val novel543Search = """
function harvest(doc){
  var seen={},out=[];
  var links=doc.querySelectorAll('a[href]');
  for(var i=0;i<links.length&&out.length<40;i++){
    var a=links[i],href=a.getAttribute('href')||'';
    var m=href.match(/\/(\d{6,})\/?$/);
    if(!m)continue;
    var t=(a.innerText||a.textContent||'').trim().replace(/\s+/g,' ');
    var img=a.querySelector('img')||(a.parentElement?a.parentElement.querySelector('img'):null);
    if(img&&img.alt&&t.length<2)t=img.alt.trim();
    if(t.length<2||seen[m[1]])continue;
    seen[m[1]]=1;
    out.push({title:t,url:new URL('/'+m[1]+'/',location.href).href,
              cover:img?(img.src||img.getAttribute('data-src')||''):'',author:''});
  }
  return out;
}
var direct=harvest(document);
if(direct.length)return direct;
var form=document.querySelector('form[action*="search"],form input[type="search"],form input[name*="key"],form input[name*="word"]');
var f=form?(form.tagName==='FORM'?form:form.closest('form')):null;
if(f){
  var input=f.querySelector('input[type="search"],input[type="text"],input:not([type])');
  if(input&&input.name){
    var u=new URL(f.getAttribute('action')||location.href,location.href);
    u.searchParams.set(input.name,QUERY);
    var html=await (await fetch(u.href)).text();
    return harvest(new DOMParser().parseFromString(html,'text/html'));
  }
}
return [];
"""

    // Browse: harvest the home page's book links only (no search-form fallback).
    const val novel543Browse = """
var seen={},out=[];
var links=document.querySelectorAll('a[href]');
for(var i=0;i<links.length&&out.length<40;i++){
  var a=links[i],href=a.getAttribute('href')||'';
  var m=href.match(/\/(\d{6,})\/?$/);
  if(!m)continue;
  var t=(a.innerText||a.textContent||'').trim().replace(/\s+/g,' ');
  var img=a.querySelector('img')||(a.parentElement?a.parentElement.querySelector('img'):null);
  if(img&&img.alt&&t.length<2)t=img.alt.trim();
  if(t.length<2||seen[m[1]])continue;
  seen[m[1]]=1;
  out.push({title:t,url:new URL('/'+m[1]+'/',location.href).href,
            cover:img?(img.src||img.getAttribute('data-src')||''):'',author:''});
}
return out;
"""

    const val novel543Chapters = """
var bookId=(BOOK_URL.match(/\/(\d{6,})\/?/)||[])[1];
var dirUrl=bookId?new URL('/'+bookId+'/dir',location.href).href:BOOK_URL;
var doc=document;
if(!/\/dir\/?$/.test(location.pathname)){
  var html=await (await fetch(dirUrl)).text();
  doc=new DOMParser().parseFromString(html,'text/html');
}
var seen={},out=[];
var links=doc.querySelectorAll('a[href]');
for(var i=0;i<links.length&&out.length<4000;i++){
  var a=links[i],href=a.getAttribute('href')||'';
  if(!/\/\d{6,}\/\d+(_\d+)?\.html/.test(href))continue;
  var abs=new URL(href,dirUrl).href;
  var t=(a.innerText||a.textContent||'').trim().replace(/\s+/g,' ');
  if(!t||seen[abs])continue;
  seen[abs]=1;out.push({title:t,url:abs});
}
return out;
"""

    const val novel543Pages = """
function readPage(doc){
  var root=doc.querySelector('#chapterWarp .chapter-content, .chapter-content');
  if(!root)return null;
  var titleEl=root.querySelector(':scope > h1');
  var body=root.querySelector(':scope > .content')||root;
  var lines=[];
  var ps=body.querySelectorAll(':scope > p');
  for(var i=0;i<ps.length;i++){var t=(ps[i].innerText||ps[i].textContent||'').trim();if(t)lines.push(t);}
  var next='';
  var nav=doc.querySelectorAll('.foot-nav a[href]');
  for(var k=0;k<nav.length;k++){
    var lt=(nav[k].innerText||nav[k].textContent||'').trim();
    if(lt.indexOf('下一頁')>=0||lt.indexOf('下一页')>=0){next=nav[k].getAttribute('href')||'';break;}
  }
  return {title:titleEl?(titleEl.innerText||titleEl.textContent||'').trim():'',
          lines:lines,next:next};
}
var first=readPage(document);
if(!first||!first.lines.length)throw new Error('Chapter text not found on this page');
var title=first.title.replace(/\s*\(\d+\/\d+\)\s*$/,'');
var all=first.lines.slice();
var nextUrl=first.next, guard=0;
while(nextUrl&&guard<6){
  guard++;
  var abs=new URL(nextUrl,CHAPTER_URL).href;
  var html=await (await fetch(abs)).text();
  var part=readPage(new DOMParser().parseFromString(html,'text/html'));
  if(!part||!part.lines.length)break;
  all=all.concat(part.lines);
  nextUrl=part.next;
}
return {title:title,text:all.join('\n\n')};
"""

    // ---------------------------------------------------------------- Royal Road (novel)
    // Long-standing public HTML structure; could not be reached from the
    // build sandbox, so this one is phone-unverified.

    const val royalRoadSearch = """
var out=[];
var items=document.querySelectorAll('.fiction-list-item');
for(var i=0;i<items.length&&out.length<40;i++){
  var a=items[i].querySelector('a.fiction-title, h2 a, a[href*="/fiction/"]');
  if(!a)continue;
  var img=items[i].querySelector('img');
  var authorEl=items[i].querySelector('a[href*="/profile/"]');
  out.push({title:(a.innerText||a.textContent||'').trim(),
            url:new URL(a.getAttribute('href'),location.href).href,
            cover:img?(img.src||img.getAttribute('data-src')||''):'',
            author:authorEl?(authorEl.innerText||authorEl.textContent||'').trim():''});
}
return out;
"""

    const val royalRoadChapters = """
var seen={},out=[];
var links=document.querySelectorAll('#chapters tbody tr td a[href*="/chapter/"], a[href*="/chapter/"]');
for(var i=0;i<links.length&&out.length<4000;i++){
  var href=new URL(links[i].getAttribute('href'),location.href).href;
  var t=(links[i].innerText||links[i].textContent||'').trim().replace(/\s+/g,' ');
  if(!t||seen[href])continue;
  seen[href]=1;out.push({title:t,url:href});
}
return out;
"""

    const val royalRoadPages = """
var root=document.querySelector('.chapter-content');
if(!root)throw new Error('Chapter text not found on this page');
var lines=[];
var ps=root.querySelectorAll('p');
for(var i=0;i<ps.length;i++){var t=(ps[i].innerText||ps[i].textContent||'').trim();if(t)lines.push(t);}
var h=document.querySelector('h1');
return {title:h?(h.innerText||h.textContent||'').trim():'',text:lines.join('\n\n')};
"""
}

// ============================================================================ store

object SourceStore {
    private const val KEY_USER_SOURCES = "extUserSources"
    private const val KEY_DISABLED = "extDisabledSources"
    private const val KEY_LIBRARY = "extLibrary"

    fun builtins(): List<SourceDef> = listOf(
        SourceDef(
            id = "builtin-novel543", name = "Novel543", kind = SourceKind.NOVEL, lang = "zh",
            baseUrl = "https://www.novel543.com/",
            searchUrl = "https://www.novel543.com/",
            scriptSearch = SourceScripts.novel543Search,
            scriptChapters = SourceScripts.novel543Chapters,
            scriptPages = SourceScripts.novel543Pages,
            popularUrl = "https://www.novel543.com/",
            latestUrl = "https://www.novel543.com/tags/?page=1",
            scriptPopular = SourceScripts.novel543Browse,
            scriptLatest = SourceScripts.novel543Browse,
            builtin = true
        ),
        SourceDef(
            id = "builtin-royalroad", name = "Royal Road", kind = SourceKind.NOVEL, lang = "en",
            baseUrl = "https://www.royalroad.com/",
            searchUrl = "https://www.royalroad.com/fictions/search?title={query}",
            scriptSearch = SourceScripts.royalRoadSearch,
            scriptChapters = SourceScripts.royalRoadChapters,
            scriptPages = SourceScripts.royalRoadPages,
            popularUrl = "https://www.royalroad.com/fictions/weekly-popular",
            latestUrl = "https://www.royalroad.com/fictions/latest-updates",
            builtin = true
        ),
        SourceDef(
            id = "builtin-mangadex", name = "MangaDex", kind = SourceKind.WEBTOON, lang = "en",
            baseUrl = "https://mangadex.org/",
            searchUrl = "https://mangadex.org/",
            scriptSearch = SourceScripts.mangadexSearch,
            scriptChapters = SourceScripts.mangadexChapters,
            scriptPages = SourceScripts.mangadexPages,
            popularUrl = "https://mangadex.org/",
            latestUrl = "https://mangadex.org/",
            scriptPopular = SourceScripts.mangadexPopular,
            scriptLatest = SourceScripts.mangadexLatest,
            builtin = true
        )
    )

    fun userSources(ctx: Context): MutableList<SourceDef> {
        val out = ArrayList<SourceDef>()
        try {
            val arr = JSONArray(Prefs.get(ctx, KEY_USER_SOURCES, "[]"))
            for (i in 0 until arr.length()) {
                SourceDef.fromJson(arr.optJSONObject(i) ?: continue)?.let { out.add(it) }
            }
        } catch (_: Exception) {}
        return out
    }

    fun saveUserSources(ctx: Context, list: List<SourceDef>) {
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        Prefs.put(ctx, KEY_USER_SOURCES, arr.toString())
    }

    private fun disabledIds(ctx: Context): MutableSet<String> =
        Prefs.get(ctx, KEY_DISABLED, "").split(",").map { it.trim() }.filter { it.isNotEmpty() }.toMutableSet()

    /** All sources (built-in + user) with the enabled flag applied. */
    fun all(ctx: Context): List<SourceDef> {
        val disabled = disabledIds(ctx)
        val list = builtins() + userSources(ctx)
        // Store sources installed before Browse existed have no list pages in
        // their stored JSON: merge the catalog's curated Browse fields in.
        val catalogById = SourceCatalog.all.associateBy { it.id }
        list.forEach { src ->
            catalogById[src.id]?.let { entry ->
                src.popularUrl = entry.popularUrl
                src.latestUrl = entry.latestUrl
                src.scriptPopular = entry.scriptPopular
                src.scriptLatest = entry.scriptLatest
            }
        }
        list.forEach { if (it.id in disabled) it.enabled = false }
        return list
    }

    fun byId(ctx: Context, id: String): SourceDef? = all(ctx).firstOrNull { it.id == id }

    fun setEnabled(ctx: Context, source: SourceDef, enabled: Boolean) {
        if (source.builtin) {
            val disabled = disabledIds(ctx)
            if (enabled) disabled.remove(source.id) else disabled.add(source.id)
            Prefs.put(ctx, KEY_DISABLED, disabled.joinToString(","))
        } else {
            val users = userSources(ctx)
            users.firstOrNull { it.id == source.id }?.enabled = enabled
            saveUserSources(ctx, users)
        }
    }

    fun addUserSource(ctx: Context, source: SourceDef) {
        val users = userSources(ctx)
        users.removeAll { it.id == source.id }
        users.add(source)
        saveUserSources(ctx, users)
    }

    fun removeUserSource(ctx: Context, id: String) {
        val users = userSources(ctx)
        users.removeAll { it.id == id }
        saveUserSources(ctx, users)
    }

    // ---------------------------------------------------------------- library

    fun library(ctx: Context): MutableList<LibraryEntry> {
        val out = ArrayList<LibraryEntry>()
        try {
            val arr = JSONArray(Prefs.get(ctx, KEY_LIBRARY, "[]"))
            for (i in 0 until arr.length()) {
                LibraryEntry.fromJson(arr.optJSONObject(i) ?: continue)?.let { out.add(it) }
            }
        } catch (_: Exception) {}
        return out
    }

    fun saveLibrary(ctx: Context, list: List<LibraryEntry>) {
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        Prefs.put(ctx, KEY_LIBRARY, arr.toString())
    }

    fun libraryEntry(ctx: Context, book: SourceBook): LibraryEntry? =
        library(ctx).firstOrNull { it.sourceId == book.sourceId && it.url == book.url }

    fun upsertLibrary(ctx: Context, entry: LibraryEntry) {
        val list = library(ctx)
        val idx = list.indexOfFirst { it.key() == entry.key() }
        if (idx >= 0) list[idx] = entry else list.add(0, entry)
        saveLibrary(ctx, list)
    }

    fun removeFromLibrary(ctx: Context, book: SourceBook) {
        val list = library(ctx)
        list.removeAll { it.sourceId == book.sourceId && it.url == book.url }
        saveLibrary(ctx, list)
    }
}

// ============================================================================ engine

/**
 * Runs source scripts one at a time in a dedicated invisible WebView.
 * Jobs are queued so a library update check cannot fight a search.
 */
object SourceEngine {
    private val ui = Handler(Looper.getMainLooper())
    private var webView: WebView? = null
    private val queue = ArrayDeque<Job>()
    private var running: Job? = null

    private class Job(
        val loadUrl: String,
        val script: String,
        val query: String,
        val bookUrl: String,
        val chapterUrl: String,
        val done: (String?, String?) -> Unit
    ) { var started = false }

    private fun ensureWebView(ctx: Context): WebView {
        webView?.let { return it }
        val wv = WebView(ctx.applicationContext)
        wv.settings.javaScriptEnabled = true
        wv.settings.domStorageEnabled = true
        wv.settings.loadsImagesAutomatically = false
        wv.settings.userAgentString =
            "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Mobile Safari/537.36"
        wv.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                val job = running ?: return
                // Give JS-rendered catalogs a moment, then run the script once.
                ui.postDelayed({ if (running === job) runScript(job) }, 700L)
            }

            override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                if (request?.isForMainFrame == true) {
                    finish(null, "Could not load ${request.url.host ?: "the source site"}")
                }
            }
        }
        webView = wv
        return wv
    }

    private fun runScript(job: Job) {
        if (job.started || running !== job) return
        job.started = true
        val wv = webView ?: return finish(null, "Source engine is not ready")
        if (job.script.isBlank()) return finish(null, "This source has no script for that step")
        fun q(s: String): String = JSONObject.quote(s)
        val wrapped = """
(function(){
  window.__nsSrcResult=null; window.__nsSrcError=null;
  var QUERY=${q(job.query)}, BOOK_URL=${q(job.bookUrl)}, CHAPTER_URL=${q(job.chapterUrl)};
  try{
    var r=(async function(){
${job.script}
    })();
    r.then(function(v){window.__nsSrcResult=(typeof v==='string')?v:JSON.stringify(v);})
     .catch(function(e){window.__nsSrcError=String((e&&e.message)||e);});
  }catch(e){window.__nsSrcError=String((e&&e.message)||e);}
  return 'started';
})()
""".trimIndent()
        wv.evaluateJavascript(wrapped) { poll(job, 0) }
    }

    private fun poll(job: Job, attempt: Int) {
        if (running !== job) return
        val wv = webView ?: return finish(null, "Source engine stopped")
        if (attempt > 60) return finish(null, "The source took too long to answer")
        wv.evaluateJavascript(
            "(function(){if(window.__nsSrcError)return JSON.stringify({error:window.__nsSrcError});" +
                "if(window.__nsSrcResult!==null&&window.__nsSrcResult!==undefined)" +
                "return JSON.stringify({result:window.__nsSrcResult});return '';})()"
        ) { raw ->
            if (running !== job) return@evaluateJavascript
            val text = decode(raw)
            if (text.isBlank()) {
                ui.postDelayed({ poll(job, attempt + 1) }, 400L)
                return@evaluateJavascript
            }
            val o = runCatching { JSONObject(text) }.getOrNull()
            val error = o?.optString("error").orEmpty()
            if (error.isNotBlank()) finish(null, error)
            else finish(o?.optString("result").orEmpty(), null)
        }
    }

    private fun finish(result: String?, error: String?) {
        val job = running ?: return
        running = null
        ui.post {
            job.done(result, error)
            next()
        }
    }

    private fun next() {
        if (running != null) return
        val job = queue.removeFirstOrNull() ?: return
        running = job
        val wv = webView
        if (wv == null) {
            running = null
            job.done(null, "Source engine is not ready")
            next()
            return
        }
        wv.stopLoading()
        wv.loadUrl(job.loadUrl)
        // Safety net: a page that never finishes must not block the queue.
        ui.postDelayed({
            if (running === job) runScript(job)
        }, 12_000L)
    }

    private fun enqueue(ctx: Context, job: Job) {
        val host = Uri.parse(job.loadUrl).host
        if (ScriptCore.isProtectedHost(host)) {
            ui.post { job.done(null, "That site is protected and cannot be a source") }
            return
        }
        try {
            ensureWebView(ctx)
        } catch (e: Exception) {
            ui.post { job.done(null, "The source engine could not start") }
            return
        }
        queue.addLast(job)
        next()
    }

    private fun decode(raw: String?): String = try {
        if (raw == null || raw == "null") "" else JSONArray("[$raw]").getString(0)
    } catch (_: Exception) { "" }

    // ---------------------------------------------------------------- public API

    fun search(ctx: Context, source: SourceDef, query: String, done: (List<SourceBook>, String?) -> Unit) {
        val url = source.searchUrl.replace("{query}", URLEncoder.encode(query, "UTF-8"))
            .ifBlank { source.baseUrl }
        enqueue(ctx, Job(url, source.scriptSearch, query, "", "") { result, error ->
            if (error != null || result == null) { done(emptyList(), error ?: "Search failed"); return@Job }
            val books = ArrayList<SourceBook>()
            try {
                val arr = JSONArray(result)
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val title = o.optString("title").trim()
                    val bookUrl = o.optString("url").trim()
                    if (title.isEmpty() || !bookUrl.startsWith("http")) continue
                    books.add(SourceBook(source.id, source.kind, title, bookUrl,
                        o.optString("cover").trim(), o.optString("author").trim()))
                }
            } catch (e: Exception) {
                done(emptyList(), "The source returned unreadable results")
                return@Job
            }
            done(books, null)
        })
    }

    /**
     * Browse without searching: the source's popular (or latest) list page,
     * harvested by its browse script (or its search script with an empty
     * query, which every built-in/store harvester treats as "list all").
     */
    fun browse(ctx: Context, source: SourceDef, latest: Boolean, done: (List<SourceBook>, String?) -> Unit) {
        val url = if (latest) source.latestUrl else source.popularUrl
        if (url.isBlank()) {
            done(emptyList(), source.name + " does not provide a " +
                (if (latest) "Latest" else "Popular") + " list. Use search for this source.")
            return
        }
        val script = (if (latest) source.scriptLatest else source.scriptPopular)
            .ifBlank { source.scriptSearch }
        enqueue(ctx, Job(url, script, "", "", "") { result, error ->
            if (error != null || result == null) {
                done(emptyList(), error ?: "Could not load the list from ${source.name}")
                return@Job
            }
            val books = ArrayList<SourceBook>()
            try {
                val arr = JSONArray(result)
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val title = o.optString("title").trim()
                    val bookUrl = o.optString("url").trim()
                    if (title.isEmpty() || !bookUrl.startsWith("http")) continue
                    if (books.any { it.url == bookUrl }) continue
                    books.add(SourceBook(source.id, source.kind, title, bookUrl,
                        o.optString("cover").trim(), o.optString("author").trim()))
                }
            } catch (e: Exception) {
                done(emptyList(), "The source returned an unreadable list")
                return@Job
            }
            done(books, null)
        })
    }

    fun chapters(ctx: Context, source: SourceDef, book: SourceBook, done: (List<SourceChapter>, String?) -> Unit) {
        enqueue(ctx, Job(book.url, source.scriptChapters, "", book.url, "") { result, error ->
            if (error != null || result == null) { done(emptyList(), error ?: "Chapter list failed"); return@Job }
            val chapters = ArrayList<SourceChapter>()
            try {
                val arr = JSONArray(result)
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val title = o.optString("title").trim()
                    val url = o.optString("url").trim()
                    if (title.isEmpty() || !url.startsWith("http")) continue
                    chapters.add(SourceChapter(title, url))
                }
            } catch (e: Exception) {
                done(emptyList(), "The source returned an unreadable chapter list")
                return@Job
            }
            done(chapters, null)
        })
    }

    fun pages(ctx: Context, source: SourceDef, chapter: SourceChapter, done: (ExtContent?, String?) -> Unit) {
        enqueue(ctx, Job(chapter.url, source.scriptPages, "", "", chapter.url) { result, error ->
            if (error != null || result == null) { done(null, error ?: "Chapter failed to load"); return@Job }
            try {
                val o = JSONObject(result)
                val images = ArrayList<String>()
                val arr = o.optJSONArray("images")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val u = arr.optString(i).trim()
                        if (u.startsWith("http")) images.add(u)
                    }
                }
                val text = o.optString("text").trim()
                if (images.isEmpty() && text.isEmpty()) {
                    done(null, "No pages or text were found in this chapter")
                    return@Job
                }
                done(ExtContent(o.optString("title").trim(), images, text), null)
            } catch (e: Exception) {
                done(null, "The source returned an unreadable chapter")
            }
        })
    }

    /**
     * Check every library book for new chapters, one source at a time.
     * The first check of a book only sets the baseline (newCount stays 0),
     * so adding a 1000-chapter book never reports 1000 "new" chapters.
     */
    fun checkUpdates(ctx: Context, done: (Int) -> Unit) {
        val entries = SourceStore.library(ctx)
        if (entries.isEmpty()) { done(0); return }
        var index = 0
        var totalNew = 0
        fun step() {
            if (index >= entries.size) {
                SourceStore.saveLibrary(ctx, entries)
                done(totalNew)
                return
            }
            val entry = entries[index++]
            val source = SourceStore.byId(ctx, entry.sourceId)
            if (source == null || !source.enabled) { step(); return }
            chapters(ctx, source, entry.toBook()) { list, error ->
                if (error == null && list.isNotEmpty()) {
                    val latest = list.last()
                    if (entry.knownChapterCount > 0 && list.size > entry.knownChapterCount) {
                        entry.newCount += list.size - entry.knownChapterCount
                        totalNew += list.size - entry.knownChapterCount
                    }
                    entry.knownChapterCount = list.size
                    entry.latestChapterTitle = latest.title
                    entry.lastCheckedAt = System.currentTimeMillis()
                }
                step()
            }
        }
        step()
    }
}
