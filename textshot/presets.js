'use strict';

// Everything inside the exported image is styled here, not in app.css: the same
// CSS text goes into the preview's shadow root and into the exported SVG, so the
// two always match. Sizes are in em, so the text size option scales a whole design.

const SHOT_CSS = `
.shot {
  all: initial; box-sizing: border-box; display: flex; flex-direction: column; justify-content: center;
  width: var(--w); min-height: var(--h, 0); padding: var(--m); background: var(--back);
  font-size: var(--fs); -webkit-text-size-adjust: none; text-size-adjust: none;
}
.shot *, .shot *::before, .shot *::after { box-sizing: border-box; }
.card {
  --mono: 'JetBrains Mono', ui-monospace, Menlo, Consolas, monospace;
  --soft: color-mix(in srgb, var(--ink) 7%, transparent);
  --line: color-mix(in srgb, var(--ink) 20%, transparent);
  --muted: color-mix(in srgb, var(--ink) 68%, var(--paper));
  position: relative; background: var(--paper); color: var(--ink);
  padding: 2.4em 2.6em; line-height: 1.6; overflow-wrap: anywhere;
}
.shot.bare .card { flex: 1; box-shadow: none; display: flex; flex-direction: column; justify-content: center; }
.body { min-width: 0; }
.body > :first-child { margin-top: 0; }
.body > :last-child { margin-bottom: 0; }
p, ul, ol, blockquote, pre, table, .figure { margin: 0 0 1em; }
h1, h2, h3, h4, h5, h6 { margin: 1.5em 0 .5em; line-height: 1.2; font-weight: 700; text-wrap: balance; }
h1 { font-size: 2em; margin-top: 1em; }
h2 { font-size: 1.45em; }
h3 { font-size: 1.18em; }
h4, h5, h6 { font-size: 1em; }
.plain p { white-space: pre-wrap; }
a { color: var(--accent); text-decoration: underline; text-decoration-thickness: .06em; text-underline-offset: .16em; }
strong, b { font-weight: 700; }
mark { background: var(--mark, #ffe58a); color: inherit; padding: 0 .15em; }
ul, ol { padding-left: 1.5em; }
li { margin: .3em 0; }
li > ul, li > ol { margin: .3em 0; }
li::marker { color: var(--accent); font-variant-numeric: normal; }
li:has(> .box), li:has(> p > .box) { list-style: none; }
.box {
  display: inline-block; position: relative; width: .95em; height: .95em; margin: 0 .5em 0 -1.45em;
  border: .1em solid currentColor; border-radius: .18em; vertical-align: -.12em;
}
.box.on { background: var(--accent); border-color: var(--accent); }
.box.on::after {
  content: ''; position: absolute; left: .24em; top: .04em; width: .25em; height: .48em;
  border: solid var(--paper); border-width: 0 .13em .13em 0; transform: rotate(45deg);
}
blockquote { padding-left: 1.1em; border-left: .2em solid var(--accent); color: var(--muted); }
blockquote > :last-child, li > p:last-child { margin-bottom: 0; }
hr { border: 0; border-top: 1px solid var(--line); margin: 1.8em 0; }
code, kbd { font-family: var(--mono); font-size: .86em; line-height: 1; background: var(--soft); padding: .12em .35em; border-radius: .25em; }
pre { font-family: var(--mono); font-size: .84em; line-height: 1.6; background: var(--soft); padding: 1em 1.2em; border-radius: .4em; white-space: pre-wrap; tab-size: 2; }
pre code { font: inherit; background: none; padding: 0; }
.code pre { background: none; padding: 0; margin: 0; border-radius: 0; }
table { border-collapse: collapse; width: 100%; font-variant-numeric: tabular-nums; }
th, td { padding: .5em .7em; text-align: left; vertical-align: top; border-bottom: 1px solid var(--line); overflow-wrap: break-word; }
th { font-weight: 700; }
th:first-child, td:first-child { padding-left: 0; }
th:last-child, td:last-child { padding-right: 0; }
[align=center] { text-align: center; }
[align=right] { text-align: right; }
img { display: inline-block; max-width: 100%; height: auto; vertical-align: middle; border-radius: .3em; }
.noimg { display: inline-block; padding: .5em .8em; border: 1px dashed var(--line); color: var(--muted); font-size: .85em; }
sup, sub { line-height: 0; }
.hljs-comment, .hljs-quote { color: var(--c-dim, var(--muted)); font-style: italic; }
.hljs-keyword, .hljs-selector-tag, .hljs-literal, .hljs-name, .hljs-tag .hljs-name { color: var(--c-key, var(--accent)); }
.hljs-string, .hljs-regexp, .hljs-addition, .hljs-template-tag { color: var(--c-str, var(--accent)); }
.hljs-number, .hljs-symbol, .hljs-built_in, .hljs-type, .hljs-bullet { color: var(--c-num, var(--accent)); }
.hljs-title, .hljs-section, .hljs-attr, .hljs-attribute, .hljs-selector-class { color: var(--c-fn, var(--ink)); }
.hljs-deletion { color: var(--c-num, var(--accent)); text-decoration: line-through; }
`;

