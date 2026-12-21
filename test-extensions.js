// Extensions / Workspace structure + source-script simulation.
// Run: node test-extensions.js
const fs = require('fs');
const path = require('path');

const root = __dirname;
const read = (p) => fs.readFileSync(path.join(root, p), 'utf8');
const sourcesKt = read('app/src/main/java/com/ashraf/novelstudio/Sources.kt');
const extensionsUiKt = read('app/src/main/java/com/ashraf/novelstudio/ExtensionsUi.kt');
const extReaderKt = read('app/src/main/java/com/ashraf/novelstudio/ExtReader.kt');
const mainKt = read('app/src/main/java/com/ashraf/novelstudio/MainActivity.kt');
const homeKt = read('app/src/main/java/com/ashraf/novelstudio/Home.kt');

let failures = 0;
function check(name, cond) {
  if (cond) console.log('ok -', name);
  else { failures++; console.log('FAIL -', name); }
}

// ---- structure: old home gone, Extensions | Workspace present
check('old HomeView screen removed', !/class HomeView/.test(homeKt) && !/HomeView\(/.test(mainKt));
check('ExtensionsView is the landing screen', /extensionsView = ExtensionsView\(this\)/.test(mainKt));
check('bottom nav Extensions | Workspace, section tabs on top',
  extensionsUiKt.includes('bottomItem("Extensions", Ic.GLOBE') &&
  extensionsUiKt.includes('bottomItem("Workspace", Ic.HOME') &&
  extensionsUiKt.includes('Section.UPDATES to "Updates"') &&
  extensionsUiKt.includes('Section.LIBRARY to "Library"') &&
  extensionsUiKt.includes('Section.BROWSE to "Browse"') &&
  extensionsUiKt.includes('Section.EXTENSIONS to "Extensions"'));
check('Browse opens first with Popular | Latest',
  /private var section = Section\.BROWSE/.test(extensionsUiKt) &&
  extensionsUiKt.includes('false to "Popular"') && extensionsUiKt.includes('true to "Latest"') &&
  extensionsUiKt.includes('BrowseFeedLoader.load'));
check('Novel | Webtoon tabs', /"Novel"/.test(extensionsUiKt) && /"Webtoon"/.test(extensionsUiKt));
check('Updates / Library / Extensions sections',
  /Section\.UPDATES/.test(extensionsUiKt) && /Section\.LIBRARY/.test(extensionsUiKt) &&
  /Section\.EXTENSIONS/.test(extensionsUiKt));
check('search stays inside extensions (no Google)',
  /Search in extensions/.test(extensionsUiKt) && !/google\.com\/search/.test(extensionsUiKt));
check('library auto-check on app open', /autoCheckUpdates\(\)/.test(mainKt));
check('reader page modes long + RTL + LTR',
  /LONG/.test(extReaderKt) && /PAGES_RTL/.test(extReaderKt) && /PAGES_LTR/.test(extReaderKt));

// ---- dock order unchanged: capsule, split, back, Translate, next, menu
const dockStart = mainKt.indexOf('val dock = LinearLayout(this).apply {');
const dock = mainKt.slice(dockStart, dockStart + 1600);
const order = ['addView(modeChip', 'addView(modeBtn)', '"Previous chapter"',
  'addView(extractBtn', '"Next chapter"', '"Menu"'].map((s) => dock.indexOf(s));
check('dock order capsule/split/back/Translate/next/menu',
  order.every((v) => v >= 0) && order.every((v, i) => i === 0 || v > order[i - 1]));

// ---- no animation in the new UI files
const animRe = /ObjectAnimator|ValueAnimator|animate\(\)|\.animate|withEndAction|translationY\s*=|alpha\s*=\s*0f|setWindowAnimations\((?!0\))/;
check('no animation APIs in new files',
  !animRe.test(extensionsUiKt) && !animRe.test(extReaderKt) && !animRe.test(sourcesKt));

// ---- extract the built-in source scripts and syntax-check every one
function scriptOf(name) {
  const re = new RegExp('const val ' + name + ' = """([\\s\\S]*?)"""');
  const m = sourcesKt.match(re);
  if (!m) throw new Error('script not found: ' + name);
  return m[1];
}
const scriptNames = ['genericSearch', 'genericChapters', 'mangadexSearch', 'mangadexChapters', 'mangadexPages',
  'novel543Search', 'novel543Chapters', 'novel543Pages',
  'royalRoadSearch', 'royalRoadChapters', 'royalRoadPages'];
for (const name of scriptNames) {
  let ok = true;
  try {
    // Same wrapper shape SourceEngine uses.
    new Function('QUERY', 'BOOK_URL', 'CHAPTER_URL',
      'return (async function(){' + scriptOf(name) + '})()');
  } catch (e) { ok = false; console.log('  syntax error in', name, e.message); }
  check('script syntax: ' + name, ok);
}

// ---- MangaDex logic against fixtures shaped like the live API (verified 2026-12-21)
async function runScript(name, vars, globals) {
  const fn = new Function('QUERY', 'BOOK_URL', 'CHAPTER_URL', 'fetch', 'document', 'location', 'DOMParser',
    'return (async function(){' + scriptOf(name) + '})()');
  return fn(vars.QUERY || '', vars.BOOK_URL || '', vars.CHAPTER_URL || '',
    globals.fetch, globals.document, globals.location, globals.DOMParser);
}

(async () => {
  const mangaId = '30196491-8fc2-4961-8886-a58f898b1b3e';
  const chapterId = '324668ed-983b-41e4-933a-5ad94d9c97c7';

  const searchFetch = async (url) => {
    check('mangadex search hits API with query', url.includes('api.mangadex.org/manga') && url.includes('title=berserk'));
    return { json: async () => ({ data: [{
      id: mangaId,
      attributes: { title: { 'ja-ro': 'Boushoku no Berserk', en: 'Berserk of Gluttony' } },
      relationships: [
        { type: 'cover_art', attributes: { fileName: 'cover.jpg' } },
        { type: 'author', attributes: { name: 'Ichika Isshiki' } }
      ]
    }] }) };
  };
  const books = await runScript('mangadexSearch', { QUERY: 'berserk' }, { fetch: searchFetch });
  check('mangadex search maps title/cover/author',
    books.length === 1 && books[0].title === 'Berserk of Gluttony' &&
    books[0].url === 'https://mangadex.org/title/' + mangaId &&
    books[0].cover.includes('/covers/' + mangaId + '/cover.jpg.512.jpg') &&
    books[0].author === 'Ichika Isshiki');

  const feedFetch = async () => ({ json: async () => ({ total: 3, data: [
    { id: chapterId, attributes: { chapter: '0', title: 'Prologue', externalUrl: null } },
    { id: 'aaaa', attributes: { chapter: '1', title: '', externalUrl: null } },
    { id: 'bbbb', attributes: { chapter: '1', title: 'dup', externalUrl: null } },
    { id: 'cccc', attributes: { chapter: '2', title: '', externalUrl: 'https://elsewhere' } }
  ] }) });
  const chapters = await runScript('mangadexChapters',
    { BOOK_URL: 'https://mangadex.org/title/' + mangaId }, { fetch: feedFetch });
  check('mangadex chapters dedupe + drop external',
    chapters.length === 2 && chapters[0].title === 'Chapter 0 - Prologue' &&
    chapters[1].url === 'https://mangadex.org/chapter/aaaa');

  const atHomeFetch = async () => ({ json: async () => ({
    baseUrl: 'https://cmdxd98sb0x3yprd.mangadex.network',
    chapter: { hash: '9c989576', data: ['1-aaa.jpg', '2-bbb.jpg'], dataSaver: ['1-a.jpg'] }
  }) });
  const pages = await runScript('mangadexPages',
    { CHAPTER_URL: 'https://mangadex.org/chapter/' + chapterId }, { fetch: atHomeFetch });
  check('mangadex pages build image urls',
    pages.images.length === 2 &&
    pages.images[0] === 'https://cmdxd98sb0x3yprd.mangadex.network/data/9c989576/1-aaa.jpg');

  // ---- Novel543 catalog harvest (shape verified live: /<id>/dir, /<id>/<n>.html)
  const fakeLink = (href, text) => ({
    getAttribute: (k) => (k === 'href' ? href : null),
    innerText: text, textContent: text, querySelector: () => null, parentElement: null
  });
  const catalogDoc = { querySelectorAll: () => [
    fakeLink('/0116201624/8001_39.html', '第一節 一夢五百年 上'),
    fakeLink('/0116201624/8002_40.html', '第二節 一夢五百年 中'),
    fakeLink('/0116201624/8001_39.html', 'duplicate'),
    fakeLink('/category/1', '歷史'),
    fakeLink('https://www.novel543.com/0116201624/dir', '目錄')
  ] };
  const n543Chapters = await runScript('novel543Chapters',
    { BOOK_URL: 'https://www.novel543.com/0116201624/' },
    { document: catalogDoc, location: { pathname: '/0116201624/dir', href: 'https://www.novel543.com/0116201624/dir' },
      fetch: async () => { throw new Error('should not fetch when already on /dir'); } });
  check('novel543 chapters harvest + dedupe',
    n543Chapters.length === 2 &&
    n543Chapters[0].url === 'https://www.novel543.com/0116201624/8001_39.html');

  const searchDoc = { querySelectorAll: () => [
    fakeLink('/0116201624/', '大明一品官'),
    fakeLink('/0122712848/', '另一本書'),
    fakeLink('/0116201624/8001_39.html', '第一節'),
    fakeLink('/rank', '排行榜')
  ] };
  const n543Books = await runScript('novel543Search', { QUERY: '大明' },
    { document: searchDoc, location: { href: 'https://www.novel543.com/' } });
  check('novel543 search harvests book links only',
    n543Books.length === 2 && n543Books[0].title === '大明一品官' &&
    n543Books[0].url === 'https://www.novel543.com/0116201624/');

  if (failures) { console.log('FAIL test-extensions.js (' + failures + ')'); process.exit(1); }
  console.log('PASS test-extensions.js');
})().catch((e) => { console.error(e); process.exit(1); });
