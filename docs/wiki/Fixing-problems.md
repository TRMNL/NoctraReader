# Fixing problems

## Cloudflare keeps asking

Tap **Verify in browser**, do the check, and wait until you see the actual site before you go back.

If it asks again straight away:

1. Go to **More > Advanced** and look at **User agent**. If you set your own, try **Reset**. If you never touched it, leave it.
2. Use **Clear WebView data** on the same page, then verify again. This signs you out of sites in Noctra's browser.
3. Turn off your VPN, or try mobile data. Cloudflare is stricter with some networks.

Some sites also block you for a while after a lot of requests. Waiting an hour is sometimes the fix.

## A source stopped working

Open the site itself with **Open site** at the top of the source.

- If the site is down there too, Noctra can't do anything about it. You can [move the series to another source](Library.md#moving-a-series-to-another-site).
- If the site works but the source says it "returned something unexpected", the site has probably changed. Look for an update in **Browse > Plugins**. If there isn't one, report it: for Noctra's own sources [here](https://github.com/TRMNL/NoctraReaderPlugins/issues), for a Mihon extension to whoever runs that list.

## Nothing loads from any source

Try another app to see if you're online. If only some sites fail, your network or provider may be blocking them: go to **More > Advanced > DNS over HTTPS** and pick Cloudflare or Quad9. For sites that are just slow, raise **Request timeout** on the same page.

## No new chapter notifications

Go through these in order.

1. Does Android allow Noctra to send notifications? Check in the phone's own settings.
2. Is **More > Library > Check automatically** set to something other than Never? Are **Only on Wi-Fi** or **Only while charging** holding it back?
3. Open **More > Advanced > Battery optimization**. If it's on for Noctra, tap to turn it off.
4. Some phone brands kill background apps no matter what. **Background work keeps stopping?**, also under Advanced, links to steps for each brand.

## Downloads don't start

Open **More > Download queue** and read the line at the top. It will say if the queue is paused, waiting for Wi-Fi or waiting for a connection. Tap the Wi-Fi option in the **⋮** menu there to allow mobile data.

## Series are missing from my library

Tap the sliders button in the library. Set the progress filter to **Any progress** and untick **Unread only**. Then look at the **All** tab instead of a category. If you turned on **More > Library > Hide series with no chapters**, that hides some too.

## My progress isn't saved

You're most likely in incognito mode. There's a strip above the tabs when it's on, and the switch is at the top of **More**.

## The reader is slow or the app closes

Under **More > Advanced > Reader loading**, set **Reader memory** to Low and lower **Pages loaded ahead**. If the phone is short on space, set a smaller **Cache size limit** too.

If pages load slowly on a fast connection, do the opposite and raise the number of pages loaded ahead.

## The update won't install

If Android says the app isn't installed or the package conflicts, the copy you have was signed with a different key, for example because you built it yourself. Make a backup, uninstall it, and install the one from the [releases page](https://github.com/TRMNL/NoctraReader/releases/latest).

## Reporting a bug

[Open an issue](https://github.com/TRMNL/NoctraReader/issues/new) with:

- your Noctra version (**More > About**), your phone and its Android version
- what you did, what you expected, and what happened
- the source and series, if it only happens with some

**More > Advanced > Share app logs** makes a log file you can attach. Do it right after the problem happens. Read through it first, since issues are public and a log may mention sites you visited.
