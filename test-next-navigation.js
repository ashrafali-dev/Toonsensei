// Simulation test for the Next-navigation fix, using the ACTUAL JS strings
// extracted from the modified Js.kt.
const fs = require('fs');
const js = fs.readFileSync('app/src/main/java/com/ashraf/novelstudio/Js.kt', 'utf8');

function assert(cond, msg) { if (!cond) { console.error('FAIL:', msg); process.exit(1); } console.log('ok -', msg); }

// ---- extract CLICK_BODY and build clickNext like Kotlin does ----
const cbStart = js.indexOf('private const val CLICK_BODY = """') + 'private const val CLICK_BODY = """'.length;
const cbEnd = js.indexOf('"""', cbStart);
const CLICK_BODY = js.slice(cbStart, cbEnd);
function clickNextScript(dir) {
  const alts = dir === 'next'
    ? "next|next chapter|next page|next ›|next »|›|»|→|下一頁|下一页|下一章|下一节|下一節|下一话|下一話|下一回|다음|다음화|次へ|次の話|পরবর্তী|নেক্সট"
    : "prev|previous|prev chapter|previous chapter|prev page|‹|«|←|上一頁|上一页|上一章|上一节|上一節|上一话|上一話|上一回|이전|이전화|前へ|前の話|আগের|পূর্ববর্তী";
  const word = dir === 'next' ? 'next' : 'prev(?!iew)';
  return CLICK_BODY.split('__ALTS__').join(alts).split('__WORD__').join(word).split('__DIR__').join(dir);
}

// ---- extract byText/link from fastExtract ----
const btStart = js.indexOf('  function n543ok(h){');
const btEnd = js.indexOf('  var segs;', btStart);
assert(btStart > 0 && btEnd > btStart, 'byText/link extracted from Js.kt');
const byTextLinkSrc = js.slice(btStart, btEnd);

// ---- tiny fake DOM ----
function el(tag, text, href, cls) {
  return {
    tagName: tag.toUpperCase(), textContent: text, innerText: text,
    href: href || '', className: cls || '', id: '', disabled: false,
    clicks: 0,
    getAttribute(n) { return n === 'href' ? (href || '') : ''; },
    getBoundingClientRect() { return { width: 80, height: 30 }; },
    click() { this.clicks++; }
  };
}
function makePage(elements, url, host) {
  const document = {
    querySelectorAll(sel) {
      if (sel === 'a[href]') return elements.filter(e => e.tagName === 'A' && e.href);
      if (sel.includes('a[href],button')) return elements;
      return [];
    },
    querySelector() { return null; }
  };
  const location = { href: url, hostname: host, pathname: new URL(url).pathname };
  const window = {};
  return { document, location, window };
}
function runClick(page, dir) {
  const fn = new Function('document', 'location', 'window', 'return ' + clickNextScript(dir).trim());
  return fn(page.document, page.location, page.window);
}
function runLink(page, hostNow, isN543, kind, sel, pickEl) {
  const pick = () => pickEl || null;
  const stable = () => 'sel';
  const text = e => (e.innerText || e.textContent || '');
  const fn = new Function('document', 'location', 'hostNow', 'isN543', 'pick', 'stable', 'text',
    byTextLinkSrc + '\nreturn link(kind, sel);'.replace('kind', JSON.stringify(kind)).replace('sel', JSON.stringify(sel)));
  return fn(page.document, page.location, hostNow, isN543, pick, stable, text);
}

// Scenario A: fanqie-like SPA page, next is a JS div button (no href)
{
  const nextBtn = el('div', '下一章'), prevBtn = el('div', '上一章'), toc = el('div', '目录');
  const cat2 = el('a', '第二章 风起', 'https://fanqienovel.com/reader/222');
  const cat3 = el('a', '第三章 云涌', 'https://fanqienovel.com/reader/333');
  const page = makePage([prevBtn, toc, nextBtn, cat2, cat3],
    'https://fanqienovel.com/reader/111', 'fanqienovel.com');
  assert(runClick(page, 'next') === 'clicked', 'A1 clickNext clicks on fanqie-like page');
  assert(nextBtn.clicks === 1 && prevBtn.clicks === 0, 'A2 exactly the next button, once');
  assert(runClick(page, 'next') === 'clicked', 'A3 repeat press still reports clicked (poll path)');
  assert(nextBtn.clicks === 1, 'A4 repeat press does NOT click again (no 1->3 skip)');
}

// Scenario B: learned selector drifted onto catalog chapter-3 anchor;
// page also has catalog pagination next-page anchor and a real next-chapter anchor.
{
  const drifted = el('a', '第三章 云涌万里长空', 'https://fanqienovel.com/reader/333');
  const pageLink = el('a', '下一页', 'https://fanqienovel.com/reader/111?page=2');
  const nextLink = el('a', '下一章', 'https://fanqienovel.com/reader/222');
  const page = makePage([pageLink, drifted, nextLink],
    'https://fanqienovel.com/reader/111', 'fanqienovel.com');
  const r = runLink(page, 'fanqienovel.com', false, 'next', '.drifted', drifted);
  assert(r && r.href === 'https://fanqienovel.com/reader/222',
    'B drifted selector rejected, chapter link beats page link -> ch2');
}

// Scenario C: Novel543 split chapter: page link must still win
{
  const pageLink = el('a', '下一页', 'https://www.novel543.com/8095/8095_46_2.html');
  const chapLink = el('a', '下一章', 'https://www.novel543.com/8095/8095_47.html');
  const page = makePage([chapLink, pageLink],
    'https://www.novel543.com/8095/8095_46.html', 'www.novel543.com');
  const r = runLink(page, 'www.novel543.com', true, 'next', '', null);
  assert(r && r.href.endsWith('8095_46_2.html'), 'C Novel543 page link still wins');
}

// Scenario D: generic site, only next-page (split chapter) -> still found
{
  const pageLink = el('a', '下一页', 'https://example.com/book/1_2.html');
  const page = makePage([pageLink], 'https://example.com/book/1_1.html', 'example.com');
  const r = runLink(page, 'example.com', false, 'next', '', null);
  assert(r && r.href.endsWith('1_2.html'), 'D next-page alone still works');
}

console.log('PASS: next-navigation simulation');
