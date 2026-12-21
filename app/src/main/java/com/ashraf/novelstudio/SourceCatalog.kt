package com.ashraf.novelstudio

/**
 * The extension store: ready-made sources bundled with the app.
 *
 * The catalog lives inside the app, so the list is visible with no network.
 * Installing an entry copies its script into the installed sources (stored
 * on the phone), where it can be switched on/off or deleted like any other
 * extension and then works offline as far as the source site allows.
 *
 * Verification (2026-12-21, live checks from the build sandbox): entries
 * marked verified had their search, chapter list and page shapes seen on
 * the real site; partially verified entries had some steps seen and the
 * rest waits for a phone check; the rest are written from each site's
 * long-standing page structure and are honestly marked not yet
 * phone-verified in the store list. Bato.to (closed) and sto.cx (parked
 * domain) were checked and left out.
 *
 * Browse lists (live research 2026-12-21): Asura /browse?sort=popular|update
 * (astro-island props), Flame home __NEXT_DATA__, WEBTOON /en/ranking/popular,
 * ManhwaTop Madara ?m_orderby=views|latest, WuxiaWorld lite home sections.
 * Reaper Scans is dead (closed 2025; the hyphen domain is fake) and was
 * removed from the store. NovelBin is dead too; its successor novelping.com
 * (/sort/hot, /sort/updates) replaces it. Tapas is unverified and shuts
 * down 2027-03-31, so it is short-term only. The rest follow each site's
 * long-standing list-page addresses and are phone-unverified like their
 * search scripts. A blank latestUrl means no known Latest list page; the
 * Browse screen says so instead of showing the Popular list under a wrong
 * label. Browse reuses each entry's search harvester with an empty query.
 */
object SourceCatalog {

    data class Entry(
        val id: String,
        val name: String,
        val kind: SourceKind,
        val lang: String,
        val baseUrl: String,
        val searchUrl: String,
        val verified: Boolean,
        val note: String,
        val scriptSearch: String,
        val scriptChapters: String,
        val scriptPages: String,
        /** Browse list pages; blank = the site has no such list we know of. */
        val popularUrl: String = "",
        val latestUrl: String = "",
        val scriptPopular: String = "",
        val scriptLatest: String = ""
    ) {
        fun toSourceDef(): SourceDef = SourceDef(
            id = id, name = name, kind = kind, lang = lang,
            baseUrl = baseUrl, searchUrl = searchUrl,
            scriptSearch = scriptSearch, scriptChapters = scriptChapters,
            scriptPages = scriptPages, popularUrl = popularUrl, latestUrl = latestUrl,
            scriptPopular = scriptPopular, scriptLatest = scriptLatest,
            builtin = false, enabled = true
        )
    }

    fun entries(kind: SourceKind): List<Entry> = all.filter { it.kind == kind }

