# Installing and updating

You need Android 8.0 or newer. Noctra isn't on the Play Store, so you install it from an APK file.

1. Open the [latest release](https://github.com/TRMNL/NoctraReader/releases/latest) on your phone.
2. Under **Assets**, download the file ending in `-universal.apk`.
3. Open it. The first time, Android asks whether your browser or file manager may install apps. Allow it, go back, and tap **Install**.

## What are the other APKs?

The same app, cut down to one type of processor so the download is smaller. Most phones from the last several years are `arm64-v8a`. `armeabi-v7a` is for old 32-bit phones and `x86_64` is mostly for emulators. If you aren't sure, universal works on all of them. When Noctra updates itself it downloads the universal one anyway.

`SHA256SUMS.txt` has the checksums, if you like to verify what you download.

## Updates

Noctra looks for a new version when you open it, at most once every 12 hours. When there is one, you get a pop-up with a **Download & install** button. To look right now, use **More > About > Check for updates**.

The first in-app update asks for permission again, because this time it's Noctra installing the app and not your browser. Allow it, then tap **Install** once more.

After an update, a "What's new" screen lists what changed since the version you had. You can read the whole history later under **More > About > Update log**.

## Nightly builds

New features go into nightly builds before they reach a normal release. Turn them on with **More > About > Nightly builds**. Expect the odd bug.

Your library stays put when you switch. If you turn nightlies off again, you keep the build you have until the next normal release comes out, and then update to that.

Make a [backup](Backups-and-new-phones.md) before you start with nightlies.

## Uninstalling

Uninstalling deletes your library along with the app, unless you set up a data folder or saved a backup first. It takes a minute: [Backups and new phones](Backups-and-new-phones.md).
