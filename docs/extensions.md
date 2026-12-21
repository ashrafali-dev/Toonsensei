# Extensions / Workspace

The app opens on **Extensions**. The bottom bar switches between
**Extensions** and **Workspace**; Workspace is the original browser screen
(search the web, open any site, chatbot translation) with everything it had
before. The old home screen is gone.

## Extensions

- Top tabs: **Novel** and **Webtoon**.
- Sections: **Updates** (new chapters in your library, checked automatically
  when the app opens and about every 12 hours in the background),
  **Library** (books you added, with reading position and a Continue
  reading list of the most recent ones), and **Extensions** (installed
  sources plus the store of ready-made ones).
- Search only searches the enabled extension sources. It never goes to
  Google; whole-web search stays in Workspace.
- Tapping a book shows its chapter list (latest first, switchable), an
  Add to Library button, and Continue when you have a reading position.
  Chapters can be downloaded (one by one, or the next 10) and then open
  offline with no network; downloaded chapters are marked Saved.
- Tapping a chapter opens the **reader view**: clean text for novels,
  long-scroll images for webtoons, or paged mode (right-to-left or
  left-to-right) from Menu → Reader view. The dock is always there in its
  usual order — Novel/Scan/Live capsule, split, back, Translate, next,
  menu — and Translate uses the same chatbot engine as Workspace, including
  the Scan/Live bubble overlay on webtoon pages.

## Sources (extensions)

A source is a small JavaScript script, like the existing user scripts. It
runs in a dedicated invisible WebView on the source site itself, so it can
read the page or call the site's own API. Scripts never run on chatbot or
login pages, and never in the chatbot pane.

Built in and switched on by default: Novel543 (novel, zh), Royal Road
(novel, en) and MangaDex (webtoon, en).

### The store (Available)

Extensions → **Available** is a store of ready-made sources bundled with
the app, so the list is visible offline. Tap **Install** and the source
script is copied onto the phone; from then on it sits in the installed
list with on/off and delete, like any other extension.

| Source | Kind | Checked live 2026-12-21 |
| --- | --- | --- |
| Flame Comics | Webtoon (en) | yes |
| Tapas | Webtoon (en) | yes (paid episodes stay locked) |
| Asura Scans | Webtoon (en) | partly (book page behind Cloudflare from the sandbox) |
| WEBTOON | Webtoon (en) | partly (JS-rendered lists; fast-pass stays locked) |
| ManhwaTop | Webtoon (en) | not yet phone-verified |
| Reaper Scans | Webtoon (en) | not yet phone-verified |
| NovelBin | Novel (en) | yes |
| WuxiaWorld | Novel (en) | partly (chapter list is a JS tab) |
| Xiaoshuo.com.tw | Novel (zh) | partly (search is weak; book URLs work) |
| NovelFull | Novel (en) | not yet phone-verified |
| Scribble Hub | Novel (en) | not yet phone-verified |
| czbooks.net | Novel (zh) | not yet phone-verified |
| Fanqie Novel | Novel (zh) | not yet phone-verified (font-obfuscation risk) |
| Qidian | Novel (zh) | not yet phone-verified (free chapters only) |

"Not yet phone-verified" is also written on those rows in the app. Bato.to
was checked and is closed; sto.cx is a parked domain; neither is included.

Add your own in Extensions → Add extension (paste JSON) or Add extension
from URL (download a JSON script file):

```json
{
  "name": "My Site",
  "kind": "NOVEL",
  "lang": "zh",
  "baseUrl": "https://example.com/",
  "searchUrl": "https://example.com/search?q={query}"
}
```

`name`, `kind` (`NOVEL` or `WEBTOON`), `baseUrl` and `searchUrl` are enough
for many sites; generic scripts then harvest book links, chapter links and
page text/images. For sites that need custom handling, add any of
`scriptSearch`, `scriptChapters`, `scriptPages`. Each script is the body of
an async function with `QUERY`, `BOOK_URL` and `CHAPTER_URL` string
variables available, and must return:

- search: `[{title, url, cover, author}, ...]`
- chapters: `[{title, url}, ...]`, oldest first
- pages: `{title, images: [url, ...]}` for webtoons, or
  `{title, text: "paragraph\n\nparagraph"}` for novels

### Mihon extension APKs: tested, not adopted

Running real Mihon/Keiyoushi extension APKs was investigated properly on
2026-12-21, including downloading a current Keiyoushi extension
(MangaDex, lib 1.6, 106 KB) and inspecting it. The APK is a shell: the
source-api is a compile-only stub, so the host app must supply the real
implementations (HttpSource, NetworkHelper, models), OkHttp 5 with
brotli/zstd, kotlinx.serialization, Injekt DI, androidx.preference for
source settings, a child-first classloader, the protobuf repo index,
signing-key trust checks and a Cloudflare WebView bridge. Current
extensions also require minSdk 26 and a much newer Kotlin than this app
uses (minSdk 24, Kotlin 1.9.22, no OkHttp). Other non-fork hosts exist
(Kototoro, Suwayomi, MangaWorld), which proves it is possible — and shows
the size of the shim they maintain. The API broke hard between lib 1.4
and 1.6 (RxJava and template methods removed, index format changed), so a
host here would need permanent upstream chasing, with third-party code
running in the same process as the chatbot logins.

Decision: no Mihon APK host. The script source system above is the
extension system; a broken source is one script to fix, not the whole
app. The Library / Updates / Extensions layout follows Mihon's reader
structure (Apache-2.0); no Mihon code is included.

## Known limits

- Update checks run when the app opens, from the Updates button, and about
  every 12 hours in the background (switchable in Extensions), one book at
  a time. No notification is posted; the Updates badges are the signal.
- A book's first check only sets the baseline, so it never reports its whole
  back catalog as "new".
- Source scripts depend on each site's page structure or API; when a site
  changes, its script needs updating. Failures are shown as errors, never
  as empty success.
