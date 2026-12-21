// Wiring checks for user scripts + filter subscriptions.
// Behavioural tests live in ScriptFilterCoreTest.kt (JUnit, pure JVM logic);
// this file guards the Android wiring that JUnit cannot see, above all the
// safety rule: user scripts only ever touch the reader pane (novelWv), never
// the chatbot pane (chatWv / aheadChatWv) or the hidden prefetch pane.
const fs = require("node:fs");
const assert = require("node:assert/strict");

const read = (p) => fs.readFileSync(p, "utf8");
const main = read("app/src/main/java/com/ashraf/novelstudio/MainActivity.kt");
const adblock = read("app/src/main/java/com/ashraf/novelstudio/AdBlock.kt");
const scriptCore = read("app/src/main/java/com/ashraf/novelstudio/ScriptCore.kt");
const filterCore = read("app/src/main/java/com/ashraf/novelstudio/FilterCore.kt");
const filterEngine = read("app/src/main/java/com/ashraf/novelstudio/FilterEngine.kt");
const ui = read("app/src/main/java/com/ashraf/novelstudio/BrowserToolsUi.kt");
const junit = read("app/src/test/java/com/ashraf/novelstudio/ScriptFilterCoreTest.kt");

// --- Safety: scripts are registered/injected on novelWv only.
assert.ok(main.includes("addDocumentStartJavaScript(\n                        novelWv, ScriptCore.wrap"),
  "document-start scripts must register on novelWv");
assert.ok(main.includes("novelWv.evaluateJavascript(ScriptCore.wrap(s, u), null)"),
  "document-end/SPA scripts must inject into novelWv");
assert.ok(!/chatWv[^\n]*ScriptCore\.wrap/.test(main), "chatbot pane must never receive user scripts");
assert.ok(!/aheadChatWv[^\n]*ScriptCore\.wrap/.test(main), "ahead chatbot pane must never receive user scripts");
assert.ok(!/prefetchWv[^\n]*ScriptCore\.wrap/.test(main), "prefetch pane must never receive user scripts");
assert.ok(main.includes("ScriptCore.shouldRun(s, ScriptCore.Pane.READER, u)"),
  "injection must pass the ScriptCore gate");
assert.ok(scriptCore.includes("if (pane != Pane.READER) return false"),
  "ScriptCore must refuse non-reader panes");
for (const host of ["chatgpt.com", "gemini.google.com", "claude.ai", "deepseek.com", "accounts.google.com"]) {
  assert.ok(scriptCore.includes(`"${host}"`), `protected host missing: ${host}`);
}

// --- Script features: metadata, run-at, SPA re-injection, menu entry.
for (const key of ["@name", "@match", "@include", "@exclude", "@run-at"]) {
  assert.ok(scriptCore.includes(`"${key.slice(1)}"`), `metadata key missing: ${key}`);
}
assert.ok(main.includes("injectUserScripts(url, all = true)"), "SPA re-injection missing");
assert.ok(main.includes('"Scripts", "Ad blocking"'), "menu entries missing");
assert.ok(ui.includes('title("Scripts")') && ui.includes('"Import from file"') && ui.includes('"Import from URL"'),
  "Scripts screen incomplete");
assert.ok(scriptCore.includes("enabled = false"), "built-in scripts must ship disabled");

// --- Filter subscriptions: Via list, defaults, interval, custom filters.
for (const name of ["EasyList", "EasyPrivacy", "Adblock Warning Removal List", "uBlock filters", "AdGuard Mobile Ads filter"]) {
  assert.ok(filterEngine.includes(`"${name}"`), `subscription missing: ${name}`);
}
assert.ok(filterEngine.includes('"filterUpdateDays", "3"'), "default update interval must be 3 days");
assert.ok(ui.includes('"Enable built-in filters"') && ui.includes('"Custom filters"') &&
  ui.includes('"Filter subscriptions"') === false || ui.includes("FILTER SUBSCRIPTIONS"),
  "Ad blocking screen incomplete");
assert.ok(ui.includes('"Update interval"') && ui.includes('"Update now"'), "update controls missing");
assert.ok(ui.includes("Blocked on this page"), "per-page blocked count missing");

// --- Existing AdBlock is layered, not replaced.
assert.ok(adblock.includes("FilterEngine.blockReason(full, page)"), "subscription layer not wired into AdBlock");
assert.ok(adblock.includes("FilterEngine.cosmeticSelectors(page)"), "cosmetic layer not wired into AdBlock");
assert.ok(adblock.includes("builtinFiltersOn"), "built-in filters toggle missing");
assert.ok(filterCore.includes("fun buildIndex()"), "token index missing (large-list performance)");

// --- JUnit coverage exists for the behavioural rules.
for (const t of ["metadataIsParsed", "scriptNeverRunsInChatbotPaneOrOnChatbotHosts",
  "networkRulesMatch", "cosmeticRulesMatch", "largeListStaysFastEnough"]) {
  assert.ok(junit.includes(`fun ${t}()`), `JUnit test missing: ${t}`);
}
assert.ok(junit.includes("-ad-manager/"), "real EasyList fragment missing from JUnit test");

// --- No animation anywhere in the new UI/code.
const anim = /Animator|ValueAnimator|ObjectAnimator|AlphaAnimation|TranslateAnimation|ScaleAnimation|RotateAnimation|\.animate\(\)/;
for (const [name, src] of [["BrowserToolsUi.kt", ui], ["ScriptCore.kt", scriptCore],
  ["FilterCore.kt", filterCore], ["FilterEngine.kt", filterEngine]]) {
  assert.ok(!anim.test(src), `animation found in ${name}`);
}

console.log("PASS test-scripts-filters.js");
