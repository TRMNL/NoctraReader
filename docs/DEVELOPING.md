# Developing Noctra

How the app is built, how to set it up and build it, and how releases work. For what the
app does, see the [README](../README.md).

This repository is the app. The source plugins, such as Asura Scans, live in
[TRMNL/NoctraReaderPlugins](https://github.com/TRMNL/NoctraReaderPlugins), which downloads `crates/plugin-sdk` from here as a
git dependency. Keep this repository public so that works.

## Architecture

```
┌──────────────────────── Android app (Kotlin, Jetpack Compose) ────────────────────────┐
│  Screens + ViewModels only: draws UI, hands work to the core, shows WebView/CustomTabs│
└───────────────────────────────────────┬───────────────────────────────────────────────┘
                                        │ UniFFI (generated Kotlin, suspend functions)
┌───────────────────────────────────────▼───────────────────────────────────────────────┐
│ noctra-core (Rust)                                                                     │
│  services/   browse · library · reader       ← use cases, one file each               │
│  plugins/    repository · manager · runtime  ← GitHub repos, install, wasmi sandbox   │
│  tracker/    MyAnimeList (OAuth2 PKCE), AniList (implicit grant), auto-sync           │
│  updater     GitHub Releases → APK download                                           │
│  net/        HTTP client, cookies (Cloudflare hand-off), disk image cache             │
│  db/         SQLite with versioned migrations                                         │
│  sync/       pairing and encrypted device sync over Wi-Fi (Noise protocol)             │
│  imaging     decode → trim → resize → tile, using ▼                                   │
└───────────────┬────────────────────────────────────────────┬──────────────────────────┘
                │                                            │
   ┌────────────▼────────────┐                  ┌────────────▼─────────────┐
   │ imgproc (C++17 kernels) │                  │ plugins (.wasm, sandboxed)│
   │ margin detection, box/  │                  │ built with plugin-sdk,    │
   │ bilinear resize, alpha  │                  │ (NoctraReaderPlugins)     │
   └─────────────────────────┘                  └───────────────────────────┘
```

| Path | What it is |
|---|---|
| `crates/plugin-api` | Data types and JSON ABI shared by the app and plugins. |
| `crates/plugin-sdk` | What plugin authors use: the `Source` trait, an HTTP client, and HTML and text helpers. |
| `crates/imgproc` | C++ image kernels behind a small, safe Rust API. |
| `crates/core` | Everything the app does, exposed to Kotlin through `api.rs`. |
| `crates/uniffi-bindgen` | Generates the Kotlin bindings. |
| `android/` | The Kotlin UI. Gradle builds the Rust core with cargo-ndk. |

Plugins run in a WebAssembly interpreter with a fuel budget and a memory cap. They can
only make HTTP requests through the host. Plugins ship as `.wasm`, not native code, so
one build runs on every device and every ABI.

## First-time setup

1. **GitHub account.** `android/gradle.properties` points at `TRMNL/NoctraReader` (app updates)
   and `TRMNL/NoctraReaderPlugins` (plugins). If you fork the project, change these to your
   own account. Release builds in CI fill both in from the account that owns the
   repository anyway, so only local builds read them.
2. **MyAnimeList (optional).** Create a client at <https://myanimelist.net/apiconfig>.
   Choose the *Android* app type and set the redirect URL to `noctra://mal-auth`.
   Save the Client ID as the `MAL_CLIENT_ID` repository secret, or put it in
   `noctra.malClientId` for local builds.
   **AniList (optional)** works the same way: create a client at
   <https://anilist.co/settings/developer> with the redirect URL `noctra://anilist-auth`,
   and save its numeric Client ID as `ANILIST_CLIENT_ID` or `noctra.anilistClientId`.
3. **Signing key for releases.** The updater can only install a new version if it is
   signed with the same key as the installed one, so create the key once and keep it safe:
   ```
   keytool -genkeypair -v -keystore noctra.jks -keyalg RSA -keysize 4096 -validity 36500 -alias noctra
   ```
   Then add these repository secrets: `NOCTRA_KEYSTORE_BASE64` (the output of
   `base64 -w0 noctra.jks`), `NOCTRA_KEYSTORE_PASSWORD`, `NOCTRA_KEY_ALIAS`, and
   `NOCTRA_KEY_PASSWORD`.

## Building

Rust only (core and C++ kernels):

```
cargo test --workspace
```

The plugins are built and tested in NoctraReaderPlugins.

The Android app needs the Android SDK, an NDK, and JDK 17:

```
rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android
cargo install cargo-ndk
cd android && gradle :app:assembleDebug        # or open android/ in Android Studio
```

Gradle runs `cargo ndk` and the UniFFI generator on its own, so a change to the Rust code
is picked up by the next Gradle build.

Kotlin unit tests (view models, settings, the update log) run on the JVM, with the Rust
core replaced by `FakeCore` in `app/src/test/.../testing`:

```
cd android && gradle :app:testDebugUnitTest
```

To test a view model, build it with `TestApp(scope = backgroundScope)` inside `runTest`,
and add the core calls it makes to `FakeCore`. `MainDispatcherRule` runs the main thread
and background core calls on the test's dispatcher, so `advanceUntilIdle()` waits for both.

## CI and releases

| Workflow | Trigger | Does |
|---|---|---|
| `ci.yml` | Push or PR | Update log entry; fmt, clippy, and Rust tests; debug APK; Kotlin unit tests |
| `release.yml` | A `vX.Y.Z` tag | Signed release APKs (per ABI plus universal) on a GitHub Release, with notes from `CHANGELOG.md` |
| `nightly.yml` | Nightly, and every push to `nightly` | Merges `main` into the `nightly` branch and publishes it as a prerelease `vX.Y.Z-nightly.N` |

**To ship a version**:

1. Add a `## X.Y.Z — YYYY-MM-DD` section to [`CHANGELOG.md`](../CHANGELOG.md) with what's
   new, improved or fixed, and set `noctra.version` in `android/gradle.properties` to
   the same version. The app shows that section as "What's new" after it updates, and
   lists every version under *More → About → Update log*. CI fails if the version in
   `gradle.properties` has no section, and the release workflow refuses a tag without one.
2. Push a tag. The app's version comes from the tag:

```
git tag v0.2.0 && git push origin v0.2.0
```

Installed apps check the Releases page at launch (at most every 12 hours) or from
Settings. They download the `universal` APK and hand it to the system installer.

**Nightly builds.** New features go to the `nightly` branch first: open the feature's
PR against `nightly`, with its `## Unreleased` lines in `CHANGELOG.md` as usual. Every
merge there, and a run each night at 02:00 Perth time when something changed, publishes a
signed prerelease named one patch above the newest release (`0.3.6-nightly.12`). The
build's "What's new" is the branch's `## Unreleased` section. Apps with *Settings →
About → Nightly builds* turned on update to these; nobody else sees them. When a feature
works, open a second PR from the same feature branch to `main`. Nightly users move back
to normal releases when they turn the switch off and the next release ships. Only the
five newest nightlies are kept.

**Plugin repository.** Out of the box the app adds
`https://raw.githubusercontent.com/TRMNL/NoctraReaderPlugins/repo/index.json`, which
NoctraReaderPlugins publishes. Users can add any other repository from
*Browse → Plugins → Repositories*, either with a full URL or with `owner/repo` shorthand.
To write a plugin, see `PLUGINS.md` in NoctraReaderPlugins.

**Mihon extension lists.** The same dialog accepts a Mihon or Tachiyomi extension list,
such as `github.com/keiyoushi/extensions` (Keiyoushi's `index.json`, or a classic
`index.min.json`). Noctra never runs those extensions: they are Android code outside the
sandbox. It lists every site on them, and a site built on a theme that a *template plugin*
reads (Madara, MangaThemesia) installs as a copy of that template, which gets the site's
address and settings from the host (`noctra_plugin_sdk::site()`). NoctraReaderPlugins
publishes the templates under `templates` in its index, and `sites/keiyoushi.json` says
which Keiyoushi extensions they read. Every other site opens in the browser.

**SDK changes.** After you push a change to `crates/plugin-sdk` or `crates/plugin-api`,
run `cargo update` in NoctraReaderPlugins and push there. Plugins are then rebuilt and
checked against the new SDK.

## Website

https://trmnl.github.io/NoctraReader/ is built by `.github/scripts/build_site.py` and
published by the Website workflow on every push to `main` that touches it. The home page
is `site/home.html`. The guides are `docs/wiki` and "What's new" is `CHANGELOG.md`, so
edit those and the site follows. The top of the script says how to look at it locally.

## Where to change things

- **Add a screen:** add a route in `ui/navigation/Routes.kt` and a `feature/<name>/`
  package with a ViewModel and a Screen.
- **Add a theme:** themes live in [TRMNL/Noctra-Themes](https://github.com/TRMNL/Noctra-Themes)
  (format in its README). Bundled themes are in `android/app/src/main/assets/themes/`; a core
  test checks them against the same rules as downloaded ones.
- **Add a setting:** add a `Pref` in `android/.../data/Settings.kt` and a row on its page in
  `feature/settings/SettingsScreen.kt`; read it with `settings.<name>.flow` where it applies.
- **Add a core feature:** add a use case in `crates/core/src/services/`, then a thin method
  in `api.rs`. The Kotlin binding is regenerated on the next build.
- **Change the database schema:** add a migration at the end of
  `crates/core/src/db/migrations.rs`. Never edit a migration that has already shipped.
- **Sync something new between devices:** give it a time of change (kept by a trigger, see
  migration 8), then add it to `SyncSeries` and its merge in `crates/core/src/db/sync.rs`.
- **Add a tracker:** implement it next to `tracker/mal.rs` and register it in `tracker/mod.rs`.
- **Change the plugin ABI in a breaking way:** bump `ABI_VERSION` in `plugin-api`. The app
  refuses plugins built for a different ABI, and the catalog hides them.
