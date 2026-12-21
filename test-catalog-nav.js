// Simulation test for catalog-based Next/Prev (CatalogNav.kt), using the
// ACTUAL JS template extracted from the Kotlin source and a fake DOM shaped
// like a fanqie-style SPA reader: opaque /reader/<id> URLs, a 目录 drawer
// with chapter entries, the current entry highlighted.
const fs = require('fs');
const kt = fs.readFileSync('app/src/main/java/com/ashraf/novelstudio/CatalogNav.kt', 'utf8');
const main = fs.readFileSync('app/src/main/java/com/ashraf/novelstudio/MainActivity.kt', 'utf8');

function assert(cond, msg) { if (!cond) { console.error('FAIL:', msg); process.exit(1); } console.log('ok -', msg); }

const start = kt.indexOf('private const val TEMPLATE = """') + 'private const val TEMPLATE = """'.length;
const end = kt.indexOf('"""', start);
assert(start > 0 && end > start, 'catalog template extracted from CatalogNav.kt');
const TEMPLATE = kt.slice(start, end);
function pickScript(dir, url, title, number) {
  return TEMPLATE.split('__DIR__').join(dir).split('__URL__').join(url)
    .split('__TITLE__').join(title).split('__NUMBER__').join(number || '');
}

// ---- tiny fake DOM ----
function el(tag, text, href, cls, parent) {
  const e = {
    tagName: tag.toUpperCase(), textContent: text, innerText: text,
    href: href || '', className: cls || '', id: '', clicks: 0,
    parentElement: parent || null, parentNode: parent || null,
    getAttribute(n) { return n === 'href' ? (href || '') : null; },
    click() { this.clicks++; },
    scrollIntoView() { this.scrolled = true; }
  };
  return e;
}
function makePage(elements, url) {
  const document = {
    querySelectorAll(sel) {
      if (sel.includes('a[href], li')) return elements;
      if (sel === 'a, button, div, span, li') return elements;
      return [];
    }
  };
  const location = { href: url, hostname: new URL(url).hostname, pathname: new URL(url).pathname };
  return { document, location, window: {} };
}
function run(page, dir, url, title, number) {
  const fn = new Function('document', 'location', 'window', 'URL',
    'return ' + pickScript(dir, url, title, number).trim());
  return fn(page.document, page.location, page.window, URL);
}
function fanqieCatalog(currentIdx, count, opts = {}) {
  const drawer = el('div', '', '', 'chapter-catalog-drawer');
  const items = [];
  for (let i = 1; i <= count; i++) {
    const cls = 'chapter-item' + (i === currentIdx && opts.active ? ' active' : '');
    items.push(el('a', `第${i}章 标题${i}`, `https://fanqienovel.com/reader/${1000 + i}`, cls, drawer));
  }
  if (opts.descending) items.reverse();
  return items;
}

// A: current by URL identity -> exactly the next entry, no skip.
{
  const items = fanqieCatalog(2, 5);
  const page = makePage(items, 'https://fanqienovel.com/reader/1002');
  assert(run(page, 'next', 'https://fanqienovel.com/reader/1002', '第2章 标题2') ===
    'href:https://fanqienovel.com/reader/1003', 'A next entry by URL, exactly +1');
  assert(run(page, 'prev', 'https://fanqienovel.com/reader/1002', '第2章 标题2') ===
    'href:https://fanqienovel.com/reader/1001', 'A prev entry by URL, exactly -1');
}

// B: current only highlighted (SPA URL changed, hrefs stale) -> active entry wins.
{
  const items = fanqieCatalog(3, 5, { active: true });
  const page = makePage(items, 'https://fanqienovel.com/reader/9999');
  assert(run(page, 'next', 'https://fanqienovel.com/reader/9999', '') ===
    'href:https://fanqienovel.com/reader/1004', 'B next after highlighted entry');
}

