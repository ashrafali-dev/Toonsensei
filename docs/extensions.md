# Extensions / Workspace

The app opens on **Extensions**. The bottom bar switches between
**Extensions** and **Workspace**; Workspace is the original browser screen
(search the web, open any site, chatbot translation) with everything it had
before. The old home screen is gone.

## Extensions

- Top tabs: **Novel** and **Webtoon**.
- Sections: **Updates** (new chapters in your library, checked automatically
  when the app opens), **Library** (books you added, with reading position),
  and **Extensions** (installed sources: switch on/off, add, delete).
- Search only searches the enabled extension sources. It never goes to
  Google; whole-web search stays in Workspace.
- Tapping a book shows its chapter list (latest first, switchable), an
  Add to Library button, and Continue when you have a reading position.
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

Built in:

| Source | Kind | Notes |
| --- | --- | --- |
| Novel543 | Novel (zh) | Catalog and chapter pages, split pages joined |
| Royal Road | Novel (en) | Public HTML structure |
| MangaDex | Webtoon (en) | Public API: search, chapter feed, page server |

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

Mihon extension APKs are not run by this system; sources are scripts in the
format above. The Library / Updates / Extensions layout follows Mihon's
reader structure (Apache-2.0); no Mihon code is included.

## Known limits

- Update checks run when the app opens (and from the Updates button), one
  book at a time; there is no background schedule yet.
- A book's first check only sets the baseline, so it never reports its whole
  back catalog as "new".
- Source scripts depend on each site's page structure or API; when a site
  changes, its script needs updating. Failures are shown as errors, never
  as empty success.
