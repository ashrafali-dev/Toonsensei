package com.ashraf.novelstudio

/**
 * Pure ABP/uBlock-style filter logic (no Android types) so it can be unit-tested
 * on the JVM and reused by AdBlock.
 *
 * Supported subset (Via-browser level, not a full uBlock engine):
 *  - network rules: ||domain^, ||domain/path, |anchor, pattern|, * wildcards,
 *    ^ separator, @@ exceptions, hosts-file lines (0.0.0.0 domain)
 *  - options: $third-party / ~third-party, domain=a|~b, script, image,
 *    stylesheet, xmlhttprequest, subdocument, document, media, font, other,
 *    match-case, important. Rules with options we cannot honour (redirect=,
 *    csp=, removeparam, scriptlets, procedural cosmetics...) are skipped and
 *    counted, never half-applied.
 *  - cosmetic rules: ##selector, domain##selector, ~domain##selector,
 *    #@# exceptions.
 *
 * Performance: host-anchored rules live in hash maps keyed by domain, plain
 * pattern rules are indexed by a required token, so a request only tests the
 * handful of rules that can possibly match instead of scanning 80k+ rules.
 */
object FilterCore {

    class NetRule(
        val raw: String,
        val exception: Boolean,
        /** Domain for ||domain rules, else null. */
        val host: String?,
        /** Pattern matched against the URL (for || rules: the part after the host). */
        val pattern: String,
        val anchorStart: Boolean,
        val anchorEnd: Boolean,
        val thirdParty: Boolean?,          // null = either
        val types: Set<String>,            // empty = any type
        val negTypes: Set<String>,
        val domains: List<String>,         // $domain= entries, "~x" = excluded
        val matchCase: Boolean
    )

    class Parsed {
        val hostOnly = HashSet<String>()                       // ||domain^ with no path/options
        val hostOnlyExceptions = HashSet<String>()
        val hostRules = HashMap<String, MutableList<NetRule>>() // ||domain/path...
        val tokenRules = HashMap<String, MutableList<NetRule>>() // pattern rules by required token
        val alwaysRules = ArrayList<NetRule>()                  // pattern rules with no usable token
        val genericCosmetic = LinkedHashSet<String>()
        val domainCosmetic = HashMap<String, MutableList<String>>()
        val cosmeticExceptions = HashSet<String>()              // selectors excepted everywhere
        val domainCosmeticExceptions = HashMap<String, MutableSet<String>>()
        var networkCount = 0
        var cosmeticCount = 0
        var skipped = 0
        val total: Int get() = networkCount + cosmeticCount

        // Aho-Corasick automaton over the required tokens, built once after
        // parsing so each request scans its URL a single time instead of
        // testing thousands of tokens with contains().
        internal var acNext: Array<HashMap<Char, Int>>? = null
        internal var acFail: IntArray? = null
        internal var acOut: Array<MutableList<NetRule>?>? = null

        fun buildIndex() {
            val next = ArrayList<HashMap<Char, Int>>()
            val out = ArrayList<MutableList<NetRule>?>()
            next.add(HashMap()); out.add(null)
            for ((token, rules) in tokenRules) {
                var node = 0
                for (c in token) {
                    val nxt = next[node][c]
                    if (nxt == null) {
                        next[node][c] = next.size
                        node = next.size
                        next.add(HashMap()); out.add(null)
                    } else node = nxt
                }
                val list = out[node] ?: ArrayList<NetRule>().also { out[node] = it }
                list.addAll(rules)
            }
            val fail = IntArray(next.size)
            val queue = ArrayDeque<Int>()
            for ((_, child) in next[0]) { fail[child] = 0; queue.addLast(child) }
            while (queue.isNotEmpty()) {
                val node = queue.removeFirst()
                // Inherit outputs through the failure link.
                val f = fail[node]
                if (f != node && out[f] != null) {
                    val list = out[node] ?: ArrayList<NetRule>().also { out[node] = it }
                    list.addAll(out[f]!!)
                }
                for ((c, child) in next[node]) {
                    var s = fail[node]
                    while (s != 0 && !next[s].containsKey(c)) s = fail[s]
                    fail[child] = next[s][c] ?: 0
                    if (fail[child] == child) fail[child] = 0
                    queue.addLast(child)
                }
            }
            acNext = next.toTypedArray()
            acFail = fail
            acOut = out.toTypedArray()
        }

