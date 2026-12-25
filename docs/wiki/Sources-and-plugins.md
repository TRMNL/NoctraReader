# Sources and plugins

A source is one website that Noctra can read from. You get sources by installing plugins under **Browse > Plugins**.

## Noctra's own sources

These are there from the start. The list includes MangaDex, Asura Scans, MangaPark, Mangapill, MangaKatana and a handful of others. The current list is in the [plugins repo](https://github.com/TRMNL/NoctraReaderPlugins).

They run in a sandbox. A plugin like this can ask Noctra to fetch a web page and hand back what it found. It can't touch your files or the rest of the phone.

## Mihon extension lists

Noctra can install the same extensions that Mihon (formerly Tachiyomi) uses.

1. In **Browse > Plugins**, tap the repositories button at the top.
2. Paste the list's address, for example `github.com/keiyoushi/extensions`.
3. Tap **Add**, then **Close**.

The Plugins tab now has a lot more in it. Use the search box and the language filter, or you'll be scrolling for a while.

Some extensions have their own settings, such as which mirror to use or the image quality. Those show a gear button once they're installed.

**Only add lists you trust.** Unlike Noctra's own plugins, Mihon extensions are Android code and don't run in the sandbox. Noctra checks that each one is signed with the key its list says it should be, which stops somebody swapping the file. It can't tell you whether the people behind the list are honest.

## Updating and removing

Plugins with a newer version move to **Updates** at the top of the Plugins tab. Tap **Update**.

To remove one, tap **Remove** next to it. To remove several, long-press one and tick the others. Series from a removed source stay in your library, but they can't load new chapters until you install it again.

## Browsing

At the top of a source you can switch between **Popular** and **Latest**. The button to the left of those changes how big the covers are. Sources that support it have a **Filters** button for things like genre and status. For some genre lists, a second tap on a genre excludes it.

**Open site**, in the top bar, opens the actual website inside Noctra. That's where you log in if a site needs an account.

## Searching everywhere at once

The search button in the top bar of Browse asks every installed source. Results arrive as each site answers, and sources that found something move to the top. You can narrow it down to **Has results** or to certain languages. Tap a source's name to carry on searching just that one.

Anything you already have is marked **In library**.

## The site wants to know if I'm human

Many manga sites use Cloudflare. When one of them asks for a check, Noctra shows **Verify in browser**. Tap it, do the check, go back, and the page loads again. If it keeps asking, see [Fixing problems](Fixing-problems.md#cloudflare-keeps-asking).

## My site isn't anywhere

You can add it yourself, often without writing code. See [Making sources and themes](Making-sources-and-themes.md).
