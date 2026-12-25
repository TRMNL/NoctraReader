# Backups and new phones

There are two ways to keep your library safe. They solve different problems, and you can use both.

| | Data folder | Backup file |
|---|---|---|
| Updates itself | Yes | Only if you turn on automatic backups |
| Includes downloaded chapters | Yes | No |
| Survives uninstalling the app | Yes | Yes |
| Survives losing the phone | No | Yes, if you keep it somewhere else |
| Goes back to an earlier day | No | Yes |

Neither one includes your MyAnimeList and AniList sign-ins, so sign in again afterwards.

## The data folder

Set it under **More > Data and storage > Data folder**. Noctra keeps your library, settings and downloads there and saves them again each time you leave the app.

After reinstalling, pick the same folder when Noctra asks and choose **Restore**.

**Careful with "Don't restore".** Noctra then starts using the folder for the new, empty library, and the old one saved in it gets replaced.

## Backup files

**More > Data and storage > Create backup** saves one file with your library, progress, stats, tracking links, plugin list, themes and settings. Put it wherever you like.

**Restore backup** adds to what's already there and deletes nothing, so it's safe to run on a phone you've been using.

### Automatic backups

Turn on **Automatic backups** in the same place and pick a folder. Daily, every 2 days and weekly are the choices, and Noctra keeps the newest 5 unless you change that. If the folder is one that another app syncs to your computer or a cloud service, you're covered when the phone is lost.

## Moving to a new phone

1. On the old phone, use **Create backup** and send the file to the new phone.
2. Install Noctra on the new one.
3. **More > Data and storage > Restore backup**, and pick the file.
4. Sign in to your trackers again.

Downloaded chapters don't come along this way. If you want those too, copy the whole data folder across and pick it when Noctra first asks.

When the restore finishes, Noctra tells you about any source it couldn't install. Add those by hand under **Browse > Plugins**.

## Coming from Mihon or Tachiyomi

Noctra can't read their backup files. Your extension list works, though, so the same sites are available, and local files with `details.json` carry over. If you track on MyAnimeList or AniList, link the series to see your chapter count from there. Noctra won't tick the chapters off for you: long-press the last one you read and choose **Mark previous as read**.
