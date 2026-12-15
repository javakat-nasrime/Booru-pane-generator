# Booru pane generator

Works on phones (Edit / Preview views with a bottom download bar; on touch devices Download opens the share sheet where supported). Generates cropped, screenshot-style images of a Danbooru-style search bar and its results. Fonts, sizes and colours follow Danbooru's open-source stylesheet. Static site, no build step: open `index.html` or serve the directory.

## Modes

**Search sequence** — a list of steps, each with the full query and a result count. Every step renders as its own pane. Panes are framed like comic-strip panels. A step can change any number of tags; tags added since the previous step are highlighted in the bar and listed as chips (`Added`, `Excluded` for `-tag`, `Removed`). The result line shows the count, the delta from the previous step, and the page count. Export one step, all steps as a ZIP of PNGs, or all steps as one strip PNG (column count and strip background colour are configurable).

**Tag dropdown** — a search bar with an autocomplete list. Enter suggestions one per line as `tag_name count [category]`; the category (`general`, `artist`, `copyright`, `character`, `meta`) sets the tag colour, and the typed part of each tag is bolded.

Counts accept `12,340`, `96k`, `2.1M`. Theme, pane width and export scale are global. State is kept in `localStorage` and mirrored into the URL hash (`#s=…`), so copying the address (or "Copy link") gives a link that restores the same setup.

PNG export uses [html-to-image](https://github.com/bubkoo/html-to-image) 1.11.13 (MIT), vendored in `vendor/`.
