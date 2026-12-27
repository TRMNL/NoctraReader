# Update log

Every release has a section here. The app shows the newest section as "What's new"
after it updates, and the whole file under More > About > Update log. The release
workflow copies the section into the GitHub release notes, and it refuses to publish a
version that has no section.

How to write an entry:

- Add a `## Unreleased` section at the top while you work, and rename it to
  `## X.Y.Z — YYYY-MM-DD` before you push the `vX.Y.Z` tag.
- Group items under `### New`, `### Improved` and `### Fixed`.
- Write each item for readers of the app, not for developers: say what changed for them.

## Unreleased

### Fixed

- Webtoon mode: swiping no longer turns slow to start and then jumps too far after you've
  been reading for a while. A second finger brushing the screen could zoom the page by an
  amount too small to see, which changed how every swipe after it worked. A tiny zoom now
  goes straight back to normal.
- Webtoon mode while zoomed in: touching the page stops it moving, and a swipe carries on
  as far as it does when you're not zoomed.
- Paged modes: a tiny accidental zoom no longer gets in the way of turning the page.

## 0.5.1 — 2026-12-25

### New

- Sync between devices: use Noctra on two devices and keep your library, read chapters,
  page positions, categories, history and bookmarks the same on both. Pair them once under
  Settings > Sync between devices by scanning a QR code or typing a short code. After that
  they sync by themselves while Noctra is open on both and they share a Wi-Fi, or one has
  joined the other's hotspot, so it works on the train too. It goes straight between your
  devices, encrypted, with no account and no server, and logins and tracker accounts are
  never sent. If the other device lacks a source, one tap installs it.

## 0.5.0 — 2026-12-25

### New

- Tap the sides of the screen to turn pages in every mode, like Komikku: the left third
  goes to the previous page, the right third to the next, and the middle opens the menu.
  Webtoon mode now uses the left and right sides too (instead of the top and bottom), and
  the sides keep turning pages while you're zoomed in. Right to left mode swaps the sides.
  To turn it off, tap the middle of the screen, open the reader settings and switch off
  "Tap left or right to turn pages". "Swap left and right" is there too.
- Double tap to zoom: double tap a page to zoom in on the spot you tapped, and double
  tap again to zoom back out. It works in every reading mode now, webtoon included, where
  you can also pinch to zoom and drag the zoomed strip around. Zooming in and out is
  animated, and a zoomed page can't be dragged off the screen any more.
- Cloudflare checks are easier to get past. When a source fails because the site wants
  you to prove you're human, Noctra now says so and shows a Verify in browser button that
  opens the site, like Komikku does. Pass the check, come back, and it loads again by
  itself. This works on source, series and reader screens, in Search all sources, and on
  error pop-ups, and Noctra spots more kinds of Cloudflare pages than before, including
  ones from Mihon extensions.
- Hide series with no chapters: turn it on under Settings > Library to leave out series
  that have no chapters yet, so they don't clutter your library.
- Data folder: keep your library through a reinstall. Pick a folder when you first open
  Noctra, or later under Settings > Data folder. Your library, reading progress, plugins,
  themes, settings and downloads are kept there, so after reinstalling you pick the same
  folder and Noctra offers to bring everything back. New downloads are saved in the folder,
  and chapters you downloaded before are moved there. Tracker sign-ins aren't kept, so sign
  in again after a restore.
- Download queue. More > Download queue shows every chapter waiting to download, in
  order, with progress for the one downloading now. Drag a chapter by its handle to change
  the order, or use its menu to move it (or its whole series) to the top. Pause and resume
  all downloads from the top bar or the notification, retry or remove failed chapters, and
  tick "Only on Wi-Fi" to keep downloads off mobile data. The queue is kept when you close
  the app, and a series page links to it while chapters are downloading.
- Long-press a page in the reader to save it to your gallery (Pictures/Noctra), share it,
  or set it as your home or lock screen wallpaper. "Crop in another app" lets your gallery
  or wallpaper app frame it first.