// C: last chapter -> edge, never wraps or skips.
{
  const items = fanqieCatalog(5, 5);
  const page = makePage(items, 'https://fanqienovel.com/reader/1005');
  assert(run(page, 'next', 'https://fanqienovel.com/reader/1005', '第5章 标题5') === 'edge',
    'C last chapter is edge');
}

// D: gap in rendered entries (2 -> 4) must be refused, not skipped.
{
  const drawer = el('div', '', '', 'catalog');
  const items = [1, 2, 4, 5].map(i =>
    el('a', `第${i}章 标题${i}`, `https://fanqienovel.com/reader/${1000 + i}`, 'chapter-item', drawer));
  const page = makePage(items, 'https://fanqienovel.com/reader/1002');
  assert(run(page, 'next', 'https://fanqienovel.com/reader/1002', '第2章 标题2') === 'none',
    'D number gap refused (no skip)');
}

// E: descending catalog (newest first) -> next is the previous DOM entry.
{
  const items = fanqieCatalog(2, 5, { descending: true });
  const page = makePage(items, 'https://fanqienovel.com/reader/1002');
  assert(run(page, 'next', 'https://fanqienovel.com/reader/1002', '第2章 标题2') ===
    'href:https://fanqienovel.com/reader/1003', 'E descending catalog next');
}

// F: long virtualised catalog, current outside rendered window -> scroll step.
{
  const items = fanqieCatalog(0, 20); // renders chapters 1..20 only
  const page = makePage(items, 'https://fanqienovel.com/reader/1500');
  assert(run(page, 'next', 'https://fanqienovel.com/reader/1500', '第500章 标题500') === 'scroll',
    'F scrolls toward current chapter in long catalog');
}

// G: no catalog rendered, 目录 button present -> opened.
{
  const toc = el('div', '目录', '', 'toolbar-btn');
  const nextBtn = el('div', '下一章', '', 'toolbar-btn');
  const page = makePage([toc, nextBtn], 'https://fanqienovel.com/reader/1002');
  assert(run(page, 'next', 'https://fanqienovel.com/reader/1002', '第2章 标题2') === 'opened',
    'G opens catalog drawer');
  assert(toc.clicks === 1 && nextBtn.clicks === 0, 'G clicked catalog button, not next');
}

// H: SPA entries without href -> adjacent entry clicked exactly once.
{
  const drawer = el('div', '', '', 'chapter-list');
  const items = [1, 2, 3].map(i =>
    el('li', `第${i}章 标题${i}`, '', 'chapter-item' + (i === 2 ? ' active' : ''), drawer));
  const page = makePage(items, 'https://fanqienovel.com/reader/1002');
  assert(run(page, 'next', 'https://fanqienovel.com/reader/1002', '第2章 标题2') === 'clicked',
    'H href-less entry clicked');
  assert(items[2].clicks === 1 && items[0].clicks === 0, 'H exactly the next entry clicked');
}

// I: ordinary site with no catalog and no 目录 button -> none (fallback path).
{
  const links = [el('a', 'Home', 'https://novel543.com/', 'nav'),
    el('a', '下一章', 'https://novel543.com/book/1/3.html', 'nav')];
  const page = makePage(links, 'https://novel543.com/book/1/2.html');
  assert(run(page, 'next', 'https://novel543.com/book/1/2.html', '第2章') === 'none',
    'I no catalog -> none, caller falls back');
}

// Wiring: catalog is primary for opaque URLs, fallback otherwise, and the
// special-site paths (Novel543/Qidian/WebNovel/WTR) are excluded.
assert(main.includes('tryCatalogNav(dir, base, token)'), 'catalog nav wired into step()');
assert(main.includes('val opaqueUrl = chapterNo(base.url) == null'), 'opaque-URL primary path');
assert(main.includes('!novel543System.matches(base.url)'), 'Novel543 excluded from catalog path');
assert(main.includes('CatalogNav.pickScript(dir, base.url, base.title, base.number)'),
  'catalog script receives url/title/number');

console.log('PASS test-catalog-nav.js');