        internal fun tokenCandidates(lowerUrl: String, into: MutableList<NetRule>) {
            val next = acNext
            if (next == null) {
                for ((token, rules) in tokenRules) if (lowerUrl.contains(token)) into.addAll(rules)
                return
            }
            val fail = acFail!!; val out = acOut!!
            var node = 0
            for (c in lowerUrl) {
                while (node != 0 && !next[node].containsKey(c)) node = fail[node]
                node = next[node][c] ?: 0
                out[node]?.let { into.addAll(it) }
            }
        }
    }

    private val typeOptions = setOf(
        "script", "image", "stylesheet", "xmlhttprequest", "subdocument",
        "document", "media", "font", "other", "object", "ping", "websocket"
    )
    private val unsupportedOptions = listOf(
        "redirect", "redirect-rule", "csp", "removeparam", "rewrite", "header",
        "badfilter", "generichide", "genericblock", "specifichide", "elemhide",
        "popup", "popunder", "inline-script", "inline-font", "mp4", "denyallow",
        "permissions", "cookie", "replace", "urltransform", "to=", "from=", "method="
    )

    fun parse(text: String, into: Parsed = Parsed()): Parsed {
        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("!") || line.startsWith("[Adblock")) continue
            if (line.startsWith("#") && !line.contains("##") && !line.contains("#@#")) {
                // hosts-file comment or plain comment
                continue
            }
            try {
                parseLine(line, into)
            } catch (_: Exception) {
                into.skipped++
            }
        }
        return into
    }

    private fun parseLine(line: String, out: Parsed) {
        // Cosmetic: [domains]##selector / #@# / #?# / #$# / ##+js(...)
        val hashIdx = cosmeticMarkerIndex(line)
        if (hashIdx >= 0) {
            parseCosmetic(line, hashIdx, out)
            return
        }
        // Hosts file: 0.0.0.0 ads.example.com
        val hostsMatch = Regex("""^(?:0\.0\.0\.0|127\.0\.0\.1|::1)\s+([a-z0-9.-]+\.[a-z]{2,})$""", RegexOption.IGNORE_CASE)
            .matchEntire(line)
        if (hostsMatch != null) {
            out.hostOnly.add(hostsMatch.groupValues[1].lowercase())
            out.networkCount++
            return
        }
        parseNetwork(line, out)
    }

    private fun cosmeticMarkerIndex(line: String): Int {
        // The marker is the first ##, #@#, #?# or #$# that is not inside a URL pattern.
        var i = 0
        while (i < line.length - 1) {
            if (line[i] == '#') {
                val rest = line.substring(i)
                if (rest.startsWith("##") || rest.startsWith("#@#") ||
                    rest.startsWith("#?#") || rest.startsWith("#$#") || rest.startsWith("#%#")
                ) return i
            }
            i++
        }
        return -1
    }

    private fun parseCosmetic(line: String, markerIdx: Int, out: Parsed) {
        val domainsPart = line.substring(0, markerIdx)
        val rest = line.substring(markerIdx)
        val exception: Boolean
        val selector: String
        when {
            rest.startsWith("##") -> { exception = false; selector = rest.substring(2) }
            rest.startsWith("#@#") -> { exception = true; selector = rest.substring(3) }
            else -> { out.skipped++; return } // procedural / scriptlet / style rules
        }
        val sel = selector.trim()
        // Scriptlets (##+js(...)) and empty selectors are not plain CSS.
        if (sel.isEmpty() || sel.startsWith("+js(") || sel.contains(":has-text(") ||
            sel.contains(":contains(") || sel.contains(":xpath(") || sel.contains(":style(")
        ) {
            out.skipped++
            return
        }
        val domains = domainsPart.split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        if (domains.isEmpty()) {
            if (exception) out.cosmeticExceptions.add(sel) else out.genericCosmetic.add(sel)
            out.cosmeticCount++
            return
        }
        for (d in domains) {
            if (exception) {
                out.domainCosmeticExceptions.getOrPut(d.removePrefix("~")) { HashSet() }.add(sel)
            } else {
                out.domainCosmetic.getOrPut(d) { ArrayList() }.add(sel)
            }
        }
        out.cosmeticCount++
    }

    private fun parseNetwork(line: String, out: Parsed) {
        var s = line
        var exception = false
        if (s.startsWith("@@")) { exception = true; s = s.substring(2) }
        if (s.isEmpty()) { out.skipped++; return }

        // Split $options (last $ that starts an option list). A $ inside a
        // pattern is rare; ABP treats the first $ followed by a known option
        // shape as the separator, so scan for that.
        var pattern = s
        var options = ""
        val dollar = findOptionsStart(s)
        if (dollar >= 0) {
            pattern = s.substring(0, dollar)
            options = s.substring(dollar + 1)
        }
        if (pattern.isEmpty()) { out.skipped++; return }

        var thirdParty: Boolean? = null
        val types = HashSet<String>(); val negTypes = HashSet<String>()
        val domains = ArrayList<String>()
        var matchCase = false
        if (options.isNotEmpty()) {
            for (optRaw in options.split(',')) {
                val opt = optRaw.trim().lowercase()
                if (opt.isEmpty()) continue
                when {
                    opt == "third-party" -> thirdParty = true
                    opt == "~third-party" || opt == "first-party" -> thirdParty = false
                    opt == "match-case" -> matchCase = true
                    opt == "important" -> { /* treated as a normal rule */ }
                    opt.startsWith("domain=") ->
                        domains.addAll(opt.substring(7).split('|').map { it.trim() }.filter { it.isNotEmpty() })
                    opt in typeOptions -> types.add(opt)
                    opt.startsWith("~") && opt.substring(1) in typeOptions -> negTypes.add(opt.substring(1))
                    unsupportedOptions.any { opt.startsWith(it) } -> { out.skipped++; return }
                    else -> { out.skipped++; return }
                }
            }
        }

        var anchorStart = false
        var anchorEnd = false
        var host: String? = null
        var pat = pattern
        if (pat.startsWith("||")) {
            val rest = pat.substring(2)
            // Host runs until ^, /, *, : or end.
            var i = 0
            while (i < rest.length && rest[i] !in "^/*:") i++
            host = rest.substring(0, i).lowercase()
            pat = rest.substring(i)
            if (host.isEmpty() || !host.contains('.') && host != "localhost") { out.skipped++; return }
            // ||domain^  /  ||domain  with no options = pure host block.
            if ((pat.isEmpty() || pat == "^") && thirdParty == null && types.isEmpty() &&
                negTypes.isEmpty() && domains.isEmpty() && !matchCase
            ) {
                if (exception) out.hostOnlyExceptions.add(host) else out.hostOnly.add(host)
                out.networkCount++
                return
            }
            if (pat.startsWith("^")) pat = pat.substring(1).let { if (it.isEmpty()) "" else "^$it" }
        } else {
            if (pat.startsWith("|")) { anchorStart = true; pat = pat.substring(1) }
            if (pat.endsWith("|") && pat.length > 1) { anchorEnd = true; pat = pat.dropLast(1) }
        }
        if (pat.isEmpty() && host == null) { out.skipped++; return }

        val rule = NetRule(line, exception, host, pat, anchorStart, anchorEnd,
            thirdParty, types, negTypes, domains, matchCase)
        out.networkCount++
        if (host != null) {
            out.hostRules.getOrPut(host) { ArrayList() }.add(rule)
        } else {
            val token = requiredToken(pat)
            if (token == null) out.alwaysRules.add(rule)
            else out.tokenRules.getOrPut(token) { ArrayList() }.add(rule)
        }
    }

    private fun findOptionsStart(s: String): Int {
        var i = s.indexOf('$')
        while (i >= 0) {
            val after = s.substring(i + 1).lowercase()
            val head = after.substringBefore(',').substringBefore('=')
            if (head in typeOptions || head == "third-party" || head == "~third-party" ||
                head == "first-party" || head == "domain" || head == "match-case" ||
                head == "important" || unsupportedOptions.any { after.startsWith(it) } ||
                (head.startsWith("~") && head.substring(1) in typeOptions)
            ) return i
            i = s.indexOf('$', i + 1)
        }
        return -1
    }

    /** Longest literal alphanumeric run in the pattern; a match must contain it. */
    private fun requiredToken(pattern: String): String? {
        var best = ""
        var cur = StringBuilder()
        for (c in pattern.lowercase()) {
            if (c.isLetterOrDigit()) {
                cur.append(c)
            } else {
                if (cur.length > best.length) best = cur.toString()
                cur = StringBuilder()
            }
        }
        if (cur.length > best.length) best = cur.toString()
        return if (best.length >= 3) best else null
    }

    // ------------------------------------------------------------ matching

    fun hostMatches(host: String, domain: String): Boolean =
        host == domain || host.endsWith(".$domain")

    /** Registrable-ish root (last two labels); good enough for third-party checks. */
    fun root(host: String): String = host.split('.').takeLast(2).joinToString(".")

    fun guessType(url: String): String {
        val path = url.substringBefore('?').substringBefore('#').lowercase()
        val ext = path.substringAfterLast('.', "")
        return when (ext) {
            "js", "mjs" -> "script"
            "css" -> "stylesheet"
            "png", "jpg", "jpeg", "gif", "webp", "svg", "ico", "avif", "bmp" -> "image"
            "woff", "woff2", "ttf", "otf", "eot" -> "font"
            "mp4", "webm", "m3u8", "mp3", "ogg", "wav" -> "media"
            "json" -> "xmlhttprequest"
            "html", "htm", "php", "asp", "aspx", "jsp" -> "subdocument"
            else -> "other"
        }
    }

    /**
     * Returns the matching rule text, or null. Exceptions (@@) win over blocks.
     * [pageHost] is the host of the page making the request.
     */
    fun match(parsed: Parsed, url: String, pageHost: String?, type: String = guessType(url)): String? {
        val host = ScriptCore.hostOf(url)
        if (host.isEmpty()) return null
        // Exceptions first.
        if (hostSuffixIn(parsed.hostOnlyExceptions, host)) return null
        var block: String? = null
        if (hostSuffixIn(parsed.hostOnly, host)) block = "||$host^"

        val candidates = ArrayList<NetRule>()
        // Host-anchored rules for this host and its parents.
        var h = host
        while (true) {
            parsed.hostRules[h]?.let { candidates.addAll(it) }
            val dot = h.indexOf('.')
            if (dot < 0) break
            h = h.substring(dot + 1)
            if (!h.contains('.')) {
                parsed.hostRules[h]?.let { candidates.addAll(it) }
                break
            }
        }
        // Token-indexed pattern rules: only tokens present in the URL.
        parsed.tokenCandidates(url.lowercase(), candidates)
        candidates.addAll(parsed.alwaysRules)

        for (rule in candidates) {
            if (!ruleMatches(rule, url, host, pageHost, type)) continue
            if (rule.exception) return null
            if (block == null) block = rule.raw
        }
        return block
    }

    private fun hostSuffixIn(set: Set<String>, host: String): Boolean {
        var h = host
        while (true) {
            if (set.contains(h)) return true
            val dot = h.indexOf('.')
            if (dot < 0) return false
            h = h.substring(dot + 1)
        }
    }

    private fun ruleMatches(rule: NetRule, url: String, host: String, pageHost: String?, type: String): Boolean {
        if (rule.types.isNotEmpty() && type !in rule.types) return false
        if (type in rule.negTypes) return false
        if (rule.thirdParty != null) {
            val page = (pageHost ?: "").lowercase()
            val isThird = page.isNotEmpty() && root(page) != root(host)
            if (rule.thirdParty != isThird) return false
        }
        if (rule.domains.isNotEmpty()) {
            val page = (pageHost ?: "").lowercase()
            var included = false
            var hasPositive = false
            for (d in rule.domains) {
                if (d.startsWith("~")) {
                    if (page.isNotEmpty() && hostMatches(page, d.substring(1))) return false
                } else {
                    hasPositive = true
                    if (page.isNotEmpty() && hostMatches(page, d)) included = true
                }
            }
            if (hasPositive && !included) return false
        }
        if (rule.host != null) {
            if (!hostMatches(host, rule.host)) return false
            if (rule.pattern.isEmpty()) return true
            // Match the remainder against path+query of the URL.
            val afterHost = url.substringAfter("://", url).substringAfter('/', "")
            val tail = if (afterHost.isEmpty() && url.indexOf('/', url.indexOf("://") + 3) < 0) "" else "/$afterHost"
            return patternMatches(rule.pattern, tail, rule.anchorStart, rule.anchorEnd, rule.matchCase) ||
                patternMatches(rule.pattern, url, false, rule.anchorEnd, rule.matchCase)
        }
        return patternMatches(rule.pattern, url, rule.anchorStart, rule.anchorEnd, rule.matchCase)
    }

    /**
     * ABP pattern match: * = any run, ^ = separator (not a letter/digit/_-.%),
     * otherwise literal. Implemented without regex so 80k rules stay cheap.
     */
    fun patternMatches(pattern: String, value: String, anchorStart: Boolean, anchorEnd: Boolean, matchCase: Boolean): Boolean {
        val p = if (matchCase) pattern else pattern.lowercase()
        val v = if (matchCase) value else value.lowercase()
        val parts = p.split('*')
        var pos = 0
        for ((index, part) in parts.withIndex()) {
            if (part.isEmpty()) continue
            val found = indexOfPart(v, part, pos, anchorStart && index == 0)
            if (found < 0) return false
            pos = found + part.length
        }
        if (anchorEnd && !p.endsWith("*")) {
            // The last literal part must reach the end (allow a trailing ^ to
            // match end-of-string, handled inside indexOfPart).
            val last = parts.lastOrNull { it.isNotEmpty() } ?: return true
            val tailStart = v.length - last.replace("^", "").length
            if (tailStart < 0) return false
            return indexOfPart(v, last, tailStart, false) == tailStart || pos == v.length
        }
        return true
    }

    private fun indexOfPart(value: String, part: String, from: Int, anchored: Boolean): Int {
        if (!part.contains('^')) {
            val i = value.indexOf(part, from)
            return if (anchored && i != 0) -1 else i
        }
        // Part contains ^ separators: scan candidate positions.
        val firstSeg = part.substringBefore('^')
        var searchFrom = from
        while (searchFrom <= value.length) {
            val start = if (firstSeg.isEmpty()) searchFrom else value.indexOf(firstSeg, searchFrom)
            if (start < 0) return -1
            if (anchored && start != 0) return -1
            if (matchPartAt(value, part, start)) return start
            searchFrom = start + 1
        }
        return -1
    }

    private fun matchPartAt(value: String, part: String, start: Int): Boolean {
        var vi = start
        var pi = 0
        while (pi < part.length) {
            val pc = part[pi]
            if (pc == '^') {
                if (vi >= value.length) { pi++; continue }
                val vc = value[vi]
                if (vc.isLetterOrDigit() || vc == '_' || vc == '-' || vc == '.' || vc == '%') return false
                vi++; pi++
            } else {
                if (vi >= value.length || value[vi] != pc) return false
                vi++; pi++
            }
        }
        return true
    }

    /**
     * Cosmetic selectors for a page: domain-specific rules for the host and its
     * parents, plus generic rules (capped so one page load never parses a
     * megabyte of CSS), minus #@# exceptions.
     */
    fun cosmeticSelectors(parsed: Parsed, pageHost: String?, genericCap: Int = 4000): List<String> {
        val host = (pageHost ?: "").lowercase()
        val out = LinkedHashSet<String>()
        if (host.isNotEmpty()) {
            var h = host
            while (true) {
                parsed.domainCosmetic[h]?.let { out.addAll(it) }
                // ~domain## rules apply everywhere except that domain.
                val dot = h.indexOf('.')
                if (dot < 0) break
                h = h.substring(dot + 1)
            }
            for ((d, sels) in parsed.domainCosmetic) {
                if (d.startsWith("~") && !hostMatches(host, d.substring(1))) out.addAll(sels)
            }
        }
        var generic = 0
        for (sel in parsed.genericCosmetic) {
            if (generic >= genericCap) break
            // Only simple id/class/attribute selectors go in the generic set;
            // complex ones are the slow part of a giant stylesheet.
            if (sel.length <= 80) { out.add(sel); generic++ }
        }
        out.removeAll(parsed.cosmeticExceptions)
        if (host.isNotEmpty()) {
            var h = host
            while (true) {
                parsed.domainCosmeticExceptions[h]?.let { out.removeAll(it) }
                val dot = h.indexOf('.')
                if (dot < 0) break
                h = h.substring(dot + 1)
            }
        }
        return out.toList()
    }
}