- PDF files in Local files. Put a .pdf in your Local files folder and it shows up like
  any other chapter or book: one PDF on its own is a one-chapter series, and PDFs inside
  a series folder are its chapters. Pages are drawn sharp enough to zoom into, and the
  first page becomes the cover. A PDF that's locked with a password or damaged shows a
  message saying so instead of blank pages.
- Real Mihon extensions. Add an extension list such as Keiyoushi's and every extension
  in it can be installed from Browse > Plugins, the same ones Mihon uses, so far more
  sites work than before. Each extension shows once with all its languages, updates
  like any plugin, and the ones with settings (such as a mirror or image quality) get a
  settings button. Extensions only install when they're signed with their list's key.
  Sites you installed before keep working as they are.
- "Surprise me" picks your next read. In the Library menu (the sliders button), tap
  Surprise me to open a random series from your "Plan to read" category. No such
  category? It picks from series you haven't started yet.
- More control over caching in Settings > Advanced. Pick how big the image cache may
  grow (128 MB up to 5 GB, or no limit), have images you haven't opened for a while
  removed by themselves, or start every session with an empty cache. "Clear all caches"
  empties the image cache, the built-in browser's cache and temporary files in one go,
  and the cache line now shows how many images it holds.
- New reader loading options in Settings > Advanced: how many pages load ahead of the one
  you're reading (2 to 20), whether the next chapter loads early, and how much memory the
  reader may use to keep pages ready.
- Request timeout in Settings > Advanced > Network, so slow sites get more time before
  Noctra gives up.
- Animated covers. Covers that move on the site (GIF or animated WebP) now play in the
  app while they're on screen, in your library, when browsing and on series pages, and
  stop when you scroll past them. Turn it off in Settings > Appearance > Animated covers.
  Data saver keeps covers still.

### Improved

- Long download queues no longer stop after ten minutes: downloads show an ongoing
  notification and keep going in the background.
- Choose how big covers are when browsing a source. The size button at the top left,
  next to Popular and Latest, switches between Large (two per row on phones), Medium
  (three) and Small (four), and Noctra remembers your pick. Covers sit on cleaner cards
  with the title underneath, and series already in your library get a clear "In library" tag.
- Pages that fail to load now try again by themselves. The reader shows what went
  wrong and counts down to the next try, waiting a little longer each time, and tries
  at once when your connection comes back. Tap "Retry now" to skip the wait, or turn
  it off in Settings > Reader > "Retry failed pages automatically". Pages that need a
  browser check show "Verify in browser" and load again when you come back.
- The image cache now keeps the pages and covers you open most and removes the ones you
  haven't looked at, instead of the oldest downloads, and it stays within its limit while
  you read instead of only when the app starts.
- Global search is easier to use. Sources that found something move to the top, a bar
  shows how many sources are done, and you can show only sources with results or only
  certain languages. Tap a source's name to open its own search with more results, tap
  Retry on a source that failed, and series you already have are marked "In library".
  When a library search finds nothing, "Search all sources" looks for it everywhere.
- Pick which plugins to remove. "Remove all plugins" is now "Remove plugins": tick the
  ones you want gone (or tap Select all) and remove them together. You can also
  long-press an installed plugin to start picking.

### Fixed

- Webtoon mode no longer skips a whole chapter's worth of pages when you scroll on into
  another chapter. This happened in series with long chapters (about 100 pages or more).
- Pages that don't load no longer send you to the next chapter. In webtoon mode each one
  now holds its place as a full black screen with its page number and a Retry button, and
  when it loads it starts from its top. Auto-scroll waits for it too. If a source sends no
  pages at all for a chapter, you see an error with Retry instead of being moved on.

## 0.4.1 — 2026-12-18

### New

- "Open site" on every source. When you browse a source, tap the open-in-browser button at
  the top to open the site itself in Noctra's browser, handy for logging in or passing a
  site check.
- Remove all plugins. In Browse > Plugins, the menu at the top now has "Remove all
  plugins", which uninstalls every plugin at once after you confirm. Your library and
  repositories are kept.
