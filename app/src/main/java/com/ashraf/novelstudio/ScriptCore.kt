package com.ashraf.novelstudio

/**
 * Pure user-script logic (no Android types) so it can be unit-tested on the JVM.
 *
 * Safety contract: a user script may run ONLY in the reader (novel/webtoon) pane.
 * It must never run in the chatbot pane, in the hidden prefetch pane, or on a
 * chatbot/login host even if that host is opened inside the reader pane.
 */
object ScriptCore {

    enum class Pane { READER, CHATBOT, PREFETCH }

    data class UserScript(
        val id: String,
        var name: String,
        var code: String,
        var enabled: Boolean = false,
        /** Match patterns / include globs / plain domains. Empty or "*" = all sites. */
        var sites: List<String> = listOf("*"),
        var excludes: List<String> = emptyList(),
        /** "document-start" or "document-end". */
        var runAt: String = "document-end",
        var description: String = "",
        var version: String = "",
        var builtin: Boolean = false
    )

    /** Hosts that must never receive user scripts (chatbots + login pages). */
    val protectedHosts = listOf(
        "chatgpt.com", "openai.com", "gemini.google.com", "claude.ai", "anthropic.com",
        "deepseek.com", "grok.com", "accounts.google.com", "login.microsoftonline.com"
    )

    fun isProtectedHost(host: String?): Boolean {
        val h = (host ?: return false).lowercase().removePrefix("www.")
        return protectedHosts.any { h == it || h.endsWith(".$it") }
    }

    fun hostOf(url: String): String {
        val s = url.trim()
        val afterScheme = s.substringAfter("://", s)
        return afterScheme.substringBefore('/').substringBefore('?').substringBefore('#')
            .substringAfter('@').substringBefore(':').lowercase()
    }

