<h1 align="center">NoctraReader: free manga reader for Android</h1>

<p align="center">
  <img src="docs/images/banner.jpg" alt="Noctra (NoctraReader), a fast, free manga, manhwa and webtoon reader app for Android" width="100%">
</p>

<p align="center">
  <a href="https://github.com/TRMNL/NoctraReader/releases/latest"><img alt="Latest release" src="https://img.shields.io/github/v/release/TRMNL/NoctraReader?style=flat-square&color=9B7BFF&label=download"></a>
  <img alt="Android 8.0 or newer" src="https://img.shields.io/badge/Android-8.0%2B-7FD6C9?style=flat-square&logo=android&logoColor=white">
  <img alt="Built with Rust and Kotlin" src="https://img.shields.io/badge/built%20with-Rust%20%2B%20Kotlin-C9BEFF?style=flat-square">
</p>

<p align="center">
  <b>Your manga library, beautifully dark.</b><br>
  Read from hundreds of sites, keep your place everywhere, and make the app look the way you like.
</p>

<p align="center">
  <a href="https://github.com/TRMNL/NoctraReader/releases/latest"><b>⬇ Download the latest APK</b></a>
  &nbsp;·&nbsp;
  <a href="CHANGELOG.md">What's new</a>
  &nbsp;·&nbsp;
  <a href="docs/wiki/Home.md">Wiki</a>
  &nbsp;·&nbsp;
  <a href="docs/DEVELOPING.md">For developers</a>
</p>

**NoctraReader** (Noctra for short) is a free manga reader app for Android phones, tablets and
foldables. Read manga, manhwa, manhua and webtoons from hundreds of sites, download chapters to
read offline, open your own CBZ, CBR, EPUB and PDF files, and track your progress on MyAnimeList and
AniList. There are no ads and you don't need an account. If you've used Mihon or Tachiyomi,
you'll feel at home, and you can install the same extensions.

## Screenshots

<p align="center">
  <img src="docs/images/screenshots/library.jpg" alt="NoctraReader manga library with a Continue reading card, in the Ember theme" width="30%">
  &nbsp;
  <img src="docs/images/screenshots/browse.jpg" alt="Browsing popular manga from a source in NoctraReader" width="30%">
  &nbsp;
  <img src="docs/images/screenshots/app-stats.png" alt="Manga reading stats with a yearly recap" width="30%">
</p>
<p align="center">
  <img src="docs/images/screenshots/app-library.png" alt="Manga library with category tabs and new-chapter badges" width="30%">
  &nbsp;
  <img src="docs/images/screenshots/app-history.png" alt="Manga reading history by day, in the Sakura theme" width="30%">
  &nbsp;
  <img src="docs/images/screenshots/app-themes.png" alt="Manga reader theme picker with the Abyss theme applied" width="30%">
</p>
<p align="center"><sub>Top row: real screenshots. Bottom row and stats: drawn from the app's own screens with an invented sample library.</sub></p>

## Features

📚 **A library that keeps up with you.** Sort series into your own categories, get new
chapters checked in the background (every 6 hours up to weekly, Wi-Fi only if you want) with a
notification for each series, and pick up right where you left off from the *Continue reading*
card or the home screen widget. Noctra even predicts when the next chapter will come out.

⚡ **A reader that feels instant.** Pages are decoded and tiled by a native engine, so even
long webtoon strips scroll smoothly. Noctra loads ahead and preloads the next chapter before
you reach the end. Paged or webtoon, left-to-right or right-to-left, tap zones, volume keys
and fit to width are all there. Bookmark a page with a note to find it again, and on tablets
and foldables, read two pages side by side.

🧩 **Hundreds of sites, safely.** Sources are small plugins you install from inside the app.
Add a Mihon extension list such as Keiyoushi's and install the same extensions Mihon uses.
Noctra's own plugins run in a locked-down sandbox, and Mihon extensions only install when
they're signed with their list's key.

🎨 **Make it yours.** Pick a theme or download more from the theme store, with live previews.
Themes can change the layout too, from a classic grid to a big spotlight cover. Pure black
dark mode is one switch away, and each series page can take its colours from its cover.

📥 **Read offline.** Download a chapter, the next five, or everything unread, with Wi-Fi only
and delete-after-reading options. New chapters can download on their own. Already have files?
Open your own CBZ, CBR, EPUB, PDF and image folders.

📊 **See your reading.** Reading stats show chapters, time, streaks and your top series and
genres, with a yearly recap.

🔄 **Tracking built in.** Sync your progress to MyAnimeList and AniList as you read.

📱 **Two devices, one library.** Pair your phone and tablet, and your library and progress stay
the same on both, straight over Wi-Fi or a hotspot, with no account and no server.

🔒 **Private by design.** Incognito mode, app lock with your fingerprint, content hidden from
recents and screenshots, and automatic backups that never include your account sign-ins.

🆕 **Always improving.** Noctra updates itself from GitHub and shows what's new after every
update. Want features early? Turn on *Settings → About → Nightly builds*.

## Download and install NoctraReader

1. Download the `universal` APK (for example `noctra-0.5.0-universal.apk`) from the
   [latest release](https://github.com/TRMNL/NoctraReader/releases/latest) and open it on
   your phone. Android may ask you to allow installs from your browser or file manager.
2. Open **Browse → Plugins** and install the sources you like. To add a Mihon extension
   list, tap the repositories button at the top and paste its link, for example `github.com/keiyoushi/extensions`.
3. Search for a series, tap **Add to library**, and start reading.

Noctra needs Android 8.0 or newer. Future updates install from inside the app.

## Questions

**Is NoctraReader free?** Yes. It's free to download, with no ads and no account.

**Is it on Google Play?** No. Download the APK from the
[releases page](https://github.com/TRMNL/NoctraReader/releases/latest) here on GitHub, and the
app keeps itself up to date after that.

**Is it a Mihon or Tachiyomi alternative?** Yes. Noctra is its own app, not a fork, and it can
install the same extensions Mihon uses from lists such as Keiyoushi's.

**Can I read manga offline?** Yes. Download chapters in the app, or open CBZ, CBR, EPUB and
PDF files and image folders already on your phone.

**Does it work for manhwa and webtoons?** Yes. Webtoon mode scrolls long strips smoothly, and
paged mode reads left-to-right or right-to-left.

**Is there an iPhone or PC version?** No, NoctraReader is for Android only.

## Contribute

- **Write a source plugin:** see [NoctraReaderPlugins](https://github.com/TRMNL/NoctraReaderPlugins).
- **Design a theme:** see [Noctra-Themes](https://github.com/TRMNL/Noctra-Themes).
- **Build the app or change it:** see [docs/DEVELOPING.md](docs/DEVELOPING.md) for the
  architecture, setup (including MyAnimeList and AniList client IDs), building and releases.
- **Found a bug?** [Open an issue](https://github.com/TRMNL/NoctraReader/issues/new).

<sub>Noctra doesn't host any content. What you read comes from the sources you choose to install.</sub>