- Endless webtoon scrolling. In Webtoon mode you no longer tap "Next chapter": keep
  scrolling and the next chapter loads right below, with a short divider showing which
  chapter you finished and which one starts. Scroll up past the first page to go back
  into the previous chapter. Chapters you've moved past are let go to save memory, and
  progress, read marks and reading time follow the chapter you're on.

### Fixed

- The clock, battery and other status bar icons stay hidden while reading in fullscreen.
  They used to come back after opening the next chapter, and on some phones after pulling
  down the notification shade or closing a menu.

## 0.4.0 — 2026-12-17

### New

- A new look for Noctra: a purple crescent moon with cherry blossoms. It's the new app
  icon on your home screen, the splash screen and notifications, and it works with
  Android's themed icons too.
- Crash reports. If Noctra ever crashes, it saves what went wrong and sends a report to
  GitHub the next time you open it, so the crash can be found and fixed. A report has the
  error, the app version and your phone model, and nothing from your library. See your
  crash logs under More > About > "Crash logs", and turn sending off in
  More > Security and privacy > "Send crash reports".
- Home screen widget. Add the Noctra widget to your home screen to see the series you're
  reading, with your chapter and page, and the series in your library that have new
  chapters. Tap the series you're reading to jump straight back into the chapter, or tap a
  series with new chapters to open its page. If you use the app lock, the widget keeps
  what you're reading hidden.
- Tablet and foldable layouts. On a wide screen held sideways, paged mode shows two
  pages side by side like an open book (the cover stays on its own so the rest pair up
  the way they were printed, and double-page art gets the whole screen). Pick when it
  happens in Settings > Reader > "Two-page spreads". On tablets and open foldables the
  library keeps your series list on the left and opens the picked series on the right,
  series pages put their info beside the chapter list, and the tabs move to a rail at the
  side.
- Page bookmarks with notes. In the reader, tap the new bookmark-plus button to
  bookmark the page you're on and add a note if you like. Your bookmarked pages are listed
  on the series page under "Page bookmarks"; tap one to jump straight back to that page.
  They're saved in backups and follow a series when you migrate it.
- Cover colors. Each series page, and the reader menu while you read it, takes its
  accent color from the series' cover, so every series feels a little different. It works
  with any theme, leaves black-and-white covers alone, and can be turned off in
  Settings > Appearance > "Cover colors".
- Next chapter forecast. A series page now guesses when the next chapter will come out
  ("Next chapter expected around 20 Dec 2026"), from how often chapters have come out
  lately. It tells you when a chapter is running late, or when a series looks like it's
  on a break.
- Reading stats. See how many chapters you've read, how long you've spent reading, your
  reading streaks and your most read series, for each year or for all time. Each year
  gets a recap with your busiest month and top genres. Open it from the chart button in
  History, or from More > Reading stats. Chapters you finished before this update count
  too; reading time is counted from now on. Reading in incognito mode isn't counted.
- Read manga stored on your phone. In Browse, tap Local files and choose a folder. Each
  folder inside it is a series, and its .cbz or .zip files or folders of images are the
  chapters. A .cbz or .zip file on its own is a one-chapter series. A cover.jpg in a
  series folder becomes its cover, and a details.json (as Mihon writes it) fills in the
  description, authors and genres. Local series work in your library like any other.
- Local files now read CBR and EPUB too, alongside CBZ, ZIP and folders of images. EPUB
  pages follow the book's own page order, and a single EPUB shows its title, author and
  description. Text-only EPUBs (novels) aren't supported, since Noctra shows pictures.
- Automatic backups. In Settings > Data and storage, turn on "Automatic backups" and
  pick a folder (one synced to the cloud is a good choice). Noctra saves a backup there
  every day, or every 2 days or weekly if you prefer, and keeps the newest 5, or as many
  as you choose. "Back up now" writes one straight away.
