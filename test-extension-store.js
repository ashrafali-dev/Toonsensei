// Extension store + library completion checks.
// Run from the repo root: node test-extension-store.js
const fs = require('fs');
const path = require('path');

const root = __dirname;
const read = (p) => fs.readFileSync(path.join(root, p), 'utf8');
const kt = (name) => read(`app/src/main/java/com/ashraf/novelstudio/${name}`);

let failures = 0;
function check(name, ok) {
  if (ok) console.log('ok -', name);
  else { failures++; console.log('FAIL -', name); }
}

const catalog = kt('SourceCatalog.kt');
const extUi = kt('ExtensionsUi.kt');
const downloads = kt('Downloads.kt');
const job = kt('UpdateCheckJob.kt');
const main = kt('MainActivity.kt');
const sources = kt('Sources.kt');

// --- store catalog -------------------------------------------------------
const ids = [...catalog.matchAll(/id = "(catalog-[a-z0-9-]+)"/g)].map((m) => m[1]);
check('catalog has at least 13 ready-made sources (Reaper Scans dead, removed)', ids.length >= 13 && !ids.includes('catalog-reaper-scans'));
check('catalog ids are unique', new Set(ids).size === ids.length);
check('catalog has webtoon sources', (catalog.match(/SourceKind\.WEBTOON/g) || []).length >= 5);
check('catalog has novel sources', (catalog.match(/SourceKind\.NOVEL/g) || []).length >= 5);
check('catalog marks unverified sources honestly', catalog.includes('Not yet phone-verified') && extUi.includes('not yet phone-verified'));
check('installing copies the script into installed sources',
  catalog.includes('fun toSourceDef()') && extUi.includes('SourceStore.addUserSource(ctx, entry.toSourceDef())'));
check('store list is shown in Extensions section',
  extUi.includes('label("Available")') && extUi.includes('text = "Install"'));
check('installed sources keep on/off and delete',
  extUi.includes('SourceStore.setEnabled') && extUi.includes('SourceStore.removeUserSource'));

// every catalog script must be syntactically valid JS (async function body)
const scripts = [...catalog.matchAll(/script(?:Search|Chapters|Pages) = """\n([\s\S]*?)\n"""/g)]
  .map((m) => m[1].replace(/\$\{'\$'\}/g, '$'));
check('catalog scripts extracted', scripts.length === ids.length * 3);
let badScripts = 0;
for (const code of scripts) {
  try {
    // eslint-disable-next-line no-new-func
    new Function('QUERY', 'BOOK_URL', 'CHAPTER_URL',
      `return (async function(){ ${code} })();`);
  } catch (e) { badScripts++; }
}
check('all catalog scripts parse as JS', badScripts === 0);

// --- library completion --------------------------------------------------
check('chapter downloads store text and images locally',
  downloads.includes('ext-downloads') && downloads.includes('meta.json'));
check('downloaded chapters open offline before the network',
  main.includes('ChapterDownloads.load(this, source.id, chapter.url)'));
check('download next 10 in book page', extUi.includes('Download next 10 chapters'));
check('per-chapter download / saved state',
  extUi.includes('"Saved ✓"') && extUi.includes('ChapterDownloads.downloadRun'));
check('continue reading uses last-read position',
  extUi.includes('label("Continue reading")') && sources.includes('lastReadAt') &&
  main.includes('entry.lastReadAt = System.currentTimeMillis()'));
check('background update check is periodic and network-bound',
  job.includes('setPeriodic') && job.includes('NETWORK_TYPE_ANY') && job.includes('setPersisted(true)'));
check('background check can be switched off',
  extUi.includes('Background update check') && job.includes('fun setEnabled'));

// --- standing rules ------------------------------------------------------
const newFiles = { catalog, extUi, downloads, job };
for (const [name, text] of Object.entries(newFiles)) {
  check(`no animation APIs in ${name}`,
    !/ValueAnimator|ObjectAnimator|\.animate\(|TransitionManager|LayoutTransition/.test(text));
}
check('scripts never run in the chatbot pane (engine gate kept)',
  sources.includes('ScriptCore.isProtectedHost'));

if (failures) {
  console.log(`\n${failures} check(s) failed`);
  process.exit(1);
}
console.log('\nPASS: extension store, downloads, continue reading, background updates');