    val all: List<Entry> = listOf(
        Entry(
            id = "catalog-asura-scans", name = "Asura Scans",
            kind = SourceKind.WEBTOON, lang = "en",
            baseUrl = "https://asurascans.com/",
            searchUrl = "https://asurascans.com/browse/comics?search={query}",
            popularUrl = "https://asurascans.com/browse?sort=popular",
            latestUrl = "https://asurascans.com/browse?sort=update",
            scriptPopular = """
var seen={},out=[];
function walk(o){
  if(!o||out.length>=20)return;
  if(Array.isArray(o)){o.forEach(walk);return;}
  if(typeof o==='object'){
    var slug=o.slug||o.series_slug||'';
    var title=o.title||o.name||'';
    var cover=o.cover_url||o.coverUrl||o.cover||o.thumbnail||'';
    if(slug&&title&&typeof title==='string'){
      var url='https://asurascans.com/comics/'+slug;
      if(!seen[url]){seen[url]=1;out.push({title:title,url:url,cover:cover||'',author:''});}
    }
    Object.keys(o).forEach(function(k){walk(o[k]);});
  }
}
var islands=document.querySelectorAll('astro-island[props]');
for(var i=0;i<islands.length;i++){
  try{walk(JSON.parse(islands[i].getAttribute('props')));}catch(e){}
}
if(out.length)return out;
var links=document.querySelectorAll('a[href*="/comics/"]');
for(var i=0;i<links.length&&out.length<20;i++){
  var a=links[i],href=a.href.split('?')[0];
  if(!/\/comics\/[a-z0-9-]+$/.test(href)||seen[href])continue;
  var img=a.querySelector('img')||(a.parentElement?a.parentElement.querySelector('img'):null);
  var tt=(img&&img.alt?img.alt:'').trim()||(a.innerText||'').trim().split('\n')[0].trim();
  if(tt.length<2)continue;
  seen[href]=1;
  out.push({title:tt,url:href,cover:img?(img.src||img.getAttribute('data-src')||''):'',author:''});
}
return out;
""",
            scriptLatest = """
var seen={},out=[];
function walk(o){
  if(!o||out.length>=20)return;
  if(Array.isArray(o)){o.forEach(walk);return;}
  if(typeof o==='object'){
    var slug=o.slug||o.series_slug||'';
    var title=o.title||o.name||'';
    var cover=o.cover_url||o.coverUrl||o.cover||o.thumbnail||'';
    if(slug&&title&&typeof title==='string'){
      var url='https://asurascans.com/comics/'+slug;
      if(!seen[url]){seen[url]=1;out.push({title:title,url:url,cover:cover||'',author:''});}
    }
    Object.keys(o).forEach(function(k){walk(o[k]);});
  }
}
var islands=document.querySelectorAll('astro-island[props]');
for(var i=0;i<islands.length;i++){
  try{walk(JSON.parse(islands[i].getAttribute('props')));}catch(e){}
}
if(out.length)return out;
var links=document.querySelectorAll('a[href*="/comics/"]');
for(var i=0;i<links.length&&out.length<20;i++){
  var a=links[i],href=a.href.split('?')[0];
  if(!/\/comics\/[a-z0-9-]+$/.test(href)||seen[href])continue;
  var img=a.querySelector('img')||(a.parentElement?a.parentElement.querySelector('img'):null);
  var tt=(img&&img.alt?img.alt:'').trim()||(a.innerText||'').trim().split('\n')[0].trim();
  if(tt.length<2)continue;
  seen[href]=1;
  out.push({title:tt,url:href,cover:img?(img.src||img.getAttribute('data-src')||''):'',author:''});
}
return out;
""",
            verified = true,
            note = "Partially verified live; some steps need phone check",
            scriptSearch = """
var seen={},out=[];
var links=document.querySelectorAll('a[href*="/comics/"]');
for(var i=0;i<links.length&&out.length<40;i++){
  var a=links[i],href=a.href.split('?')[0];
  if(!/\/comics\/[a-z0-9-]+${'$'}/.test(href)||seen[href])continue;
  var img=a.querySelector('img')||(a.parentElement?a.parentElement.querySelector('img'):null);
  var t=(img&&img.alt?img.alt:'').trim()||(a.innerText||'').trim().split('\n')[0].trim();
  if(t.length<2)continue;
  seen[href]=1;
  out.push({title:t,url:href,cover:img?(img.src||img.getAttribute('data-src')||''):'',author:''});
}
return out;
""",
            scriptChapters = """
for(var w=0;w<20&&!document.querySelector('a[href*="/chapter/"]');w++)
  await new Promise(function(r){setTimeout(r,400);});
var seen={},out=[];
var links=document.querySelectorAll('a[href*="/chapter/"]');
for(var i=0;i<links.length;i++){
  var href=links[i].href.split('?')[0];
  var m=href.match(/\/chapter\/([\d.]+)${'$'}/);
  if(!m||seen[href])continue;
  seen[href]=1;
  var t=(links[i].innerText||'').trim().replace(/\s+/g,' ');
  out.push({title:/chapter/i.test(t)?t.split('\n')[0]:'Chapter '+m[1],url:href,n:parseFloat(m[1])});
}
out.sort(function(a,b){return a.n-b.n;});
return out.map(function(c){return {title:c.title,url:c.url};});
""",
            scriptPages = """
for(var w=0;w<25&&document.querySelectorAll('img[src*="cdn.asurascans.com"]').length<3;w++)
  await new Promise(function(r){setTimeout(r,400);});
var seen={},imgs=[];
var list=document.querySelectorAll('img');
for(var i=0;i<list.length;i++){
  var s=list[i].src||list[i].getAttribute('data-src')||'';
  if(!/^https?:/.test(s)||seen[s])continue;
  if(/logo|avatar|banner|cover|default-pp/i.test(s))continue;
  if(s.indexOf('cdn.asurascans.com')<0&&!/chapter|pages/i.test(s))continue;
  seen[s]=1;imgs.push(s);
}
if(!imgs.length)throw new Error('Asura chapter images not found (Cloudflare?)');
return {title:(document.title||'').replace(/\s*[-|].*${'$'}/,'').trim(),images:imgs};
"""
        ),
        Entry(
            id = "catalog-flame-comics", name = "Flame Comics",
            kind = SourceKind.WEBTOON, lang = "en",
            baseUrl = "https://flamecomics.xyz/",
            searchUrl = "https://flamecomics.xyz/browse?search={query}",
            popularUrl = "https://flamecomics.xyz/",
            latestUrl = "https://flamecomics.xyz/",
            scriptPopular = """
var seen={},out=[];
function pushBook(title,slug,cover){
  if(!title||!slug)return;
  var url='https://flamecomics.xyz/series/'+slug;
  if(seen[url]||out.length>=6)return;
  seen[url]=1;out.push({title:title,url:url,cover:cover||'',author:''});
}
function walk(o,hot){
  if(!o||out.length>=6)return;
  if(Array.isArray(o)){o.forEach(function(x){walk(x,hot);});return;}
  if(typeof o==='object'){
    var slug=o.slug||o.series_slug||o.id||'';
    var title=o.title||o.name||'';
    var cover=o.cover||o.cover_url||o.thumbnail||o.image||'';
    if(hot&&slug&&title&&typeof title==='string'&&typeof slug==='string')pushBook(title,slug,cover);
    Object.keys(o).forEach(function(k){
      walk(o[k],hot||/popular|trending|hot/i.test(k));
    });
  }
}
var nd=document.getElementById('__NEXT_DATA__');
if(nd){try{walk(JSON.parse(nd.textContent),false);}catch(e){}}
if(out.length)return out;
var links=document.querySelectorAll('a[href*="/series/"]');
for(var i=0;i<links.length&&out.length<6;i++){
  var a=links[i],href=a.href.split('?')[0];
  if(seen[href])continue;
  var img=a.querySelector('img')||(a.parentElement?a.parentElement.querySelector('img'):null);
  var tt=(img&&img.alt?img.alt:'').trim()||(a.innerText||'').trim().split('\n')[0].trim();
  if(tt.length<2)continue;
  seen[href]=1;
  out.push({title:tt,url:href,cover:img?(img.src||img.getAttribute('data-src')||''):'',author:''});
}
return out;
""",
            scriptLatest = """
var seen={},out=[];
function pushBook(title,slug,cover){
  if(!title||!slug)return;
  var url='https://flamecomics.xyz/series/'+slug;
  if(seen[url]||out.length>=24)return;
  seen[url]=1;out.push({title:title,url:url,cover:cover||'',author:''});
}
function walk(o,hot){
  if(!o||out.length>=24)return;
  if(Array.isArray(o)){o.forEach(function(x){walk(x,hot);});return;}
  if(typeof o==='object'){
    var slug=o.slug||o.series_slug||o.id||'';
    var title=o.title||o.name||'';
    var cover=o.cover||o.cover_url||o.thumbnail||o.image||'';
    if(hot&&slug&&title&&typeof title==='string'&&typeof slug==='string')pushBook(title,slug,cover);
    Object.keys(o).forEach(function(k){
      walk(o[k],hot||/latest|recent|update/i.test(k));
    });
  }
}
var nd=document.getElementById('__NEXT_DATA__');
if(nd){try{walk(JSON.parse(nd.textContent),false);}catch(e){}}
if(out.length)return out;
var links=document.querySelectorAll('a[href*="/series/"]');
for(var i=0;i<links.length&&out.length<24;i++){
  var a=links[i],href=a.href.split('?')[0];
  if(seen[href])continue;
  var img=a.querySelector('img')||(a.parentElement?a.parentElement.querySelector('img'):null);
  var tt=(img&&img.alt?img.alt:'').trim()||(a.innerText||'').trim().split('\n')[0].trim();
  if(tt.length<2)continue;
  seen[href]=1;
  out.push({title:tt,url:href,cover:img?(img.src||img.getAttribute('data-src')||''):'',author:''});
}
return out;
""",
            verified = true,
            note = "",
            scriptSearch = """
var q=QUERY.toLowerCase(),seen={},out=[];
// JSON-LD ItemList has every series name+url
var scripts=document.querySelectorAll('script[type="application/ld+json"]');
for(var s=0;s<scripts.length;s++){
  try{
    var j=JSON.parse(scripts[s].textContent);
    var items=j.itemListElement||[];
    for(var i=0;i<items.length;i++){
      var name=items[i].name||'',url=items[i].url||'';
      if(!name||!url||seen[url])continue;
      if(q&&name.toLowerCase().indexOf(q)<0)continue;
      seen[url]=1;out.push({title:name,url:url,cover:'',author:''});
    }
  }catch(e){}
}
if(out.length){
  // fill covers from DOM thumbnails where present
  var links=document.querySelectorAll('a[href*="/series/"]');
  var covers={};
  for(var k=0;k<links.length;k++){
    var img=links[k].querySelector('img');
    if(img)covers[links[k].href]=img.src||'';
  }
  out.forEach(function(b){if(covers[b.url])b.cover=covers[b.url];});
  return out.slice(0,40);
}
var links2=document.querySelectorAll('a[href*="/series/"]');
for(var m=0;m<links2.length&&out.length<40;m++){
  var href=links2[m].href;
  if(!/\/series\/\d+${'$'}/.test(href)||seen[href])continue;
  var img2=links2[m].querySelector('img');
  var t=(img2&&img2.alt?img2.alt:'').trim()||(links2[m].innerText||'').trim().split('\n')[0];
  if(t.length<2||(q&&t.toLowerCase().indexOf(q)<0))continue;
  seen[href]=1;out.push({title:t,url:href,cover:img2?img2.src:'',author:''});
}
return out;
""",
            scriptChapters = """
var seen={},out=[];
var links=document.querySelectorAll('a[href*="/series/"]');
for(var i=0;i<links.length;i++){
  var href=links[i].href.split('?')[0];
  if(!/\/series\/\d+\/[a-z0-9]+${'$'}/i.test(href)||seen[href])continue;
  var t=(links[i].innerText||'').trim().replace(/\s+/g,' ');
  var m=t.match(/chapter\s*([\d.]+)/i);
  seen[href]=1;
  out.push({title:m?'Chapter '+m[1]:(t||'Chapter'),url:href,n:m?parseFloat(m[1]):0});
}
out.sort(function(a,b){return a.n-b.n;});
return out.map(function(c){return {title:c.title,url:c.url};});
""",
            scriptPages = """
var seen={},imgs=[];
var list=document.querySelectorAll('img');
for(var i=0;i<list.length;i++){
  var s=list[i].src||list[i].getAttribute('data-src')||'';
  if(s.indexOf('cdn.flamecomics.xyz/uploads/images/series/')<0)continue;
  if(/thumbnail|cover/i.test(s)||seen[s])continue;
  seen[s]=1;imgs.push(s);
}
if(!imgs.length)throw new Error('Flame chapter images not found');
return {title:(document.title||'').replace(/\s*[-|].*${'$'}/,'').trim(),images:imgs};
"""
        ),
        Entry(
            id = "catalog-webtoon-webtoons-com", name = "WEBTOON (webtoons.com)",
            kind = SourceKind.WEBTOON, lang = "en",
            baseUrl = "https://www.webtoons.com/en/",
            searchUrl = "https://m.webtoons.com/en/search?keyword={query}",
            popularUrl = "https://www.webtoons.com/en/ranking/popular",
            latestUrl = "https://m.webtoons.com/en/dailySchedule",
            verified = true,
            note = "Partially verified live; some steps need phone check",
            scriptSearch = """
for(var w=0;w<20&&!document.querySelector('a[href*="/list?title_no="]');w++)
  await new Promise(function(r){setTimeout(r,400);});
var seen={},out=[];
var links=document.querySelectorAll('a[href*="/list?title_no="]');
for(var i=0;i<links.length&&out.length<40;i++){
  var a=links[i],href=a.href;
  if(seen[href])continue;
  var img=a.querySelector('img')||(a.parentElement?a.parentElement.querySelector('img'):null);
  var t=(a.innerText||'').trim().split('\n').filter(function(x){return x.trim().length>1;})[0]||'';
  if(t.length<2)continue;
  seen[href]=1;
  out.push({title:t.trim(),url:href,
            cover:img?(img.getAttribute('data-src')||img.src||''):'',author:''});
}
return out;
""",
            scriptChapters = """
for(var w=0;w<20&&!document.querySelector('a[href*="/viewer?"]');w++)
  await new Promise(function(r){setTimeout(r,400);});
var seen={},out=[];
var links=document.querySelectorAll('a[href*="/viewer?"]');
for(var i=0;i<links.length;i++){
  var href=links[i].href;
  var m=href.match(/episode_no=(\d+)/);
  if(!m||seen[href])continue;
  seen[href]=1;
  var t=(links[i].innerText||'').trim().replace(/\s+/g,' ');
  out.push({title:t?t.split('\n')[0]:'Episode '+m[1],url:href,n:parseInt(m[1],10)});
}
out.sort(function(a,b){return a.n-b.n;});
return out.map(function(c){return {title:c.title,url:c.url};});
""",
            scriptPages = """
for(var w=0;w<25;w++){
  var box=document.querySelector('.viewer_img,#_viewer,#_imageList');
  if(box&&box.querySelectorAll('img').length>=2)break;
  await new Promise(function(r){setTimeout(r,400);});
}
var root=document.querySelector('.viewer_img,#_viewer,#_imageList')||document;
var seen={},imgs=[];
var list=root.querySelectorAll('img');
for(var i=0;i<list.length;i++){
  var s=list[i].getAttribute('data-url')||list[i].getAttribute('data-src')||list[i].src||'';
  if(!/^https?:/.test(s)||seen[s])continue;
  if(/thumb|thumbnail|bg_transparency|logo/i.test(s))continue;
  seen[s]=1;imgs.push(s);
}
if(!imgs.length)throw new Error('WEBTOON episode images not loaded (paid/fast-pass?)');
var h=document.querySelector('.h1_viewer, .subj_episode, h1');
return {title:h?(h.innerText||'').trim():'',images:imgs};
"""
        ),
        Entry(
            id = "catalog-tapas", name = "Tapas",
            kind = SourceKind.WEBTOON, lang = "en",
            baseUrl = "https://tapas.io/",
            searchUrl = "https://m.tapas.io/search?q={query}",
            popularUrl = "https://tapas.io/comics",
            verified = false,
            note = "Unverified; Tapas shuts down 2027-03-31 (short-term only)",
            scriptSearch = """
var seen={},out=[];
var items=document.querySelectorAll('[data-href*="/series/"], a[href*="/series/"]');
for(var i=0;i<items.length&&out.length<40;i++){
  var el=items[i];
  var href=new URL(el.getAttribute('data-href')||el.getAttribute('href'),location.href).href;
  if(!/\/series\/[^/]+${'$'}/.test(href)||seen[href])continue;
  var img=el.querySelector('img')||(el.parentElement?el.parentElement.querySelector('img'):null);
  var t=(el.innerText||'').trim().split('\n').filter(function(x){return x.trim().length>1;})[0]||'';
  if(t.length<2&&img&&img.alt)t=img.alt.trim();
  if(t.length<2)continue;
  seen[href]=1;
  out.push({title:t.trim(),url:href,cover:img?(img.src||img.getAttribute('data-src')||''):'',author:''});
}
return out;
""",
            scriptChapters = """
var seen={},out=[];
var links=document.querySelectorAll('.episode-list a[href*="/episode/"], a[href*="/episode/"]');
for(var i=0;i<links.length;i++){
  var href=new URL(links[i].getAttribute('href'),location.href).href;
  if(seen[href])continue;
  var t=(links[i].innerText||'').trim().replace(/\s+/g,' ');
  seen[href]=1;
  out.push({title:t?t.split('\n')[0]:'Episode '+(out.length+1),url:href});
}
return out;
""",
            scriptPages = """
var seen={},imgs=[];
var list=document.querySelectorAll('img.content__img, .episode.content img');
for(var i=0;i<list.length;i++){
  var s=list[i].src||list[i].getAttribute('data-src')||'';
  if(!/^https?:/.test(s)||seen[s])continue;
  seen[s]=1;imgs.push(s);
}
if(!imgs.length)throw new Error('Tapas episode images not found (paid episode?)');
return {title:(document.title||'').replace(/^Read\s+/,'').replace(/\s*\|.*${'$'}/,'').trim(),images:imgs};
"""
        ),
        Entry(
            id = "catalog-manhwatop", name = "ManhwaTop",
            kind = SourceKind.WEBTOON, lang = "en",
            baseUrl = "https://manhwatop.com/",
            searchUrl = "https://manhwatop.com/?s={query}&post_type=wp-manga",
            popularUrl = "https://manhwatop.com/manga/?m_orderby=views",
            latestUrl = "https://manhwatop.com/manga/?m_orderby=latest",
            scriptPopular = """
var seen={},out=[];
var cards=document.querySelectorAll('div.page-item-detail');
for(var i=0;i<cards.length&&out.length<40;i++){
  var a=cards[i].querySelector('a[href*="/manga/"]');
  if(!a)continue;
  var href=a.href.split('?')[0];
  if(seen[href])continue;
  var img=cards[i].querySelector('img');
  var t=(a.title||a.innerText||'').trim().replace(/\s+/g,' ');
  if(t.length<2&&img)t=(img.alt||'').trim();
  if(t.length<2)continue;
  seen[href]=1;
  out.push({title:t,url:href,cover:img?(img.getAttribute('data-src')||img.src||''):'',author:''});
}
return out;
""",
            scriptLatest = """
var seen={},out=[];
var cards=document.querySelectorAll('div.page-item-detail');
for(var i=0;i<cards.length&&out.length<40;i++){
  var a=cards[i].querySelector('a[href*="/manga/"]');
  if(!a)continue;
  var href=a.href.split('?')[0];
  if(seen[href])continue;
  var img=cards[i].querySelector('img');
  var t=(a.title||a.innerText||'').trim().replace(/\s+/g,' ');
  if(t.length<2&&img)t=(img.alt||'').trim();
  if(t.length<2)continue;
  seen[href]=1;
  out.push({title:t,url:href,cover:img?(img.getAttribute('data-src')||img.src||''):'',author:''});
}
return out;
""",
            verified = false,
            note = "Not yet phone-verified",
            scriptSearch = """
var seen={},out=[];
var items=document.querySelectorAll('.c-tabs-item__content, .page-item-detail, .manga__item');
for(var i=0;i<items.length&&out.length<40;i++){
  var a=items[i].querySelector('h3 a, .post-title a, a[href*="/manga/"]');
  if(!a)continue;
  var href=a.href;
  if(seen[href])continue;
  var img=items[i].querySelector('img');
  seen[href]=1;
  out.push({title:(a.innerText||'').trim(),url:href,
            cover:img?(img.getAttribute('data-src')||img.src||''):'',author:''});
}
return out;
""",
            scriptChapters = """
for(var w=0;w<15&&!document.querySelector('li.wp-manga-chapter a');w++)
  await new Promise(function(r){setTimeout(r,400);});
var seen={},out=[];
var links=document.querySelectorAll('li.wp-manga-chapter a, .listing-chapters_wrap a');
for(var i=0;i<links.length;i++){
  var href=links[i].href;
  if(seen[href])continue;
  seen[href]=1;
  out.push({title:(links[i].innerText||'').trim().replace(/\s+/g,' '),url:href});
}
out.reverse(); // Madara lists newest first
return out;
""",
            scriptPages = """
var seen={},imgs=[];
var list=document.querySelectorAll('.reading-content img, .page-break img');
for(var i=0;i<list.length;i++){
  var s=(list[i].getAttribute('data-src')||list[i].src||'').trim();
  if(!/^https?:/.test(s)||seen[s])continue;
  seen[s]=1;imgs.push(s);
}
if(!imgs.length)throw new Error('Chapter images not found');
return {title:(document.title||'').trim(),images:imgs};
"""
        ),
        Entry(
            id = "catalog-wuxiaworld", name = "WuxiaWorld",
            kind = SourceKind.NOVEL, lang = "en",
            baseUrl = "https://www.wuxiaworld.com/",
            searchUrl = "https://www.wuxiaworld.com/novels",
            popularUrl = "https://lite.wuxiaworld.com/",
            verified = true,
            note = "Partially verified live; some steps need phone check",
            scriptSearch = """
var q=QUERY.toLowerCase(),seen={},out=[];
var links=document.querySelectorAll('a[href*="/novel/"]');
for(var i=0;i<links.length&&out.length<40;i++){
  var a=links[i],href=a.href.split('?')[0];
  if(!/\/novel\/[a-z0-9-]+${'$'}/.test(href)||seen[href])continue;
  var img=a.querySelector('img');
  var t=(img&&img.alt?img.alt:'').trim()||(a.innerText||'').trim();
  if(t.length<2||(q&&t.toLowerCase().indexOf(q)<0))continue;
  seen[href]=1;
  out.push({title:t,url:href,cover:img?img.src:'',author:''});
}
return out;
""",
            scriptChapters = """
for(var w=0;w<20;w++){
  if(document.querySelectorAll('a[href*="-chapter-"]').length>5)break;
  await new Promise(function(r){setTimeout(r,400);});
}
var seen={},out=[];
var links=document.querySelectorAll('a[href*="-chapter-"]');
for(var i=0;i<links.length;i++){
  var href=links[i].href.split('?')[0];
  var m=href.match(/-chapter-([\d.]+)${'$'}/);
  if(!m||seen[href])continue;
  seen[href]=1;
  var t=(links[i].innerText||'').trim().replace(/\s+/g,' ');
  out.push({title:t||('Chapter '+m[1]),url:href,n:parseFloat(m[1])});
}
out.sort(function(a,b){return a.n-b.n;});
return out.map(function(c){return {title:c.title,url:c.url};});
""",
            scriptPages = """
var root=document.querySelector('.chapter-content .chapter-body, .chapter-content, .chapter-body');
if(!root)throw new Error('WuxiaWorld chapter text not found (paywalled?)');
var lines=[];
var ps=root.querySelectorAll('p');
for(var i=0;i<ps.length;i++){var t=(ps[i].innerText||'').trim();if(t)lines.push(t);}
if(lines.join('').length<100)throw new Error('WuxiaWorld chapter text empty (paywalled?)');
var h=document.querySelector('h1, .chapter-title');
return {title:h?(h.innerText||'').trim():(document.title||'').trim(),text:lines.join('\n\n')};
"""
        ),
        Entry(
            id = "catalog-novelping", name = "NovelPing",
            kind = SourceKind.NOVEL, lang = "en",
            baseUrl = "https://novelping.com/",
            searchUrl = "https://novelping.com/search?keyword={query}",
            popularUrl = "https://novelping.com/sort/hot",
            latestUrl = "https://novelping.com/sort/updates",
            verified = true,
            note = "",
            scriptSearch = """
var seen={},out=[];
var links=document.querySelectorAll('h3.novel-title a, .novel-title a');
for(var i=0;i<links.length&&out.length<40;i++){
  var a=links[i],href=a.href.split('?')[0];
  if(!/\/b\/[a-z0-9-]+${'$'}/.test(href)||seen[href])continue;
  var row=a.closest('.row')||a.parentElement;
  var img=row?row.querySelector('img'):null;
  seen[href]=1;
  out.push({title:(a.innerText||a.title||'').trim(),url:href,
            cover:img?(img.src||img.getAttribute('data-src')||''):'',author:''});
}
return out;
""",
            scriptChapters = """
var slug=(BOOK_URL.match(/\/b\/([a-z0-9-]+)/)||[])[1];
var doc=document;
if(slug){
  try{
    var html=await (await fetch('/ajax/chapter-archive?novelId='+encodeURIComponent(slug))).text();
    var parsed=new DOMParser().parseFromString(html,'text/html');
    if(parsed.querySelector('a[href*="/chapter-"]'))doc=parsed;
  }catch(e){}
}
var seen={},out=[];
var links=doc.querySelectorAll('a[href*="/chapter-"]');
for(var i=0;i<links.length;i++){
  var href=new URL(links[i].getAttribute('href'),location.href).href.split('?')[0];
  if(seen[href])continue;
  var t=(links[i].innerText||links[i].textContent||'').trim().replace(/\s+/g,' ');
  seen[href]=1;
  out.push({title:t||('Chapter '+(out.length+1)),url:href});
}
return out;
""",
            scriptPages = """
var root=document.querySelector('#chr-content, .chr-c, #chapter-content');
if(!root)throw new Error('NovelPing chapter text not found');
var lines=[];
var ps=root.querySelectorAll('p');
for(var i=0;i<ps.length;i++){var t=(ps[i].innerText||'').trim();if(t)lines.push(t);}
if(lines.join('').length<100){
  var t2=(root.innerText||'').trim();
  if(t2.length>lines.join('').length)lines=[t2];
}
var h=document.querySelector('h1, .chr-title, .chapter-title');
return {title:h?(h.innerText||'').trim():(document.title||'').trim(),text:lines.join('\n\n')};
"""
        ),
        Entry(
            id = "catalog-novelfull", name = "NovelFull",
            kind = SourceKind.NOVEL, lang = "en",
            baseUrl = "https://novelfull.com/",
            searchUrl = "https://novelfull.com/search?keyword={query}",
            popularUrl = "https://novelfull.com/most-popular",
            latestUrl = "https://novelfull.com/latest-release-novel",
            verified = false,
            note = "Not yet phone-verified",
            scriptSearch = """
var seen={},out=[];
var links=document.querySelectorAll('.novel-title a, h3 a[href${'$'}=".html"]');
for(var i=0;i<links.length&&out.length<40;i++){
  var a=links[i],href=a.href.split('?')[0];
  if(/chapter/i.test(href)||seen[href])continue;
  var row=a.closest('.row')||a.parentElement;
  var img=row?row.querySelector('img'):null;
  var t=(a.innerText||a.title||'').trim();
  if(t.length<2)continue;
  seen[href]=1;
  out.push({title:t,url:href,cover:img?(img.src||img.getAttribute('data-src')||''):'',author:''});
}
return out;
""",
            scriptChapters = """
var seen={},out=[];
var links=document.querySelectorAll('#list-chapter a[href*="chapter"], .list-chapter a');
for(var i=0;i<links.length;i++){
  var href=links[i].href.split('?')[0];
  if(seen[href])continue;
  seen[href]=1;
  out.push({title:(links[i].innerText||'').trim().replace(/\s+/g,' '),url:href});
}
return out;
""",
            scriptPages = """
var root=document.querySelector('#chapter-content, .chr-c, #chr-content');
if(!root)throw new Error('NovelFull chapter text not found');
var lines=[];
var ps=root.querySelectorAll('p');
for(var i=0;i<ps.length;i++){var t=(ps[i].innerText||'').trim();if(t)lines.push(t);}
if(lines.join('').length<100){
  var t2=(root.innerText||'').trim();
  if(t2.length>lines.join('').length)lines=[t2];
}
return {title:(document.title||'').trim(),text:lines.join('\n\n')};
"""
        ),
        Entry(
            id = "catalog-scribble-hub", name = "Scribble Hub",
            kind = SourceKind.NOVEL, lang = "en",
            baseUrl = "https://www.scribblehub.com/",
            searchUrl = "https://www.scribblehub.com/?s={query}&post_type=fictionposts",
            popularUrl = "https://www.scribblehub.com/series-ranking/",
            latestUrl = "https://www.scribblehub.com/latest-series/",
            verified = false,
            note = "Not yet phone-verified",
            scriptSearch = """
var seen={},out=[];
var items=document.querySelectorAll('.search_main_box, .fiction-list-item');
for(var i=0;i<items.length&&out.length<40;i++){
  var a=items[i].querySelector('.search_title a, a[href*="/series/"]');
  if(!a)continue;
  var href=a.href.split('?')[0];
  if(seen[href])continue;
  var img=items[i].querySelector('img');
  var authorEl=items[i].querySelector('a[href*="/profile/"]');
  seen[href]=1;
  out.push({title:(a.innerText||'').trim(),url:href,
            cover:img?(img.src||img.getAttribute('data-src')||''):'',
            author:authorEl?(authorEl.innerText||'').trim():''});
}
return out;
""",
            scriptChapters = """
for(var w=0;w<15&&!document.querySelector('a[href*="/read/"]');w++)
  await new Promise(function(r){setTimeout(r,400);});
var seen={},out=[];
var links=document.querySelectorAll('.toc_ol a[href*="/read/"], a[href*="/read/"][href*="/chapter/"]');
for(var i=0;i<links.length;i++){
  var href=links[i].href.split('?')[0];
  if(seen[href])continue;
  seen[href]=1;
  out.push({title:(links[i].innerText||'').trim().replace(/\s+/g,' '),url:href});
}
return out;
""",
            scriptPages = """
var root=document.querySelector('#chp_raw, .chp_raw, .chapter-content');
if(!root)throw new Error('Scribble Hub chapter text not found');
var lines=[];
var ps=root.querySelectorAll('p');
for(var i=0;i<ps.length;i++){var t=(ps[i].innerText||'').trim();if(t)lines.push(t);}
var h=document.querySelector('.chapter-title, h1');
return {title:h?(h.innerText||'').trim():(document.title||'').trim(),text:lines.join('\n\n')};
"""
        ),
        Entry(
            id = "catalog-xiaoshuo-com-tw", name = "Xiaoshuo.com.tw （繁體小說網）",
            kind = SourceKind.NOVEL, lang = "zh",
            baseUrl = "https://www.xiaoshuo.com.tw/",
            searchUrl = "https://www.xiaoshuo.com.tw/",
            popularUrl = "https://www.xiaoshuo.com.tw/",
            verified = true,
            note = "Partially verified live; some steps need phone check",
            scriptSearch = """
var seen={},out=[];
var links=document.querySelectorAll('a[href]');
for(var i=0;i<links.length&&out.length<40;i++){
  var a=links[i],href=a.href.split('?')[0];
  var m=href.match(/^https:\/\/www\.xiaoshuo\.com\.tw\/(\d+)\/${'$'}/);
  if(!m||seen[href])continue;
  var t=(a.innerText||'').trim().replace(/\s+/g,' ');
  if(t.length<2)continue;
  if(QUERY&&t.indexOf(QUERY)<0)continue;
  seen[href]=1;
  out.push({title:t,url:href,cover:'',author:''});
}
return out;
""",
            scriptChapters = """
var seen={},out=[];
var links=document.querySelectorAll('.panel-chapterlist a[href${'$'}=".html"]');
for(var i=0;i<links.length;i++){
  var href=new URL(links[i].getAttribute('href'),location.href).href;
  if(!/\/\d+\/\d+\.html${'$'}/.test(href)||seen[href])continue;
  seen[href]=1;
  out.push({title:(links[i].innerText||'').trim().replace(/\s+/g,' '),url:href});
}
return out;
""",
            scriptPages = """
var root=document.querySelector('.panel-readcontent .content, .read-container .content, .content');
if(!root)throw new Error('Xiaoshuo chapter text not found');
var lines=[];
var ps=root.querySelectorAll('p');
for(var i=0;i<ps.length;i++){var t=(ps[i].innerText||'').trim();if(t)lines.push(t);}
if(lines.join('').length<100){
  var t2=(root.innerText||'').trim();
  if(t2.length>lines.join('').length)lines=[t2];
}
return {title:(document.title||'').replace(/\s*-\s*繁體小說網.*${'$'}/,'').trim(),text:lines.join('\n\n')};
"""
        ),
        Entry(
            id = "catalog-czbooks-net", name = "czbooks.net",
            kind = SourceKind.NOVEL, lang = "zh",
            baseUrl = "https://czbooks.net/",
            searchUrl = "https://czbooks.net/search?q={query}",
            popularUrl = "https://czbooks.net/",
            verified = false,
            note = "Not yet phone-verified",
            scriptSearch = """
for(var w=0;w<15&&!document.querySelector('a[href*="/n/"]');w++)
  await new Promise(function(r){setTimeout(r,400);});
var seen={},out=[];
var links=document.querySelectorAll('a[href*="/n/"]');
for(var i=0;i<links.length&&out.length<40;i++){
  var a=links[i],href=a.href.split('?')[0];
  if(!/\/n\/[a-z0-9]+${'$'}/i.test(href)||seen[href])continue;
  var img=a.querySelector('img')||(a.parentElement?a.parentElement.querySelector('img'):null);
  var t=(a.innerText||'').trim().split('\n')[0].trim();
  if(t.length<2)continue;
  seen[href]=1;
  out.push({title:t,url:href,cover:img?(img.src||img.getAttribute('data-src')||''):'',author:''});
}
return out;
""",
            scriptChapters = """
var seen={},out=[];
var links=document.querySelectorAll('a[href*="/n/"]');
for(var i=0;i<links.length;i++){
  var href=links[i].href.split('?')[0];
  if(!/\/n\/[a-z0-9]+\/[a-z0-9]+${'$'}/i.test(href)||seen[href])continue;
  var t=(links[i].innerText||'').trim().replace(/\s+/g,' ');
  if(!t)continue;
  seen[href]=1;
  out.push({title:t,url:href});
}
return out;
""",
            scriptPages = """
var root=document.querySelector('.content, #content, .chapter-content, article');
if(!root)throw new Error('czbooks chapter text not found');
var lines=[];
var ps=root.querySelectorAll('p');
for(var i=0;i<ps.length;i++){var t=(ps[i].innerText||'').trim();if(t)lines.push(t);}
if(lines.join('').length<100){
  var t2=(root.innerText||'').trim();
  if(t2.length>lines.join('').length)lines=[t2];
}
return {title:(document.title||'').trim(),text:lines.join('\n\n')};
"""
        ),
        Entry(
            id = "catalog-fanqie-novel", name = "Fanqie Novel （番茄小说）",
            kind = SourceKind.NOVEL, lang = "zh",
            baseUrl = "https://fanqienovel.com/",
            searchUrl = "https://fanqienovel.com/search/{query}",
            popularUrl = "https://fanqienovel.com/",
            verified = false,
            note = "Not yet phone-verified",
            scriptSearch = """
for(var w=0;w<25&&!document.querySelector('a[href*="/page/"]');w++)
  await new Promise(function(r){setTimeout(r,400);});
var seen={},out=[];
var links=document.querySelectorAll('a[href*="/page/"]');
for(var i=0;i<links.length&&out.length<40;i++){
  var a=links[i],href=a.href.split('?')[0];
  if(!/\/page\/\d+${'$'}/.test(href)||seen[href])continue;
  var img=a.querySelector('img')||(a.parentElement?a.parentElement.querySelector('img'):null);
  var t=(a.innerText||'').trim().split('\n').filter(function(x){return x.trim().length>1;})[0]||'';
  if(t.length<2)continue;
  seen[href]=1;
  out.push({title:t.trim(),url:href,cover:img?(img.src||''):'',author:''});
}
return out;
""",
            scriptChapters = """
for(var w=0;w<25&&!document.querySelector('a[href*="/reader/"]');w++)
  await new Promise(function(r){setTimeout(r,400);});
var seen={},out=[];
var links=document.querySelectorAll('a[href*="/reader/"]');
for(var i=0;i<links.length;i++){
  var href=links[i].href.split('?')[0];
  if(!/\/reader\/\d+${'$'}/.test(href)||seen[href])continue;
  var t=(links[i].innerText||'').trim().replace(/\s+/g,' ');
  seen[href]=1;
  out.push({title:t||('Chapter '+(out.length+1)),url:href});
}
return out;
""",
            scriptPages = """
for(var w=0;w<25;w++){
  var box=document.querySelector('.muye-reader-content, .reader-content, [class*="reader"]');
  if(box&&(box.innerText||'').trim().length>200)break;
  await new Promise(function(r){setTimeout(r,400);});
}
var root=document.querySelector('.muye-reader-content, .reader-content')||document.body;
var lines=[];
var ps=root.querySelectorAll('p');
for(var i=0;i<ps.length;i++){var t=(ps[i].innerText||'').trim();if(t)lines.push(t);}
if(lines.join('').length<100)throw new Error('Fanqie chapter text not loaded');
var h=document.querySelector('h1, .muye-reader-title');
return {title:h?(h.innerText||'').trim():(document.title||'').trim(),text:lines.join('\n\n')};
"""
        ),
        Entry(
            id = "catalog-qidian", name = "Qidian （起点中文网）",
            kind = SourceKind.NOVEL, lang = "zh",
            baseUrl = "https://www.qidian.com/",
            searchUrl = "https://www.qidian.com/search?kw={query}",
            popularUrl = "https://www.qidian.com/rank/",
            verified = false,
            note = "Not yet phone-verified",
            scriptSearch = """
for(var w=0;w<20&&!document.querySelector('a[href*="/book/"]');w++)
  await new Promise(function(r){setTimeout(r,400);});
var seen={},out=[];
var links=document.querySelectorAll('a[href*="/book/"]');
for(var i=0;i<links.length&&out.length<40;i++){
  var a=links[i],href=a.href.split('?')[0];
  if(!/\/book\/\d+\/?${'$'}/.test(href)||seen[href])continue;
  var t=(a.innerText||'').trim().split('\n')[0].trim();
  if(t.length<2)continue;
  var row=a.closest('li')||a.parentElement;
  var img=row?row.querySelector('img'):null;
  seen[href]=1;
  out.push({title:t,url:href,cover:img?(img.src||img.getAttribute('data-src')||''):'',author:''});
}
return out;
""",
            scriptChapters = """
for(var w=0;w<20&&!document.querySelector('a[href*="/chapter/"]');w++)
  await new Promise(function(r){setTimeout(r,400);});
var seen={},out=[];
var links=document.querySelectorAll('a[href*="/chapter/"]');
for(var i=0;i<links.length;i++){
  var href=links[i].href.split('?')[0];
  if(!/\/chapter\/\d+\/\d+\/?${'$'}/.test(href)||seen[href])continue;
  var t=(links[i].innerText||'').trim().replace(/\s+/g,' ');
  if(!t)continue;
  seen[href]=1;
  out.push({title:t,url:href});
}
return out;
""",
            scriptPages = """
for(var w=0;w<20;w++){
  var box=document.querySelector('.read-content, #j_readContent, .text-content');
  if(box&&(box.innerText||'').trim().length>200)break;
  await new Promise(function(r){setTimeout(r,400);});
}
var root=document.querySelector('.read-content, #j_readContent, .text-content');
if(!root)throw new Error('Qidian chapter text not found (VIP/login?)');
var lines=[];
var ps=root.querySelectorAll('p');
for(var i=0;i<ps.length;i++){var t=(ps[i].innerText||'').trim();if(t)lines.push(t);}
if(lines.join('').length<100)throw new Error('Qidian chapter text empty (VIP/login?)');
var h=document.querySelector('.j_chapterName, h1, .text-head h3');
return {title:h?(h.innerText||'').trim():(document.title||'').trim(),text:lines.join('\n\n')};
"""
        ),
    )
}