- Incognito mode. Turn it on at the top of the More tab (or in Security and privacy) to
  read without leaving a trace: chapters you read aren't added to your history, your
  reading position isn't saved, and nothing is sent to MyAnimeList or AniList. A strip
  above the tabs reminds you while it's on.
- Download new chapters automatically. Turn on Settings > Downloads > "Download new
  chapters", and when a library update finds new chapters of a series you've started
  reading, they download for offline reading. By default they wait for Wi-Fi; you can
  allow mobile data too.
- Library categories. Your library now has a tab for each category, starting with
  Reading, Plan to read and Completed. Long-press series to select them, then tap the
  folder button to put them in categories. A series can be in several. Add, rename,
  reorder or delete categories from the library menu under "Edit categories".
- When you add a series to your library, Noctra asks which categories to put it in. You
  can change them later from the series' menu under "Categories".
- Backups include your categories.
- Move a series to another source: open it, tap ⋮ > Migrate to another source and pick
  it from the search results. Your read chapters, reading position, history, tracking and categories
  come along, and you can keep the old one in your library too.
- Adding a series that is already in your library from another source now warns you,
  and offers to migrate it to the new source instead, keeping your read chapters,
  history, tracking and categories. You can still add both if you want.
- Series with chapters found by a library update get a "new" badge on their cover, and a
  New tab in the library lists them. A chapter stops counting as new once you read it.
  Turn the badge off under Settings > Library > New chapter badges.
- "Skip completed series" under Settings > Library leaves series their source marks as
  completed out of update checks, so checks finish faster.
- Each series remembers its own reading mode. Switch between webtoon and paged from the
  reader's menu and that series opens the same way next time; the rest keep the default
  from Settings > Reader. Pick "Default" in the reader's settings to undo it.
- Auto-scroll for webtoons. Tap the middle of the page, then Auto-scroll; tap the middle
  again to pause. Set the speed in the reader's settings or Settings > Reader.
- Night filter for reading in the dark. Turn it on in the reader's settings, then set how
  dim and how warm the pages look. It goes darker than your screen's lowest brightness.
- Search filters. Sources that offer them get a Filters button: pick genres, status,
  type and sort order, on their own or together with a title search. Madara and
  MangaThemesia sites have them, with each site's own genre list.
- About 40 more of Keiyoushi's sites read in Noctra: sites built on ZeistManga, Keyoapp,
  MangaHub and WPComics now install as sources, like the Madara and MangaThemesia ones.
- Nightly builds. Turn on Settings > About > Nightly builds to get new features to try
  before they reach a release. They may have bugs; turn the switch off to go back to
  normal releases from the next one.
- Data saver, under More > Data saver. Turn it on for mobile data only or always: the
  reader then loads fewer pages ahead. You can also have pages and covers load as smaller
  images (through the free wsrv.nl image service), at the quality you choose. Downloads
  keep full quality. The Wi-Fi-only switches for updates and downloads are gathered there too.
- Advanced settings, under More > Advanced:
  - DNS over HTTPS (Cloudflare, Google, AdGuard or Quad9), for networks that block or break sites.
  - A custom user agent, for sites that block the default one.
  - Clear WebView data, to reset the built-in browser.
  - Clean up the database: remove series you only browsed.
  - Reset the reading mode you chose for each series.
  - Share app logs for a bug report.
  - Turn off battery optimization, so library updates and downloads keep running.

### Improved

- Backups now include your reading stats. Your reading time, chapters finished, streaks and
  top series come back when you restore a backup, including series you read without adding
  them to your library. Restoring the same backup twice doesn't count anything twice.
- New-chapter notifications are now one per series, with its cover and the new chapter
  titles, bundled together. "Read now" opens the first new chapter, and "Mark read"
  clears them without opening the app.
- The reading-progress filters (In progress, Not started, Caught up) moved from the
  library tabs into the library menu, next to "Unread only".
- After you check for new chapters and some arrive, the library switches to the New tab.
- Switching reading mode mid-chapter keeps your place instead of jumping back.
- The language picker in Browse > Plugins lists English first and remembers the language
  you picked last.

