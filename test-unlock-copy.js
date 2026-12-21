const fs = require("node:fs");
const vm = require("node:vm");
const assert = require("node:assert/strict");

const jsKt = fs.readFileSync("app/src/main/java/com/ashraf/novelstudio/Js.kt", "utf8");
const mainKt = fs.readFileSync("app/src/main/java/com/ashraf/novelstudio/MainActivity.kt", "utf8");

const onMatch = jsKt.match(/const val UNLOCK_COPY = """\r?\n([\s\S]*?)\r?\n"""/);
assert.ok(onMatch, "Could not locate Js.UNLOCK_COPY");
const offMatch = jsKt.match(/const val UNLOCK_COPY_OFF = "([^"]+)"/);
assert.ok(offMatch, "Could not locate Js.UNLOCK_COPY_OFF");

const unlockJs = onMatch[1];
const unlockOffJs = offMatch[1];

// 1) Syntax check both injected scripts.
new vm.Script(unlockJs, { filename: "UNLOCK_COPY.js" });
new vm.Script(unlockOffJs, { filename: "UNLOCK_COPY_OFF.js" });

// 2) Confirm Kotlin raw string does not accidentally contain interpolation markers.
assert.ok(!/\$\{|\$[a-zA-Z_]/.test(unlockJs), "UNLOCK_COPY must not contain Kotlin string interpolation");

// 3) Confirm MainActivity lifecycle wiring.
assert.ok(mainKt.includes("addDocumentStartJavaScript(novelWv, Js.UNLOCK_COPY"), "document-start hook missing");
assert.ok(mainKt.includes("applyUnlockCopy(injectNow = false)"), "onCreate hook missing");
assert.ok(mainKt.includes("applyUnlockCopy()"), "mode-switch hook missing");
assert.ok(mainKt.includes("shouldUnlockCopyNow()"), "Novel-mode guard missing");
assert.ok(mainKt.includes("menuUnlockCopyLabel()"), "menu toggle missing");

// 4) Build a minimal browser-like sandbox to test every bypass layer.
function makeMockEnv() {
  const timeouts = [];
  const observers = [];

  class FakeStyle {
    constructor(owner) {
      this._owner = owner;
      this._map = new Map();
      this._prio = new Map();
    }
    setProperty(k, v, p) {
      const key = String(k).toLowerCase();
      this._map.set(key, String(v));
      this._prio.set(key, p || "");
    }
    getPropertyValue(k) {
      return this._map.get(String(k).toLowerCase()) || "";
    }
    getPropertyPriority(k) {
      return this._prio.get(String(k).toLowerCase()) || "";
    }
    removeProperty(k) {
      const key = String(k).toLowerCase();
      this._map.delete(key);
      this._prio.delete(key);
    }
    get userSelect() { return this.getPropertyValue("user-select"); }
    set userSelect(v) { this.setProperty("user-select", v); }
    get webkitUserSelect() { return this.getPropertyValue("-webkit-user-select"); }
    set webkitUserSelect(v) { this.setProperty("-webkit-user-select", v); }
    get webkitTouchCallout() { return this.getPropertyValue("-webkit-touch-callout"); }
    set webkitTouchCallout(v) { this.setProperty("-webkit-touch-callout", v); }
    get pointerEvents() { return this.getPropertyValue("pointer-events"); }
    set pointerEvents(v) { this.setProperty("pointer-events", v); }
  }

  class FakeEventTarget {
    constructor() {
      this._listeners = new Map();
    }
    addEventListener(type, fn, opts) {
      const key = String(type).toLowerCase();
      const capture = typeof opts === "boolean" ? opts : !!(opts && opts.capture);
      if (!this._listeners.has(key)) this._listeners.set(key, []);
      this._listeners.get(key).push({ fn, capture });
    }
    removeEventListener(type, fn, opts) {
      const key = String(type).toLowerCase();
      const list = this._listeners.get(key);
      if (!list) return;
      const capture = typeof opts === "boolean" ? opts : !!(opts && opts.capture);
      this._listeners.set(key, list.filter((x) => !(x.fn === fn && x.capture === capture)));
    }
  }

  function dispatch(target, type, extra = {}) {
    const e = {
      type,
      target,
      defaultPrevented: false,
      propagationStopped: false,
      immediateStopped: false,
      preventDefault() { this.defaultPrevented = true; },
      stopPropagation() { this.propagationStopped = true; },
      stopImmediatePropagation() { this.immediateStopped = true; this.propagationStopped = true; },
      ...extra,
    };
    const key = String(type).toLowerCase();
    // Window capture -> target capture -> target bubble -> window bubble
    const chain = [
      { obj: win, capture: true },
      { obj: doc, capture: true },
      { obj: target, capture: true },
      { obj: target, capture: false },
      { obj: doc, capture: false },
      { obj: win, capture: false },
    ];
    for (const step of chain) {
      if (e.immediateStopped || e.propagationStopped) break;
      const list = (step.obj && step.obj._listeners && step.obj._listeners.get(key)) || [];
      for (const entry of list) {
        if (entry.capture !== step.capture) continue;
        if (typeof entry.fn === "function") entry.fn.call(step.obj, e);
        else if (entry.fn && typeof entry.fn.handleEvent === "function") entry.fn.handleEvent(e);
        if (e.immediateStopped) break;
      }
    }
    return e;
  }

  class FakeElement extends FakeEventTarget {
    constructor(tagName) {
      super();
      this.nodeType = 1;
      this.tagName = String(tagName).toUpperCase();
      this.id = "";
      this.attrs = new Map();
      this.children = [];
      this.parentNode = null;
      this.parentElement = null;
      this.textContent = "";
      this.style = new FakeStyle(this);
      this.shadowRoot = null;
      this._rect = { width: 100, height: 30 };
      this._computed = {
        position: "static",
        pointerEvents: "auto",
        display: "block",
        visibility: "visible",
        opacity: "1",
        backgroundColor: "rgba(0, 0, 0, 0)",
        backgroundImage: "none",
        backdropFilter: "none",
      };
    }
    get lastElementChild() { return this.children[this.children.length - 1] || null; }
    appendChild(child) {
      if (child.parentNode) child.parentNode.removeChild(child);
      this.children.push(child);
      child.parentNode = this;
      child.parentElement = this;
      return child;
    }
    removeChild(child) {
      this.children = this.children.filter((c) => c !== child);
      child.parentNode = null;
      child.parentElement = null;
      return child;
    }
    setAttribute(k, v) { this.attrs.set(String(k), String(v)); if (k === "id") this.id = String(v); }
    getAttribute(k) { return this.attrs.has(String(k)) ? this.attrs.get(String(k)) : null; }
    hasAttribute(k) { return this.attrs.has(String(k)); }
    removeAttribute(k) { this.attrs.delete(String(k)); if (k === "id") this.id = ""; }
    getBoundingClientRect() { return this._rect; }
    closest(sel) {
      const parts = sel.split(",").map((s) => s.trim().replace(/^#/, ""));
      let cur = this;
      while (cur) {
        if (cur.id && parts.includes(cur.id)) return cur;
        cur = cur.parentElement;
      }
      return null;
    }
    getElementById(id) {
      for (const c of this.children) {
        if (c.id === id) return c;
        const found = c.getElementById ? c.getElementById(id) : null;
        if (found) return found;
      }
      return null;
    }
    querySelector(sel) { return this.querySelectorAll(sel)[0] || null; }
    querySelectorAll(sel) {
      const out = [];
      const walk = (node) => {
        for (const c of node.children || []) {
          if (matchesSimple(c, sel)) out.push(c);
          walk(c);
        }
      };
      walk(this);
      return out;
    }
    attachShadow() {
      const sr = new FakeElement("#shadow-root");
      sr.nodeType = 11;
      sr.host = this;
      sr.isConnected = true;
      this.shadowRoot = sr;
      return sr;
    }
  }

  function matchesSimple(el, sel) {
    const parts = sel.split(",").map((s) => s.trim()).filter(Boolean);
    for (const p of parts) {
      if (p.startsWith("#")) {
        if (el.id === p.slice(1)) return true;
      } else if (p.startsWith("[")) {
        const attrMatch = p.match(/^\[([a-zA-Z-]+)(?:\*="([^"]+)"\s*i)?(?:="([^"]+)")?\]$/);
        if (attrMatch) {
          const [, name, contains, eq] = attrMatch;
          const val = el.getAttribute(name);
          if (val != null) {
            if (contains && val.toLowerCase().includes(contains.toLowerCase())) return true;
            if (eq && val === eq) return true;
            if (!contains && !eq) return true;
          }
        }
      } else if (/^[a-z0-9]+$/i.test(p)) {
        if (el.tagName === p.toUpperCase()) return true;
      }
    }
    return false;
  }

  class FakeDocument extends FakeEventTarget {
    constructor() {
      super();
      this.nodeType = 9;
      this.readyState = "complete";
      this.documentElement = new FakeElement("html");
      this.head = new FakeElement("head");
      this.body = new FakeElement("body");
      this.documentElement.appendChild(this.head);
      this.documentElement.appendChild(this.body);
      this.activeElement = this.body;
    }
    createElement(t) { return new FakeElement(t); }
    getElementById(id) { return this.documentElement.getElementById(id); }
    querySelector(sel) { return this.documentElement.querySelector(sel); }
    querySelectorAll(sel) { return this.documentElement.querySelectorAll(sel); }
  }

  class FakeSelection {
    constructor(text = "") {
      this._text = text;
      this.cleared = 0;
    }
    toString() { return this._text; }
    removeAllRanges() { this._text = ""; this.cleared++; }
    empty() { this._text = ""; this.cleared++; }
  }

  class FakeMutationObserver {
    constructor(cb) {
      this.cb = cb;
      this.disconnected = false;
      observers.push(this);
    }
    observe() {}
    disconnect() { this.disconnected = true; }
  }

  class FakeWindow extends FakeEventTarget {
    constructor(doc) {
      super();
      this.document = doc;
      this.innerWidth = 412;
      this.innerHeight = 915;
      this.Document = FakeDocument;
      this.HTMLElement = FakeElement;
      this.SVGElement = FakeElement;
      this.Element = FakeElement;
      this.EventTarget = FakeEventTarget;
      this.CSSStyleDeclaration = FakeStyle;
      this.Selection = FakeSelection;
      this.MutationObserver = FakeMutationObserver;
      this.WeakMap = WeakMap;
      this.getComputedStyle = (el) => el._computed;
      this.setTimeout = (fn) => { timeouts.push(fn); return timeouts.length; };
      this.clearTimeout = () => {};
    }
  }

  const doc = new FakeDocument();
  const win = new FakeWindow(doc);
  const ctx = vm.createContext(win);
  win.window = win;
  win.self = win;
  return { win, doc, ctx, FakeElement, FakeSelection, observers, dispatch };
}

// Test A: Stylesheet + inline styles + event blockers + clipboard hijack + selection wipe + overlay + pointer-events + shadow DOM + toggle off/on
{
  const env = makeMockEnv();
  const { win, doc, ctx, FakeElement, FakeSelection, observers, dispatch } = env;

  // Pre-existing hostile DOM before script runs (simulates late injection on older WebView).
  const chapter = new FakeElement("p");
  chapter.id = "content";
  chapter.textContent = "这是一个测试小说章节，用来验证反复制脚本是否正常工作。";
  chapter.setAttribute("oncopy", "return false");
  chapter.setAttribute("onselectstart", "return false");
  chapter.setAttribute("unselectable", "on");
  chapter.setAttribute("style", "user-select: none !important; -webkit-user-select: none; -webkit-touch-callout: none; color: #eee;");
  chapter._computed.pointerEvents = "none";
  doc.body.appendChild(chapter);

  const shield = new FakeElement("div");
  shield._rect = { width: 412, height: 915 };
  shield._computed.position = "fixed";
  shield._computed.pointerEvents = "auto";
  shield._computed.backgroundColor = "rgba(0, 0, 0, 0)";
  doc.body.appendChild(shield);

  const wmOverlay = new FakeElement("div");
  wmOverlay.id = "__ns_wm_overlay";
  const wmBubble = new FakeElement("div");
  wmBubble.setAttribute("style", "user-select: none;");
  wmOverlay.appendChild(wmBubble);
  doc.body.appendChild(wmOverlay);

  // Install UNLOCK_COPY.
  vm.runInContext(unlockJs, ctx);

  // Style injected & excludes ToonSensei overlay.
  const styleEl = doc.getElementById("__nsUnlockCopyStyle");
  assert.ok(styleEl, "unlock style tag must be injected");
  assert.ok(styleEl.textContent.includes("user-select:text!important"));
  assert.ok(styleEl.textContent.includes("-webkit-touch-callout:default!important"));
  assert.ok(styleEl.textContent.includes("#__ns_wm_overlay"));

  // Inline attrs and styles cleaned.
  assert.equal(chapter.hasAttribute("oncopy"), false);
  assert.equal(chapter.hasAttribute("onselectstart"), false);
  assert.equal(chapter.hasAttribute("unselectable"), false);
  assert.ok(chapter.getAttribute("style").includes("user-select: text !important"));
  assert.ok(chapter.getAttribute("style").includes("-webkit-user-select: text"));
  assert.ok(chapter.getAttribute("style").includes("-webkit-touch-callout: default"));
  assert.ok(chapter.getAttribute("style").includes("color: #eee"));

  // App-owned overlay left untouched.
  assert.equal(wmBubble.getAttribute("style"), "user-select: none;");

  // Transparent shield disabled; chapter text pointer-events restored.
  assert.equal(shield.style.getPropertyValue("pointer-events"), "none");
  assert.equal(shield.getAttribute("data-ns-pe"), "1");
  assert.equal(chapter.style.getPropertyValue("pointer-events"), "auto");
  assert.equal(chapter.getAttribute("data-ns-text-pe"), "1");

  // Hostile dynamic scripts trying to block copy after install.
  let siteCopyRan = false;
  let siteSelectRan = false;
  let siteKeyRan = false;
  const siteCopyHandler = (e) => { siteCopyRan = true; e.preventDefault(); };
  doc.addEventListener("copy", siteCopyHandler);
  doc.addEventListener("selectstart", (e) => { siteSelectRan = true; e.preventDefault(); });
  doc.addEventListener("keydown", (e) => { siteKeyRan = true; e.preventDefault(); });
  doc.oncopy = () => false;
  chapter.oncontextmenu = () => false;
  chapter.setAttribute("oncopy", "return false");
  chapter.setAttribute("style", "user-select: none !important;");
  chapter.style.setProperty("-webkit-user-select", "none", "important");
  chapter.style.userSelect = "none";

  assert.equal(doc.oncopy, null);
  assert.equal(chapter.oncontextmenu, null);
  assert.equal(chapter.hasAttribute("oncopy"), false);
  assert.ok(chapter.getAttribute("style").includes("user-select: text !important"));
  assert.equal(chapter.style.getPropertyValue("-webkit-user-select"), "text");
  assert.equal(chapter.style.userSelect, "text");

  const copyEv = dispatch(chapter, "copy");
  assert.equal(siteCopyRan, false, "site copy listener must be blocked");
  assert.equal(copyEv.defaultPrevented, false, "native copy default action must remain allowed");

  const selEv = dispatch(chapter, "selectstart");
  assert.equal(siteSelectRan, false, "site selectstart listener must be blocked");
  assert.equal(selEv.defaultPrevented, false, "native selectstart must remain allowed");

  const keyEv = dispatch(chapter, "keydown", { ctrlKey: true, key: "c", keyCode: 67 });
  assert.equal(siteKeyRan, false, "site Ctrl+C blocker must be stopped");
  assert.equal(keyEv.defaultPrevented, false, "native Ctrl+C must remain allowed");

  // Selection wipe protection (non-editable text stays selected, editable inputs still clear).
  const sel = new FakeSelection("小说正文内容");
  sel.removeAllRanges();
  assert.equal(sel.toString(), "小说正文内容", "site must not wipe non-empty chapter selection");
  sel.empty();
  assert.equal(sel.toString(), "小说正文内容", "site must not empty non-empty chapter selection");

  const input = new FakeElement("input");
  doc.activeElement = input;
  sel.removeAllRanges();
  assert.equal(sel.toString(), "", "editable input selection clear must still work");
  doc.activeElement = doc.body;

  // App-owned bubble contextmenu preserved when __nsLpSwallow is fresh.
  let wmCtxRan = false;
  wmBubble.addEventListener("contextmenu", () => { wmCtxRan = true; });
  win.__nsLpSwallow = Date.now();
  dispatch(wmBubble, "contextmenu");
  assert.equal(wmCtxRan, true, "ToonSensei bubble contextmenu must remain unaffected");
  win.__nsLpSwallow = 0;

  // Shadow DOM created dynamically gets unlock stylesheet.
  const host = new FakeElement("div");
  const sr = host.attachShadow({ mode: "closed" });
  assert.ok(sr.getElementById("__nsUnlockCopyStyle"), "new closed shadowRoot must receive unlock style");

  // Normal click/scroll/touch events are NEVER blocked.
  let clickRan = false;
  chapter.addEventListener("click", () => { clickRan = true; });
  dispatch(chapter, "click");
  assert.equal(clickRan, true, "normal click listeners must keep working");

  // Disable restores original state cleanly.
  vm.runInContext(unlockOffJs, ctx);
  assert.equal(win.__nsUnlockCopyActive, false);
  assert.equal(doc.getElementById("__nsUnlockCopyStyle"), null);
  assert.equal(sr.getElementById("__nsUnlockCopyStyle"), null);
  assert.equal(shield.getAttribute("data-ns-pe"), null);
  assert.equal(shield.style.getPropertyValue("pointer-events"), "");
  assert.equal(chapter.getAttribute("data-ns-text-pe"), null);
  assert.equal(chapter.style.getPropertyValue("pointer-events"), "");
  assert.ok(observers.every((o) => o.disconnected), "MutationObservers must disconnect on disable");

  // Re-enabling works cleanly without errors.
  vm.runInContext(unlockJs, ctx);
  assert.equal(win.__nsUnlockCopyActive, true);
  assert.ok(doc.getElementById("__nsUnlockCopyStyle"));
  assert.ok(sr.getElementById("__nsUnlockCopyStyle"));
  assert.equal(shield.style.getPropertyValue("pointer-events"), "none");
  assert.equal(chapter.style.getPropertyValue("pointer-events"), "auto");

  // Cleanly re-test site copy blocked again after re-enable.
  siteCopyRan = false;
  dispatch(chapter, "copy");
  assert.equal(siteCopyRan, false);
}

console.log("PASS: unlock-copy script syntax, bypass layers, shadow DOM, overlays, app-safety, and toggle lifecycle verified.");
