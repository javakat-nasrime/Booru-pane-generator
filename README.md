# Booru pane generator

Generates cropped, screenshot-style images of a Danbooru-style search bar and its results. Fonts, sizes and colours follow Danbooru's open-source stylesheet. Static site, no build step: open `index.html` or serve the directory. Works on phones: Edit and Preview views with a bottom download bar; on touch devices Download opens the share sheet where supported.

## Modes

**Search sequence** — a list of steps, each with the tags it changes and a result count. `tag` adds a tag, `-tag` excludes it, `!tag` removes it from the query (`!-tag` removes an exclusion); adding `tag` replaces `-tag` and vice versa. Tags carried over from the previous step are shown under each step and can be tapped to remove. Every step renders as its own pane. Panes are framed like comic-strip panels. A step can change any number of tags; tags added since the previous step are highlighted in the bar and listed as chips (`Added`, `Excluded` for `-tag`, `Removed`). The result line shows the count, the delta from the previous step, and the page count. Export one step, all steps as a ZIP, or all steps as one strip image; column count and strip background colour are configurable. Downloads are JPEG; copied images are PNG, the format clipboards accept.

**Tag dropdown** — a search bar with an autocomplete list. Enter suggestions one per line as `tag_name count [category]`; the category sets the tag colour, and the typed part of each tag is bolded. Categories start as Danbooru's (`general`, `artist`, `copyright`, `character`, `meta`, in its light and dark colours); you can rename them, recolour them, add or delete them, and reset them to the booru default. Renaming a category updates the suggestion lines that use it.

Counts accept `12,340`, `96k`, `2.1M`. Thumbnail placeholders come in small, medium and large; every size fills the row (smaller sizes show more thumbnails). Theme, pane width and export scale are global. State is kept in `localStorage` and mirrored into the URL hash (`#s=…`), so copying the address (or "Copy link") gives a link that restores the same setup.

Image export uses [html-to-image](https://github.com/bubkoo/html-to-image) 1.11.13 (MIT), vendored in `vendor/`.
