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
  <a href="https://github.com/TRMNL/NoctraReader/releases/latest"><b>Download the latest APK</b></a>
  &nbsp;·&nbsp;
  <a href="https://trmnl.github.io/NoctraReader/">Website</a>
  &nbsp;·&nbsp;
  <a href="CHANGELOG.md">What's new</a>
  &nbsp;·&nbsp;
  <a href="docs/wiki/Home.md">Wiki</a>
  &nbsp;·&nbsp;
  <a href="docs/DEVELOPING.md">For developers</a>
</p>

**NoctraReader** is a free manga reader app for Android. Read manga, manhwa and webtoons, download chapters offline, use Mihon/Tachiyomi extension lists, and track on MyAnimeList and AniList.

There are no ads and no account to make. The app calls itself Noctra, so that's the name you'll see on your phone.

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
<p align="center"><sub>The first two are from a real phone. The rest are the app's own screens with a made-up library.</sub></p>

## What it does

**Library.** Sort your series into categories. Noctra checks for new chapters in the background and sends a notification when it finds some. It also guesses when the next chapter is due, based on how often they've been coming out.

**Reading.** Webtoon mode for long strips, or single pages in either direction for manga and comics. Double tap to zoom, tap the sides to turn pages, and bookmark a page with a note if you want to find it later. Tablets and foldables can show two pages side by side.

**Sources.** Noctra comes with no manga in it. You install a source for each site you read on, either one of [Noctra's own](https://github.com/TRMNL/NoctraReaderPlugins) or an extension from a Mihon list such as Keiyoushi's. Noctra's own sources run in a sandbox. Mihon extensions don't, so only add lists you trust.

**Offline.** Download chapters one at a time or all at once, and have new ones download by themselves. You can also open CBZ, CBR, EPUB and PDF files, or folders of images, that are already on your phone.

**Tracking and stats.** Your progress goes to MyAnimeList and AniList if you sign in. The app keeps its own history too, with reading time, streaks and a recap for each year.

**Two devices.** Pair a phone and a tablet and they share the same library and progress over Wi-Fi or a hotspot. This needs version 0.5.1 or newer on both.

**Themes.** A few are built in and you can download more. Some change the layout as well as the colors.

**Privacy.** There's an incognito mode, an app lock, and a switch that hides the app from recents and screenshots. If the app crashes it sends a report to this repo with nothing from your library in it, and you can turn that off.

The [wiki](docs/wiki/Home.md) explains all of it, setting by setting.

## Download and install

You need Android 8.0 or newer.

1. Open the [latest release](https://github.com/TRMNL/NoctraReader/releases/latest) on your phone and download the file ending in `-universal.apk`.
2. Open it. Android may ask you to allow installs from your browser or file manager.
3. In Noctra, go to **Browse > Plugins** and install the sources you want. To add a Mihon list, tap the repositories button at the top and paste its address, for example `github.com/keiyoushi/extensions`.
4. Search for a series, tap **Add to library**, and start reading.

After that the app tells you when there's an update and installs it for you. If you want to try new features early, turn on **More > About > Nightly builds**.

## Questions

**Is NoctraReader on Google Play?** No, only here on GitHub.

**Is it a fork of Mihon or Tachiyomi?** No, it's a separate app. It can install the same extensions, so it works as an alternative to either one.

**Is there an iPhone or PC version?** No, just Android.

**Something's broken.** Try [Fixing problems](docs/wiki/Fixing-problems.md) in the wiki, or [open an issue](https://github.com/TRMNL/NoctraReader/issues/new).

## Helping out

You can [add a source](https://github.com/TRMNL/NoctraReaderPlugins), [make a theme](https://github.com/TRMNL/Noctra-Themes), or work on the app itself. It's written in Kotlin and Rust, and [docs/DEVELOPING.md](docs/DEVELOPING.md) covers setup and building.

Noctra doesn't host any manga. Everything you read comes from the sources you install.
