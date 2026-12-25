# Local files

If you already have manga on your phone, Noctra can read it. Go to **Browse**, tap **Choose folder** next to **Local files**, and pick the folder that holds your series.

## How to lay out the folder

One folder per series, one file or folder per chapter:

```
Manga/
  One Series/
    cover.jpg
    details.json
    Chapter 1.cbz
    Chapter 2.cbr
    Chapter 3/
      001.jpg
      002.jpg
  Single Volume.epub
  Artbook.pdf
```

Choose `Manga` here, not `One Series`. Picking one level too deep is the usual reason for a list that looks wrong.

A file sitting directly in the main folder becomes a series with one chapter. So does a series folder that has images straight inside it.

## What it reads

| Type | Notes |
|---|---|
| `.cbz`, `.zip` | |
| `.cbr`, `.rar` | |
| `.epub` | Picture books only. Novels won't work, since Noctra shows images and not text. |
| `.pdf` | Files locked with a password won't open. |
| Folders of images | `.jpg`, `.png`, `.webp`, `.gif` |

## Covers and descriptions

Put a `cover.jpg` in the series folder to choose the cover. Without one, the first page is used.

`details.json` is optional and uses Mihon's format, so files you made for Mihon carry over:

```json
{
  "title": "One Series",
  "author": "Somebody",
  "description": "What it's about.",
  "genre": ["Drama", "Mystery"],
  "status": "1"
}
```

For `status`, `1` is ongoing, `2` completed, `5` cancelled and `6` on hiatus.

## Good to know

Noctra reads these files where they are and doesn't copy them. Move or delete a file and the chapter stops opening. Put it back in the same place, with the same name, and it works again.

After adding files, pull down on the series page to pick up the new chapters.

Backups remember your progress in local series but don't contain the files. Copy those to a new phone yourself.