### Fixed

- Clear cookies now takes effect at once, instead of after restarting the app.
- Screen titles and menus no longer sit under the clock, battery and camera at the top of the screen.

## 0.3.5 — 2026-12-17

### New

- "What's new" appears once after every update with what changed since the version you
  had before.
- Update log in More > About lists what's new and fixed in every version.
- AniList tracking. Sign in under Settings > Tracking, then link a series from its
  tracking sheet to send your reading progress to AniList, alongside MyAnimeList.
- Add a Mihon extension list, such as `github.com/keiyoushi/extensions`, under Browse >
  Plugins > Repositories. Every site on it is listed. Sites built on the Madara and MangaThemesia
  themes (about 220 of Keiyoushi's) install as sources and read like any other source.
  Sites Noctra can't read yet open in your browser.

### Improved

- Plugins moved into Browse, as a tab next to your sources. The bottom bar no longer has
  a Plugins button.
- The plugin list has a search box, a language filter and a "Readable in Noctra" filter
  once it gets long.

## 0.3.4 — 2026-12-16

### Fixed

- Checking for app updates no longer fails with a network error when GitHub's hourly
  limit for your connection is used up. The app reads the public release page instead.

## 0.3.3 — 2026-12-16

### New

- Themes can now change the layout, not just the colors. A theme can pick the library
  look (classic, or spotlight with a big Continue reading card) and the series page look
  (classic small cover, or a full-width banner).

### Improved

- Noctra, the original look without the big cover pictures, is the default theme again.
  Ember is the theme with the pictures.

## 0.3.2 — 2026-12-16

### Improved

- Adding a plugin or theme repository accepts any GitHub link: with or without
  `https://` or `www.`, `.git` clone links, and links to a branch or the readme.

## 0.3.1 — 2026-12-16

### Fixed

- "Get themes" no longer fails with a 404. The theme store now points at the
  Noctra-Themes repository, and installs that saved the old address are updated once.

## 0.3.0 — 2026-12-16

### New

- Themes: install themes from theme repositories, import one from a file, and see live
  previews in More > Appearance > Theme. Ember, ink black with a vermilion accent, is
  new.
- Downloads: download a chapter, the next 1 or 5, all unread or everything, and read
  offline. Options for Wi-Fi only, delete after reading, and delete all.
- Backup and restore of your library, progress, tracking, repositories, themes and
  settings. Account sign-ins are never included.

### Improved

- Library redesign with a Continue reading card and tabs for All, Reading, Planned and
  Caught up.
- Series page redesign with a full cover, genre chips, per-chapter progress and a Resume
  button that opens the chapter you are actually reading.
- Reader bars: chapter arrows, page counter, slider, bookmark, a settings sheet and quick
  toggles for reading direction and fit. Paged mode can fit to width.
- Status and navigation bar icons follow the app theme.

## 0.2.0 — 2026-12-16

### New

- History tab: recently read series by day. Tap to resume, remove one or clear all.
- Search every installed source at once.
- Library display options: compact grid, comfortable grid or list, covers per row,
  unread badges and an "Unread only" filter.
- Reader options: tap zones, volume-key page turning, fullscreen, page counter,
  background color and webtoon side padding.
- Pure black dark mode.
- New chapter checks can run every 6 hours to weekly, on Wi-Fi only or while charging.
- App lock with fingerprint or screen lock, and hiding content in recents and
  screenshots.

### Improved

- Pages open much faster and use less memory. The reader loads ahead and preloads the
  next chapter near the end of the current one.
- Cloudflare-protected sources load faster.
- Settings are grouped into pages.

## 0.1.1 — 2026-12-16

### New

- First release: a library with new chapter checks, a fast page renderer, source plugins
  installed from GitHub, MyAnimeList tracking and in-app updates.
- Sources protected by Cloudflare, such as Asura Scans, load inside the app instead of
  sending you to a browser.

### Fixed

- The app no longer hangs on startup.