const LIGHT_SYNTAX = '--c-key: #a3208f; --c-str: #1b7a3d; --c-num: #b04a00; --c-fn: #1f56c4;';

// back: default backdrop colour. fonts: files in textshot/fonts/ the design needs.
const PRESETS = [
  {
    id: 'clean', name: 'Clean', back: '#b9cdea', fonts: ['schibsted', 'jetbrains'],
    css: `.card { --paper: #fff; --ink: #161a22; --accent: #1f5fd0; ${LIGHT_SYNTAX}
      font-family: 'Schibsted Grotesk', system-ui, sans-serif; border-radius: .7em; box-shadow: 0 .1em .2em #2a4a7a33, 0 1.2em 2.6em #2a4a7a40; }
      h1 { letter-spacing: -.025em; } h2 { letter-spacing: -.015em; }`,
  },
  {
    id: 'night', name: 'Night', back: '#3b4668', fonts: ['schibsted', 'jetbrains'],
    css: `.card { --paper: #1c2233; --ink: #dfe5f2; --accent: #9dbdff; --mark: #6b5a1e;
      --c-key: #d6a8ff; --c-str: #9fdca8; --c-num: #ffbd85; --c-fn: #9dbdff;
      font-family: 'Schibsted Grotesk', system-ui, sans-serif; border-radius: .7em; box-shadow: 0 1.2em 2.6em #0c102066; }
      h1, h2, h3 { color: #fff; letter-spacing: -.015em; }`,
  },
  {
    id: 'paperback', name: 'Paperback', back: '#2d5244', fonts: ['literata', 'jetbrains'],
    css: `.card { --paper: #f8f8f2; --ink: #24261f; --accent: #2b6a50; ${LIGHT_SYNTAX}
      font-family: Literata, Georgia, serif; line-height: 1.7; padding: 3.4em 3.6em; border-radius: .1em .35em .35em .1em;
      background-image: linear-gradient(90deg, #24261f26, #24261f0a 1.1em, transparent 2.2em); box-shadow: .3em .5em 1.6em #0b1d1666; }
      h1, h2, h3 { font-weight: 500; } h1 { text-align: center; font-size: 2.1em; margin-bottom: 1.1em; }
      blockquote { border: 0; padding: 0 2em; font-style: italic; }
      hr { border: 0; text-align: center; } hr::before { content: '* * *'; letter-spacing: .5em; margin-right: -.5em; }`,
  },
  {
    id: 'booru', name: 'Booru wiki', back: '#d1d1da', fonts: [],
    css: `.card { --paper: #fff; --ink: #000; --accent: #0075f8; --muted: #5b5c79; --line: #d1d1da; --soft: #f0f0f4;
      --mono: Consolas, Menlo, 'DejaVu Sans Mono', monospace; --c-key: #a800aa; --c-str: #00802a; --c-num: #c00004; --c-fn: #0075f8;
      font-family: Verdana, 'DejaVu Sans', Helvetica, sans-serif; line-height: 1.5; padding: 1.6em 1.8em; border: 2px solid #000; }
      h1, h2, h3, h4, h5, h6 { font-family: Tahoma, Verdana, 'DejaVu Sans', Helvetica, sans-serif; }
      h1 { font-size: 1.7em; } h2 { font-size: 1.35em; } a { text-decoration: none; }
      th { background: var(--soft); } th, td, th:first-child, td:first-child, th:last-child, td:last-child { padding: .35em .6em; border: 1px solid var(--line); }
      blockquote { border: 1px solid var(--line); background: var(--soft); padding: .8em 1em; color: inherit; }
      pre { border-radius: 0; border: 1px solid var(--line); }`,
  },
  {
    // Every line height and gap is one ruled line, so text sits on the rules.
    id: 'card', name: 'Index card', back: '#3f7d86', fonts: ['kalam', 'jetbrains'],
    css: `.card { --paper: #fdfdfb; --ink: #1d2f6f; --accent: #cf3f52; --r: var(--lh);
      font-family: Kalam, 'Comic Sans MS', cursive; line-height: var(--r); padding: calc(var(--r) * 2) 2.4em var(--r); border-radius: .25em; box-shadow: 0 .4em 1.4em #0c2d3266;
      background-image: linear-gradient(#e2707c, #e2707c), repeating-linear-gradient(transparent 0 calc(var(--r) - 1px), #a8cbe4 calc(var(--r) - 1px) var(--r));
      background-size: 100% 2px, 100% 100%; background-position: 0 calc(var(--r) * 2 - 2px), 0 0; background-repeat: no-repeat; }
      .body > * { position: relative; top: .12em; }
      h1, h2, h3, h4, h5, h6 { line-height: var(--r); margin: var(--r) 0 0; }
      h1 { font-size: 1.5em; } h2 { font-size: 1.25em; color: var(--accent); } h3 { font-size: 1.1em; }
      p, ul, ol, blockquote, pre, table { margin: 0 0 var(--r); } li, li > ul, li > ol { margin: 0; }
      hr { border: 0; height: var(--r); margin: 0; }
      pre { line-height: var(--r); padding: 0 0 0 1.2em; background: none; } code { background: none; padding: 0; }
      th, td { padding-top: 0; padding-bottom: 0; border: 0; } th { color: var(--accent); }`,
  },
  {
    id: 'window', name: 'Code window', back: '#ef7f6d', fonts: ['jetbrains'],
    css: `.card { --paper: #2a1f3d; --ink: #ebe4f5; --accent: #ffb27a; --mark: #6a4a85;
      --c-dim: #a294b8; --c-key: #ff93b8; --c-str: #b5e48c; --c-num: #ffc46b; --c-fn: #8fd3ff;
      font-family: var(--mono); font-size: .88em; line-height: 1.65; padding: 3.6em 2em 2em; border-radius: .7em; box-shadow: 0 1.3em 2.8em #5a1f2f70; }
      .card::before { content: ''; position: absolute; left: 1.3em; top: 1.3em; width: .8em; height: .8em; border-radius: 50%;
        background: #6d5b8a; box-shadow: 1.35em 0 #6d5b8a, 2.7em 0 #6d5b8a; }
      h1 { font-size: 1.6em; } h2 { font-size: 1.25em; } h3 { font-size: 1.05em; } h1, h2, h3 { color: var(--accent); }
      pre, code { font-size: 1em; }`,
  },
  {
    id: 'blueprint', name: 'Blueprint', back: '#173f78', fonts: ['jetbrains'],
    css: `.card { --paper: #1f55a0; --ink: #eef5ff; --accent: #ffe27a; --mark: #3f7bd0;
      --c-dim: #b3cdf2; --c-key: #ffe27a; --c-str: #b9f3d0; --c-num: #ffc9a3; --c-fn: #fff;
      font-family: var(--mono); font-size: .9em; line-height: 1.65; padding: 3em; outline: 1.5px solid #cfe2ff; outline-offset: -1em;
      background-image: linear-gradient(#ffffff17 1px, transparent 1px), linear-gradient(90deg, #ffffff17 1px, transparent 1px); background-size: 1.4em 1.4em; }
      h1, h2, h3 { font-weight: 600; } h1 { font-size: 1.7em; padding-bottom: .4em; border-bottom: 1.5px solid #cfe2ff; } h2 { font-size: 1.3em; }
      pre, code { font-size: 1em; } th, td { border: 1px solid #cfe2ff99; } th:first-child, td:first-child, th:last-child, td:last-child { padding: .5em .7em; }`,
  },
  {
    id: 'receipt', name: 'Receipt', back: '#f0b429', fonts: ['vt323'],
    css: `.card { --paper: #fcfcfc; --ink: #26262b; --accent: #26262b; --mono: VT323, monospace; --tooth: .55em;
      font-family: VT323, 'Courier New', monospace; font-size: 1.3em; line-height: 1.25; width: 100%; max-width: 24em; margin: 0 auto; padding: 2.2em 1.6em;
      -webkit-mask: conic-gradient(from 135deg at top, #0000, #000 1deg 89deg, #0000 90deg) top / calc(var(--tooth) * 2) 51% repeat-x, conic-gradient(from -45deg at bottom, #0000, #000 1deg 89deg, #0000 90deg) bottom / calc(var(--tooth) * 2) 51% repeat-x;
      mask: conic-gradient(from 135deg at top, #0000, #000 1deg 89deg, #0000 90deg) top / calc(var(--tooth) * 2) 51% repeat-x, conic-gradient(from -45deg at bottom, #0000, #000 1deg 89deg, #0000 90deg) bottom / calc(var(--tooth) * 2) 51% repeat-x; }
      h1, h2, h3, h4, h5, h6 { font-weight: 400; } h1 { font-size: 2em; line-height: 1; text-align: center; margin-bottom: .6em; } h2 { font-size: 1.4em; border-bottom: 2px dashed; padding-bottom: .15em; }
      hr { border-top: 2px dashed; margin: 1em 0; } th, td { padding: .15em .5em; border: 0; } thead th { border-bottom: 2px dashed; }
      blockquote { border-left: 2px dashed; } pre, code { font-size: 1em; background: none; padding: 0; } li { margin: .1em 0; } .box { border-radius: 0; }`,
  },
  {
    id: 'poster', name: 'Poster', back: '#ffc2d6', fonts: ['bricolage', 'jetbrains'],
    css: `.card { --paper: #ffc2d6; --ink: #1b2a9c; --accent: #1b2a9c; --muted: #1b2a9c; --mark: #fff36b;
      font-family: 'Bricolage Grotesque', system-ui, sans-serif; font-weight: 500; font-size: 1.1em; line-height: 1.45; padding: 1.4em; }
      h1 { font-size: 3.4em; line-height: .92; font-weight: 800; letter-spacing: -.045em; margin-bottom: .4em; } h2 { font-size: 1.8em; font-weight: 800; letter-spacing: -.03em; }
      strong, b { font-weight: 800; background: #fff36b; padding: 0 .15em; } blockquote { border: 0; padding: 0; font-size: 1.4em; line-height: 1.2; font-weight: 700; }
      pre { background: #1b2a9c; color: #ffd9e6; border-radius: 0; } pre * { color: inherit !important; } .code pre { padding: 1.2em 1.4em; }
      th, td { border-color: #1b2a9c; border-bottom-width: 2px; } hr { border-top: .35em solid; }`,
  },
];