    /**
     * The single gate every injection path must pass. [pane] is decided by the
     * caller from WHICH WebView it is, never from the page URL, so a script
     * cannot talk its way into the chatbot pane.
     */
    fun shouldRun(script: UserScript, pane: Pane, url: String): Boolean {
        if (pane != Pane.READER) return false
        if (!script.enabled) return false
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) return false
        if (isProtectedHost(hostOf(url))) return false
        if (script.excludes.any { matchesPattern(it, url) }) return false
        val sites = script.sites.map { it.trim() }.filter { it.isNotEmpty() }
        if (sites.isEmpty()) return true
        return sites.any { matchesPattern(it, url) }
    }

    /**
     * One site entry can be:
     *  - "*" (all sites pattern)    -> every site
     *  - "example.com"              -> that domain and its subdomains
     *  - "*.example.com"            -> subdomains of example.com
     *  - "https://example.com/..."  -> userscript @match pattern
     *  - "*example.com/chapter..."  -> @include glob over the whole URL
     */
    fun matchesPattern(pattern: String, url: String): Boolean {
        val p = pattern.trim()
        if (p.isEmpty()) return false
        if (p == "*" || p == "*://*/*" || p == "http*://*/*") return true
        val host = hostOf(url)
        // Plain domain (no scheme, no path, no glob except a leading "*.")
        if (!p.contains("://") && !p.contains('/')) {
            val d = p.lowercase().removePrefix("www.")
            return if (d.startsWith("*.")) {
                val base = d.substring(2)
                host != base && host.endsWith(".$base")
            } else {
                host == d || host.endsWith(".$d")
            }
        }
        // @match style: scheme://host/path
        val m = Regex("""^(\*|https?|http\*)://([^/]+)(/.*)?$""").matchEntire(p)
        if (m != null) {
            val (scheme, hostPat, pathPat) = m.destructured
            val urlScheme = url.substringBefore("://", "").lowercase()
            if (scheme != "*" && scheme != "http*" && scheme != urlScheme) return false
            val hp = hostPat.lowercase()
            val hostOk = when {
                hp == "*" -> true
                hp.startsWith("*.") -> {
                    val base = hp.substring(2)
                    host == base || host.endsWith(".$base")
                }
                else -> host == hp.removePrefix("www.") || host == hp
            }
            if (!hostOk) return false
            val path = "/" + url.substringAfter("://", url).substringAfter('/', "")
            return globMatch(pathPat.ifEmpty { "/*" }, path)
        }
        // @include glob over the full URL
        return globMatch(p, url)
    }

    /** Glob where "*" matches any run of characters; everything else is literal. */
    fun globMatch(pattern: String, value: String): Boolean {
        val rx = StringBuilder("^")
        for (c in pattern) {
            if (c == '*') rx.append(".*") else rx.append(Regex.escape(c.toString()))
        }
        rx.append("$")
        return Regex(rx.toString(), RegexOption.IGNORE_CASE).matches(value)
    }

    data class Metadata(
        val name: String = "",
        val description: String = "",
        val version: String = "",
        val matches: List<String> = emptyList(),
        val includes: List<String> = emptyList(),
        val excludes: List<String> = emptyList(),
        val runAt: String = ""
    )

    /** Reads a ==UserScript== metadata block (Greasy Fork format). */
    fun parseMetadata(code: String): Metadata {
        val start = code.indexOf("==UserScript==")
        if (start < 0) return Metadata()
        val end = code.indexOf("==/UserScript==", start)
        val block = if (end > start) code.substring(start, end) else code.substring(start)
        var name = ""; var desc = ""; var ver = ""; var runAt = ""
        val matches = ArrayList<String>(); val includes = ArrayList<String>(); val excludes = ArrayList<String>()
        for (raw in block.lines()) {
            val line = raw.trim().removePrefix("//").trim()
            if (!line.startsWith("@")) continue
            val key = line.substring(1).substringBefore(' ').substringBefore('\t').trim().lowercase()
            val value = line.substring(1 + key.length).trim()
            if (value.isEmpty()) continue
            when (key) {
                "name" -> if (name.isEmpty()) name = value
                "description" -> if (desc.isEmpty()) desc = value
                "version" -> ver = value
                "match" -> matches.add(value)
                "include" -> includes.add(value)
                "exclude", "exclude-match" -> excludes.add(value)
                "run-at" -> runAt = value.lowercase()
            }
        }
        return Metadata(name, desc, ver, matches, includes, excludes, runAt)
    }

    /** Builds a script from pasted/imported code, honouring its metadata block. */
    fun fromCode(id: String, code: String, fallbackName: String = ""): UserScript {
        val meta = parseMetadata(code)
        val sites = (meta.matches + meta.includes).distinct()
        return UserScript(
            id = id,
            name = meta.name.ifBlank { fallbackName.ifBlank { "Untitled script" } },
            code = code,
            enabled = false,
            sites = if (sites.isEmpty()) listOf("*") else sites,
            excludes = meta.excludes,
            runAt = if (meta.runAt == "document-start" || meta.runAt == "document-body") "document-start" else "document-end",
            description = meta.description,
            version = meta.version
        )
    }

    private fun jsString(s: String): String {
        val b = StringBuilder("\"")
        for (c in s) when (c) {
            '"' -> b.append("\\\"")
            '\\' -> b.append("\\\\")
            '\n' -> b.append("\\n")
            '\r' -> b.append("\\r")
            '<' -> b.append("\\u003c")
            else -> if (c.code < 0x20) b.append(String.format("\\u%04x", c.code)) else b.append(c)
        }
        return b.append('"').toString()
    }

    /**
     * Wraps user code for injection. The wrapper re-checks the protected-host
     * list inside the page (defence in depth) and provides the small GM_* surface
     * most Greasy Fork scripts need. [urlKey] makes SPA re-injection run the
     * script once per URL instead of stacking copies on the same chapter.
     */
    fun wrap(script: UserScript, urlKey: String): String {
        val protected = protectedHosts.joinToString(",") { jsString(it) }
        val sites = script.sites.joinToString(",") { jsString(it) }
        val excludes = script.excludes.joinToString(",") { jsString(it) }
        return """
(function(){
  try{
    var host=(location.hostname||"").toLowerCase().replace(/^www\./,"");
    var bad=[$protected];
    for(var i=0;i<bad.length;i++){ if(host===bad[i]||host.endsWith("."+bad[i])) return; }
    function glob(p,v){var r="^";for(var j=0;j<p.length;j++){var c=p[j];r+=(c==="*")?".*":c.replace(/[.+?^${'$'}{}()|[\]\\]/g,"\\${'$'}&");}return new RegExp(r+"${'$'}","i").test(v);}
    function siteOk(p){
      p=String(p||"").trim(); if(!p)return false;
      if(p==="*"||p==="*://*/*"||p==="http*://*/*")return true;
      if(p.indexOf("://")<0&&p.indexOf("/")<0){
        var d=p.toLowerCase().replace(/^www\./,"");
        if(d.indexOf("*.")===0){var b=d.substring(2);return host!==b&&host.endsWith("."+b);}
        return host===d||host.endsWith("."+d);
      }
      var m=p.match(/^(\*|https?|http\*):\/\/([^\/]+)(\/.*)?${'$'}/);
      if(m){
        if(m[1]!=="*"&&m[1]!=="http*"&&m[1]!==location.protocol.replace(":",""))return false;
        var hp=m[2].toLowerCase();
        var hok=hp==="*"||(hp.indexOf("*.")===0?(host===hp.substring(2)||host.endsWith(hp.substring(1))):(host===hp||host===hp.replace(/^www\./,"")));
        return hok&&glob(m[3]||"/*",location.pathname+location.search);
      }
      return glob(p,location.href);
    }
    var sites=[$sites], excludes=[$excludes];
    for(var e=0;e<excludes.length;e++){ if(siteOk(excludes[e])) return; }
    if(sites.length&&!sites.some(siteOk)) return;
    window.__nsScripts=window.__nsScripts||{};
    var key=${jsString(script.id + "@" + urlKey)};
    if(window.__nsScripts[key]) return;
    window.__nsScripts[key]=true;
    var GM_info={script:{name:${jsString(script.name)},version:${jsString(script.version)}},scriptHandler:"ToonSensei"};
    var unsafeWindow=window;
    function GM_addStyle(css){var s=document.createElement("style");s.textContent=css;(document.head||document.documentElement).appendChild(s);return s;}
    function GM_getValue(k,d){try{var v=localStorage.getItem("__ns_gm_"+${jsString(script.id)}+"_"+k);return v===null?d:JSON.parse(v);}catch(e){return d;}}
    function GM_setValue(k,v){try{localStorage.setItem("__ns_gm_"+${jsString(script.id)}+"_"+k,JSON.stringify(v));}catch(e){}}
    function GM_deleteValue(k){try{localStorage.removeItem("__ns_gm_"+${jsString(script.id)}+"_"+k);}catch(e){}}
    function GM_log(){try{console.log.apply(console,arguments);}catch(e){}}
    function GM_xmlhttpRequest(o){
      try{
        fetch(o.url,{method:o.method||"GET",headers:o.headers||{},body:o.data||undefined,credentials:"include"})
          .then(function(r){return r.text().then(function(t){if(o.onload)o.onload({status:r.status,responseText:t,finalUrl:r.url});});})
          .catch(function(e){if(o.onerror)o.onerror(e);});
      }catch(e){if(o.onerror)o.onerror(e);}
    }
    (function(){
${script.code}
    })();
  }catch(e){ try{console.warn("[ToonSensei script] "+${jsString(script.name)}+": "+e);}catch(x){} }
})();
""".trimIndent()
    }

    /** Starter scripts shipped disabled; the user turns on what they want. */
    fun builtins(): List<UserScript> = listOf(
        UserScript(
            id = "builtin-unlock-copy",
            name = "Unlock copy",
            description = "Select and copy text on sites that block it.",
            enabled = false,
            sites = listOf("*"),
            runAt = "document-start",
            builtin = true,
            code = """
// ==UserScript==
// @name         Unlock copy
// @description  Select and copy text on sites that block it.
// @match        *://*/*
// @run-at       document-start
// ==/UserScript==
(function () {
  var css = '*{user-select:text!important;-webkit-user-select:text!important;-webkit-touch-callout:default!important}';
  function add() {
    if (document.getElementById('__ns_unlock_style')) return;
    var s = document.createElement('style');
    s.id = '__ns_unlock_style';
    s.textContent = css;
    (document.head || document.documentElement).appendChild(s);
  }
  add();
  document.addEventListener('DOMContentLoaded', add);
  ['copy', 'cut', 'selectstart', 'contextmenu'].forEach(function (t) {
    document.addEventListener(t, function (e) { e.stopPropagation(); }, true);
  });
  try { document.oncopy = null; document.onselectstart = null; document.oncontextmenu = null; } catch (e) {}
})();
""".trimIndent()
        ),
        UserScript(
            id = "builtin-remove-ad-overlays",
            name = "Remove ad overlays",
            description = "Hides full-screen ad walls, pop-under shields and sticky ad bars.",
            enabled = false,
            sites = listOf("*"),
            runAt = "document-end",
            builtin = true,
            code = """
// ==UserScript==
// @name         Remove ad overlays
// @description  Hides full-screen ad walls, pop-under shields and sticky ad bars.
// @match        *://*/*
// @run-at       document-end
// ==/UserScript==
(function () {
  var SEL = '[class*="ad-overlay"],[id*="ad-overlay"],[class*="popup-ad"],[id*="popup-ad"],' +
    '[class*="interstitial"],[id*="interstitial"],[class*="sticky-ad"],[id*="sticky-ad"],' +
    'ins.adsbygoogle,iframe[src*="doubleclick"],iframe[src*="googlesyndication"]';
  function clean() {
    try {
      document.querySelectorAll(SEL).forEach(function (e) { e.style.setProperty('display', 'none', 'important'); });
      if (document.body) {
        document.body.style.setProperty('overflow', 'auto', 'important');
        document.documentElement.style.setProperty('overflow', 'auto', 'important');
      }
    } catch (e) {}
  }
  clean();
  new MutationObserver(clean).observe(document.documentElement, { childList: true, subtree: true });
})();
""".trimIndent()
        ),
        UserScript(
            id = "builtin-hide-sticky-bars",
            name = "Hide sticky bars",
            description = "Hides fixed top/bottom bars that cover the chapter text.",
            enabled = false,
            sites = listOf("*"),
            runAt = "document-end",
            builtin = true,
            code = """
// ==UserScript==
// @name         Hide sticky bars
// @description  Hides fixed top/bottom bars that cover the chapter text.
// @match        *://*/*
// @run-at       document-end
// ==/UserScript==
(function () {
  function clean() {
    try {
      document.querySelectorAll('body *').forEach(function (e) {
        var st = getComputedStyle(e);
        if (st.position !== 'fixed') return;
        var r = e.getBoundingClientRect();
        if (r.height > 0 && r.height < 140 && r.width > window.innerWidth * 0.8 &&
            (r.top < 4 || r.bottom > window.innerHeight - 4)) {
          e.style.setProperty('display', 'none', 'important');
        }
      });
    } catch (e) {}
  }
  setTimeout(clean, 600);
})();
""".trimIndent()
        )
    )
}
