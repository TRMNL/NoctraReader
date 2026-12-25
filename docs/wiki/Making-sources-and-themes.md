# Making sources and themes

## Add a site without code

Many manga sites are simple enough to describe in one JSON file, called a recipe. It says where the titles, chapters and images are on the page. You need to know, or be willing to look up, what a CSS selector is.

The guide is [RECIPES.md](https://github.com/TRMNL/NoctraReaderPlugins/blob/main/RECIPES.md) in the plugins repo. Add your file, open a pull request, and once it's merged everyone can install the source.

## Add a site with code

If a site builds its pages with JavaScript or does something odd, a recipe won't be enough and you'd write a plugin in Rust. That's [PLUGINS.md](https://github.com/TRMNL/NoctraReaderPlugins/blob/main/PLUGINS.md).

You can also host plugins yourself. People add your repository in the app the same way they'd add any other list.

## Make a theme

Two colors are enough to begin with: an accent and a background. Noctra works out the rest.

1. Copy [template.json](https://github.com/TRMNL/Noctra-Themes/blob/main/template.json) and change the id, the name and the colors.
2. Send it to your phone and import it from **More > Appearance > Theme**.
3. Happy with it? Open a pull request on [Noctra-Themes](https://github.com/TRMNL/Noctra-Themes) and it shows up under **Get themes** for everyone.

The [theme guide](https://github.com/TRMNL/Noctra-Themes#the-format) lists every color you can set.

## Work on the app

[DEVELOPING.md](https://github.com/TRMNL/NoctraReader/blob/main/docs/DEVELOPING.md) explains how the app is put together and how to build it.

## Fix this wiki

The pages are in [`docs/wiki`](https://github.com/TRMNL/NoctraReader/tree/main/docs/wiki) in the main repo. Edit them there. The wiki tab is a copy that gets overwritten.
