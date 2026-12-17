'use strict';

const STORE_KEY = 'booru-pane-generator:v1';
// Danbooru's tag categories and colours (light and dark themes). A category's
// colour '' means "Danbooru's colour for this name in the current theme".
const BOORU_COLORS = {
  light: { general: '#0075f8', artist: '#c00004', copyright: '#a800aa', character: '#00ab2c', meta: '#fd9200' },
  dark: { general: '#009be6', artist: '#ff8a8b', copyright: '#c797ff', character: '#35c64a', meta: '#ead084' },
};
const BOORU_CATS = Object.keys(BOORU_COLORS.light).map((name) => ({ name, color: '' }));

const DEFAULTS = {
  mode: 'seq',
  theme: 'light',
  width: 620,
  scale: 2,
  heading: true,
  seq: {
    perPage: 20,
    frame: true,
    gutter: '', // strip background; empty = theme default
    columns: 1,
    showChanges: true,
    highlight: true,
    showDelta: true,
    showPages: true,
    showPager: true,
    wrap: true,
    thumbs: 6,
    thumbSize: 'l', // s | m | l (l fills the width)
    steps: [
      // Each step lists only what changes: `tag` adds, `-tag` excludes, `!tag` removes.
      { changes: '1girl', count: '6,900,000' },
      { changes: 'blue_eyes', count: '1,950,000' },
      { changes: 'silver_hair long_hair -hat', count: '88,200' },
      { changes: '-solo -monochrome !long_hair !-hat', count: '19,600' },
    ],
  },
  dd: {
    query: '1girl blu',
    selected: 1,
    compact: true,
    caret: true,
    bold: true,
    cats: BOORU_CATS,
    items: [
      'blush 3.4M general',
      'blue_eyes 2.1M general',
      'blue_hair 1.0M general',
      'blunt_bangs 420k general',
      'blue_archive 118k copyright',
      'blurry 310k general',
      'blue_dress 150k general',
      'blue_(pokemon) 5.2k character',
      'bluethebone 1.3k artist',
    ].join('\n'),
  },
};

let state = load();

// The whole editor state travels in the URL hash (#s=<base64url JSON>), so a
// link restores exactly what was on screen. localStorage is the fallback.
function encodeState(obj) {
  let bin = '';
  for (const byte of new TextEncoder().encode(JSON.stringify(obj))) bin += String.fromCharCode(byte);
  return btoa(bin).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}

function decodeState(text) {
  const bin = atob(text.replace(/-/g, '+').replace(/_/g, '/'));
  return JSON.parse(new TextDecoder().decode(Uint8Array.from(bin, (c) => c.charCodeAt(0))));
}

function readHash() {
  const m = location.hash.match(/^#s=([\w-]+)$/);
  if (!m) return null;
  try { return decodeState(m[1]); } catch { return null; }
}

// Merge untrusted saved data over the defaults, keeping only values of the expected shape.
function normalize(saved) {
  const base = structuredClone(DEFAULTS);
  if (!saved || typeof saved !== 'object') return base;
  const take = (target, source) => {
    if (!source || typeof source !== 'object') return;
    for (const key of Object.keys(target)) {
      if (typeof source[key] === typeof target[key] && typeof target[key] !== 'object') target[key] = source[key];
    }
  };
  take(base, saved);
  take(base.seq, saved.seq);
  take(base.dd, saved.dd);
  if (!['seq', 'dd'].includes(base.mode)) base.mode = DEFAULTS.mode;
  if (!['light', 'dark'].includes(base.theme)) base.theme = DEFAULTS.theme;
  const clamp = (v, lo, hi, fallback) => (Number.isFinite(v) ? Math.min(hi, Math.max(lo, v)) : fallback);
  base.width = clamp(base.width, 280, 1600, DEFAULTS.width);
  base.scale = clamp(base.scale, 1, 3, DEFAULTS.scale);
  if (!['s', 'm', 'l'].includes(base.seq.thumbSize)) base.seq.thumbSize = DEFAULTS.seq.thumbSize;
  base.seq.thumbs = clamp(base.seq.thumbs, 0, 12, DEFAULTS.seq.thumbs);
  base.seq.columns = clamp(base.seq.columns, 1, 6, DEFAULTS.seq.columns);
  if (!/^#[0-9a-f]{6}$/i.test(base.seq.gutter)) base.seq.gutter = '';
  if (Array.isArray(saved.dd?.cats)) {
    const cats = saved.dd.cats.slice(0, 30)
      .filter((c) => c && typeof c === 'object' && typeof c.name === 'string')
      .map((c) => ({ name: catName(c.name), color: /^#[0-9a-f]{6}$/i.test(c.color) ? c.color.toLowerCase() : '' }));
    if (cats.length) base.dd.cats = cats;
  }
  const steps = Array.isArray(saved.seq?.steps) ? saved.seq.steps : [];
  let prev = []; // full query of the previous step, for converting old-format steps
  const clean = steps.slice(0, 100)
    .filter((st) => st && typeof st === 'object')
    .map((st) => {
      let changes = typeof st.changes === 'string' ? st.changes : null;
      if (changes === null) {
        // Links made before steps held only changes stored each step's full query.
        const q = tokens(String(st.query ?? ''));
        const added = q.filter((t) => !prev.includes(t));
        const flip = (t) => (t.startsWith('-') ? t.slice(1) : '-' + t);
        // A tag whose opposite was added is already dropped by that addition.
        const removed = prev.filter((t) => !q.includes(t) && !added.includes(flip(t)));
        changes = [...added, ...removed.map((t) => '!' + t)].join(' ');
      }
      prev = applyChanges(prev, changes);
      return { changes, count: String(st.count ?? '') };
    });
  if (clean.length) base.seq.steps = clean;
  return base;
}

function load() {
  const fromUrl = readHash();
  if (fromUrl) return normalize(fromUrl);
  try {
    return normalize(JSON.parse(localStorage.getItem(STORE_KEY)));
  } catch {
    return normalize(null); // corrupt or unavailable storage
  }
}

let hashTimer = 0;
let lastHash = location.hash;

function writeHash() {
  clearTimeout(hashTimer);
  lastHash = '#s=' + encodeState(state);
  history.replaceState(null, '', lastHash);
}

function save() {
  try { localStorage.setItem(STORE_KEY, JSON.stringify(state)); } catch { /* ignore */ }
  clearTimeout(hashTimer);
  hashTimer = setTimeout(writeHash, 250);
}

// ---------- helpers ----------

const $ = (sel, root = document) => root.querySelector(sel);
const esc = (s) => String(s).replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
// A function declaration (hoisted): normalize() uses it while the initial state loads.
function tokens(q) {
  return String(q).trim().split(/\s+/).filter(Boolean);
}
const fmt = (n) => n.toLocaleString('en-US');

// Accepts "12,340", "12340", "2.1M", "118k". Returns null if not a number.
function parseCount(text) {
  const m = String(text).trim().replace(/,/g, '').match(/^(\d+(?:\.\d+)?)([kmb])?$/i);
  if (!m) return null;
  const mult = { k: 1e3, m: 1e6, b: 1e9 }[(m[2] || '').toLowerCase()] || 1;
  return Math.round(parseFloat(m[1]) * mult);
}

// Same rounding as Danbooru's humanized_number helper.
function compact(n) {
  if (n >= 1e6) return (n / 1e6).toFixed(1) + 'M';
  if (n >= 1e4) return Math.floor(n / 1e3) + 'k';
  if (n >= 1e3) return (n / 1e3).toFixed(1) + 'k';
  return String(n);
}

const ICON_SEARCH = '<svg viewBox="0 0 16 16" width="14" height="14" fill="none" stroke="currentColor" stroke-width="2.4" stroke-linecap="round"><circle cx="6.5" cy="6.5" r="4.8"/><path d="M10.3 10.3 14.6 14.6"/></svg>';
const chevron = (d) => `<svg viewBox="0 0 10 16" width="7" height="12" fill="none" stroke="currentColor" stroke-width="2.4" stroke-linecap="round" stroke-linejoin="round"><path d="${d}"/></svg>`;
const ICON_PREV = chevron('M8 2 2 8l6 6');
const ICON_NEXT = chevron('M2 2l6 6-6 6');
const headingHtml = () => (state.heading ? '<div class="h2">Search</div>' : '');
const GO = `<div class="go">${ICON_SEARCH}</div>`;

function getPath(path) {
  return path.split('.').reduce((o, k) => o[k], state);
}

function setPath(path, value) {
  const keys = path.split('.');
  const last = keys.pop();
  keys.reduce((o, k) => o[k], state)[last] = value;
}

// ---------- sequence mode ----------

// Apply one step's changes to the previous query's tags.
//   tag   adds it (and drops -tag if present)
//   -tag  excludes it (and drops tag if present)
//   !tag  removes tag from the query; !-tag removes the exclusion
function applyChanges(prevTags, changes) {
  const out = [...prevTags];
  const drop = (t) => {
    const k = out.indexOf(t);
    if (k >= 0) out.splice(k, 1);
  };
  for (const t of tokens(changes)) {
    if (t.startsWith('!') && t.length > 1) {
      drop(t.slice(1));
      continue;
    }
    if (t.length > 1) drop(t.startsWith('-') ? t.slice(1) : '-' + t);
    if (!out.includes(t)) out.push(t);
  }
  return out;
}

// Full query (as tags) at every step.
function stepQueries() {
  const result = [];
  let cur = [];
  for (const st of state.seq.steps) {
    cur = applyChanges(cur, st.changes);
    result.push(cur);
  }
  return result;
}

function diffStep(i, queries = stepQueries()) {
  const cur = queries[i];
  const prev = i > 0 ? queries[i - 1] : [];
  const prevSet = new Set(prev);
  const curSet = new Set(cur);
  return {
    cur,
    added: new Set(cur.filter((t) => !prevSet.has(t))),
    removed: prev.filter((t) => !curSet.has(t)),
  };
}

function pagerHtml(pages) {
  if (pages <= 1) return '';
  const nums = [];
  const head = Math.min(pages, 5);
  for (let p = 1; p <= head; p++) nums.push(`<span class="${p === 1 ? 'cur' : ''}">${p}</span>`);
  if (pages > head + 1) nums.push('<span class="off">…</span>');
  if (pages > head) nums.push(`<span>${fmt(pages)}</span>`);
  return `<div class="pager"><span class="off">${ICON_PREV}</span>${nums.join('')}<span>${ICON_NEXT}</span></div>`;
}

// Target thumbnail size and gap (px) for the fixed sizes; they stretch slightly to fill the row.
const THUMB_FIT = { s: { size: 40, gap: 6 }, m: { size: 64, gap: 8 } };

function seqPaneHtml(i) {
  const o = state.seq;
  const step = o.steps[i];
  const { cur, added, removed } = diffStep(i);
  const count = parseCount(step.count);
  const prevCount = i > 0 ? parseCount(o.steps[i - 1].count) : null;

  const bar = cur.length
    ? cur.map((t) => {
        const cls = ['t', t.startsWith('-') ? 'neg' : '', o.highlight && added.has(t) ? 'new' : ''].filter(Boolean).join(' ');
        return `<span class="${cls}">${esc(t)}</span>`;
      }).join(' ')
    : '<span class="ph">Search</span>';

  let changes = '';
  if (o.showChanges) {
    const chips = [
      ...cur.filter((t) => added.has(t)).map((t) => t.startsWith('-')
        ? `<span class="chip neg"><i>Excluded</i><span>${esc(t)}</span></span>`
        : `<span class="chip add"><i>Added</i><span>${esc(t)}</span></span>`),
      ...removed.map((t) => `<span class="chip rem"><i>Removed</i><span>${esc(t)}</span></span>`),
    ];
    if (chips.length) changes = `<div class="changes">${chips.join('')}</div>`;
  }

  let results = '';
  if (count !== null) {
    const perPage = Math.max(1, Number(o.perPage) || 1);
    const pages = Math.ceil(count / perPage);
    let delta = '';
    if (o.showDelta && prevCount !== null && prevCount !== count) {
      const d = count - prevCount;
      delta = ` <span class="delta">(${d > 0 ? '+' : '−'}${fmt(Math.abs(d))})</span>`;
    }
    const pagesText = o.showPages && pages > 1 ? ` <span class="pages">· page 1 of ${fmt(pages)}</span>` : '';
    results = `<div class="results"><b>${fmt(count)}</b> ${count === 1 ? 'post' : 'posts'}${delta}${pagesText}</div>`;
    if (count === 0) {
      results += '<div class="none">No posts found.</div>';
    } else {
      let maxThumbs = Math.min(12, Math.max(0, Math.round(Number(o.thumbs)) || 0));
      // Small and medium fill the row with as many thumbnails as fit (count 0 still hides them).
      const fit = THUMB_FIT[o.thumbSize];
      if (fit && maxThumbs > 0) {
        const inner = paneWidth() - 28 - (o.frame ? 4 : 0); // pane padding and frame border
        maxThumbs = Math.max(1, Math.floor((inner + fit.gap) / (fit.size + fit.gap)));
      }
      const n = Math.min(count, perPage, maxThumbs);
      if (n > 0) {
        const slots = maxThumbs;
        const cells = Array.from({ length: slots }, (_, k) => `<div${k >= n ? ' style="visibility:hidden"' : ''}></div>`);
        results += `<div class="thumbs size-${esc(o.thumbSize)}">${cells.join('')}</div>`;
      }
      if (o.showPager) results += pagerHtml(pages);
    }
  }

  return `<div class="pane${o.frame ? ' framed' : ''}" data-theme="${esc(state.theme)}" style="width:${paneWidth()}px">
    ${headingHtml()}
    <div class="bar"><div class="input${o.wrap ? '' : ' nowrap'}">${bar}</div>${GO}</div>
    ${changes}${results}
  </div>`;
}

const GUTTER_DEFAULT = { light: '#d1d1da', dark: '#111118' };
const gutterColor = () => state.seq.gutter || GUTTER_DEFAULT[state.theme] || GUTTER_DEFAULT.light;
const paneWidth = () => Math.min(1600, Math.max(280, Number(state.width) || DEFAULTS.width));
const seqColumns = () => Math.min(6, Math.max(1, Math.round(Number(state.seq.columns)) || 1));

// The tags a step starts from, as tappable chips: tap to remove (or restore) one in this step.
function inheritHtml(i, queries = stepQueries()) {
  if (i === 0) return '';
  const removing = new Set(tokens(state.seq.steps[i].changes).filter((t) => t.startsWith('!')).map((t) => t.slice(1)));
  const chips = queries[i - 1].map((t) => {
    const off = removing.has(t);
    return `<button class="tagchip${off ? ' off' : ''}${t.startsWith('-') ? ' neg' : ''}" data-act="toggle-remove" data-i="${i}" data-tag="${esc(t)}" title="${off ? 'Keep' : 'Remove'} ${esc(t)}">${esc(t)}<i>${off ? '↺' : '✕'}</i></button>`;
  });
  return chips.length ? chips.join('') : '<span class="none">No tags yet</span>';
}

function refreshInherit() {
  const queries = stepQueries();
  for (const el of document.querySelectorAll('.inherit[data-i]')) el.innerHTML = inheritHtml(Number(el.dataset.i), queries);
}

function appearanceHtml() {
  const opt = (v, label, cur) => `<option value="${v}"${String(cur) === String(v) ? ' selected' : ''}>${label}</option>`;
  return `
    <h2>Appearance</h2>
    <div class="opts">
      <label>Theme <select data-path="theme">${opt('light', 'Light', state.theme)}${opt('dark', 'Dark', state.theme)}</select></label>
      <label><input type="checkbox" data-path="heading"${state.heading ? ' checked' : ''}> "Search" heading</label>
      <label>Width <input type="number" data-path="width" min="280" max="1600" step="10" value="${Number(state.width)}"></label>
      <label>Export scale <select data-path="scale" data-num>${opt(1, '1x', state.scale)}${opt(2, '2x', state.scale)}${opt(3, '3x', state.scale)}</select></label>
    </div>`;
}

function seqEditorHtml() {
  const o = state.seq;
  const check = (key, label) => `<label><input type="checkbox" data-path="seq.${key}"${o[key] ? ' checked' : ''}> ${label}</label>`;
  const queries = stepQueries();
  const steps = o.steps.map((s, i) => `
    <div class="step">
      <div class="step-head">
        <b>Step ${i + 1}</b>
        <button data-act="up" data-i="${i}" title="Move up"${i === 0 ? ' disabled' : ''}>↑</button>
        <button data-act="down" data-i="${i}" title="Move down"${i === o.steps.length - 1 ? ' disabled' : ''}>↓</button>
        <button data-act="insert" data-i="${i}" title="Insert an empty step after this one">+</button>
        <button data-act="del" data-i="${i}" title="Delete"${o.steps.length === 1 ? ' disabled' : ''}>✕</button>
      </div>
      <div class="step-row">
        <textarea class="q" rows="1" data-path="seq.steps.${i}.changes" placeholder="${i === 0 ? 'starting tags' : 'tag  -excluded  !removed'}" spellcheck="false" autocapitalize="none" autocorrect="off" enterkeyhint="done">${esc(s.changes)}</textarea>
        <input class="c" type="text" inputmode="decimal" data-path="seq.steps.${i}.count" value="${esc(s.count)}" placeholder="posts" aria-label="Post count for step ${i + 1}">
      </div>
      <div class="inherit" data-i="${i}">${inheritHtml(i, queries)}</div>
    </div>`).join('');

  return `
    <h2>Steps</h2>
    <p class="hint">Write only what each step changes: <code>tag</code> adds, <code>-tag</code> excludes, <code>!tag</code> removes (or tap a tag under the step). Counts: <code>12,340</code>, <code>96k</code>, <code>2.1M</code>; empty hides results.</p>
    ${steps}
    <button data-act="add" class="add-step">+ Add step</button>
    <h2>Display</h2>
    <div class="opts">
      ${check('frame', 'Panel frame')}
      ${check('showChanges', 'Change chips')}
      ${check('highlight', 'Highlight new tags in bar')}
      ${check('showDelta', 'Count delta')}
      ${check('showPages', 'Page number text')}
      ${check('showPager', 'Paginator')}
      ${check('wrap', 'Wrap long queries')}
      <label title="Number of thumbnails at Large size; Small and Medium fill the row. 0 hides them.">Thumbnails <input type="number" data-path="seq.thumbs" min="0" max="12" value="${Number(o.thumbs)}"></label>
      <label>Size <select data-path="seq.thumbSize">${[['s', 'Small'], ['m', 'Medium'], ['l', 'Large']].map(([v, t]) => `<option value="${v}"${o.thumbSize === v ? ' selected' : ''}>${t}</option>`).join('')}</select></label>
      <label>Strip background <input type="color" data-path="seq.gutter" value="${gutterColor()}">
        <button data-act="gutter-reset" title="Use the theme's default"${o.gutter ? '' : ' disabled'}>Default</button></label>
      <label>Columns <input type="number" data-path="seq.columns" min="1" max="6" value="${Number(o.columns)}"></label>
      <label>Posts per page <input type="number" data-path="seq.perPage" min="1" value="${Number(o.perPage)}"></label>
    </div>
    ${appearanceHtml()}`;
}

function seqAction(act, i, tag) {
  const steps = state.seq.steps;
  if (act === 'toggle-remove') {
    const list = tokens(steps[i].changes);
    const k = list.indexOf('!' + tag);
    if (k >= 0) list.splice(k, 1);
    else list.push('!' + tag);
    steps[i].changes = list.join(' ');
  }
  if (act === 'gutter-reset') state.seq.gutter = '';
  if (act === 'cat-add') state.dd.cats.push({ name: 'category' + (state.dd.cats.length + 1), color: '#5b5c79' });
  if (act === 'cat-del' && state.dd.cats.length > 1) state.dd.cats.splice(i, 1);
  if (act === 'cat-reset' && confirm('Replace the categories and colours with booru defaults?')) {
    // Renamed categories go back to the booru name in the same position.
    state.dd.cats.forEach((c, k) => { if (BOORU_CATS[k]) renameCatInItems(c.name, BOORU_CATS[k].name); });
    state.dd.cats = structuredClone(BOORU_CATS);
  }
  if (act === 'add') steps.push({ changes: '', count: steps[steps.length - 1]?.count ?? '' });
  if (act === 'insert') steps.splice(i + 1, 0, { changes: '', count: steps[i].count });
  if (act === 'del' && steps.length > 1) steps.splice(i, 1);
  if (act === 'up' && i > 0) [steps[i - 1], steps[i]] = [steps[i], steps[i - 1]];
  if (act === 'down' && i < steps.length - 1) [steps[i + 1], steps[i]] = [steps[i], steps[i + 1]];
}

// ---------- dropdown mode ----------

// One suggestion per line: "tag_name count [category]". Count and category are optional.
function parseItems(text) {
  return text.split('\n').map((line) => line.trim()).filter(Boolean).map((line) => {
    const parts = line.split(/\s+/);
    const names = state.dd.cats.map((c) => c.name.toLowerCase());
    let category = names[0] || '';
    let count = null;
    const last = parts[parts.length - 1].toLowerCase();
    // The last word is a category if it is a known one, or if a count stands before it
    // (an unknown or deleted category then falls back to the first one's colour).
    if (parts.length > 1 && (names.includes(last) || (parts.length > 2 && parseCount(parts[parts.length - 2]) !== null))) {
      parts.pop();
      if (names.includes(last)) category = last;
    }
    if (parts.length > 1 && parseCount(parts[parts.length - 1]) !== null) count = parseCount(parts.pop());
    return { name: parts.join(' '), count, category };
  });
}

// Category names are one word (they end a suggestion line).
function catName(v) {
  return String(v).trim().replace(/\s+/g, '_').slice(0, 40);
}

function catColor(c) {
  const theme = BOORU_COLORS[state.theme] || BOORU_COLORS.light;
  return c.color || theme[c.name.toLowerCase()] || theme.general;
}

// Point the suggestion lines that end in category `from` at `to`.
function renameCatInItems(from, to) {
  if (!from || !to || from.toLowerCase() === to.toLowerCase()) return;
  state.dd.items = state.dd.items.split('\n').map((line) => {
    const m = line.match(/^(.*\S)\s+(\S+)(\s*)$/);
    return m && m[2].toLowerCase() === from.toLowerCase() ? `${m[1]} ${to}${m[3]}` : line;
  }).join('\n');
}

const catsAreDefault = () => JSON.stringify(state.dd.cats) === JSON.stringify(BOORU_CATS);

function ddPaneHtml() {
  const o = state.dd;
  const items = parseItems(o.items);
  const endsWithSpace = /\s$/.test(o.query);
  const words = tokens(o.query);
  const typed = endsWithSpace ? '' : (words[words.length - 1] || '');
  const needle = typed.replace(/^-/, '').toLowerCase();

  const text = words.map((t) => `<span class="t${t.startsWith('-') ? ' neg' : ''}">${esc(t)}</span>`).join(' ') + (endsWithSpace && words.length ? ' ' : '');
  const caret = o.caret ? '<span class="caret"></span>' : '';
  const input = text || caret ? text + caret : '<span class="ph">Search</span>';

  const colorOf = Object.fromEntries(o.cats.map((c) => [c.name.toLowerCase(), catColor(c)]));
  const rows = items.map((it, k) => {
    const label = it.name.replace(/_/g, ' ');
    let name = esc(label);
    const at = needle ? it.name.toLowerCase().indexOf(needle) : -1;
    if (o.bold && at >= 0) {
      name = esc(label.slice(0, at)) + '<b>' + esc(label.slice(at, at + needle.length)) + '</b>' + esc(label.slice(at + needle.length));
    }
    const n = it.count === null ? '' : `<span class="n">${o.compact ? compact(it.count) : fmt(it.count)}</span>`;
    return `<div class="dd-row${k + 1 === Number(o.selected) ? ' sel' : ''}"><span class="name" style="color:${colorOf[it.category] || colorOf[o.cats[0]?.name.toLowerCase()] || catColor({ name: 'general', color: '' })}">${name}</span>${n}</div>`;
  }).join('');

  return `<div class="pane" data-theme="${esc(state.theme)}" style="width:${paneWidth()}px">
    ${headingHtml()}
    <div class="bar"><div class="input nowrap">${input}</div>${GO}</div>
    ${rows ? `<div class="dd">${rows}</div>` : ''}
  </div>`;
}

function ddEditorHtml() {
  const o = state.dd;
  const check = (key, label) => `<label><input type="checkbox" data-path="dd.${key}"${o[key] ? ' checked' : ''}> ${label}</label>`;
  return `
    <h2>Search bar text</h2>
    <label class="field">
      <input type="text" data-path="dd.query" value="${esc(o.query)}" spellcheck="false" autocapitalize="none" autocorrect="off">
      <span>The last word is the tag being typed; it is what gets bolded in the list.</span>
    </label>
    <h2>Suggestions</h2>
    <p class="hint">One per line: <code>tag_name count [category]</code>. Counts accept <code>2.1M</code>, <code>118k</code>, <code>5,200</code>. Category is one of the names below and sets the tag colour; without one, the first category is used. Highlighted row 0 = none.</p>
    <textarea rows="10" data-path="dd.items" spellcheck="false" autocapitalize="none" autocorrect="off">${esc(o.items)}</textarea>
    <h2>Categories</h2>
    <div class="cats">
      ${o.cats.map((c, i) => `<div class="cat-row">
        <input type="color" data-path="dd.cats.${i}.color" value="${catColor(c)}" title="Colour">
        <input type="text" data-path="dd.cats.${i}.name" data-orig="${esc(c.name)}" value="${esc(c.name)}" spellcheck="false" autocapitalize="none" autocorrect="off" aria-label="Category name">
        <button data-act="cat-del" data-i="${i}" title="Delete"${o.cats.length === 1 ? ' disabled' : ''}>✕</button>
      </div>`).join('')}
    </div>
    <div class="cat-actions">
      <button data-act="cat-add">+ Add category</button>
      <button data-act="cat-reset" title="Danbooru's categories and colours"${catsAreDefault() ? ' disabled' : ''}>Reset to booru default</button>
    </div>
    <h2>Display</h2>
    <div class="opts">
      ${check('compact', 'Short counts (2.1M)')}
      ${check('bold', 'Bold the typed part')}
      ${check('caret', 'Text caret')}
      <label>Highlighted row <input type="number" data-path="dd.selected" min="0" value="${Number(o.selected)}"></label>
    </div>
    ${appearanceHtml()}`;
}

// ---------- rendering ----------

const ICON_DOWNLOAD = '<svg viewBox="0 0 16 16" width="16" height="16" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M8 2v8.5M4.5 7.5 8 11l3.5-3.5M2.5 13.5h11"/></svg>';
const ICON_COPY = '<svg viewBox="0 0 16 16" width="14" height="14" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linejoin="round"><rect x="5.5" y="5.5" width="8" height="8" rx="1"/><path d="M10.5 5.5v-3h-8v8h3"/></svg>';

function shotHtml(file, paneHtml, i = -1) {
  return `<div class="shot" data-i="${i}">
    <div class="shot-tools">
      <span class="msg"></span>
      <button data-export="png" data-file="${esc(file)}" title="Download this panel">${ICON_DOWNLOAD.replace(/"16"/g, '"14"')}</button>
      <button data-export="copy" title="Copy this panel to the clipboard">${ICON_COPY}</button>
    </div>${paneHtml}</div>`;
}

const stripOpen = () => `<div class="strip${state.seq.frame ? ' framed' : ''}" style="grid-template-columns:repeat(${seqColumns()},max-content);background:${gutterColor()}">`;
const stackHtml = () => `${stripOpen()}${state.seq.steps.map((_, i) => seqPaneHtml(i)).join('')}</div>`;

// Render markup in the off-screen stage, at full size.
async function stageBlob(html, type) {
  const stage = $('#stage');
  stage.innerHTML = html;
  try {
    return await toBlob(stage.firstElementChild, type);
  } finally {
    stage.innerHTML = '';
  }
}

// Exported pixel size of some markup, as "W×H".
function stageSize(html) {
  const stage = $('#stage');
  stage.innerHTML = html;
  const r = stage.firstElementChild.getBoundingClientRect();
  stage.innerHTML = '';
  const k = Number(state.scale) || 1;
  return `${Math.round(r.width * k)}×${Math.round(r.height * k)}`;
}

const panelHtml = (shot) => (state.mode === 'dd' ? ddPaneHtml() : seqPaneHtml(Number(shot.dataset.i)));

const stepFile = (i) => `booru-step-${String(i + 1).padStart(2, '0')}.jpg`;

function renderPreview() {
  const actions = $('#preview-actions');
  const preview = $('#preview');
  let size;
  if (state.mode === 'seq') {
    const n = state.seq.steps.length;
    preview.innerHTML = stripOpen() + state.seq.steps
      .map((_, i) => shotHtml(stepFile(i), seqPaneHtml(i), i))
      .join('') + '</div>';
    size = stageSize(stackHtml());
    actions.innerHTML = `
      <button data-export="stack" class="download">${ICON_DOWNLOAD}<span>Download strip</span><small>${size} JPG</small></button>
      <button data-export="zip">All steps as ZIP <small>${n} JPG${n === 1 ? '' : 's'}</small></button>`;
  } else {
    preview.innerHTML = shotHtml('booru-dropdown.jpg', ddPaneHtml());
    size = stageSize(ddPaneHtml());
    actions.innerHTML = `
      <button data-export="main" data-file="booru-dropdown.jpg" class="download">${ICON_DOWNLOAD}<span>Download</span><small>${size} JPG</small></button>
      <button data-export="main-copy">Copy image</button>`;
  }
  actions.insertAdjacentHTML('beforeend', '<button data-export="link" title="Copy a link that restores this exact setup">Copy link</button><span class="msg"></span>');
  const main = actions.querySelector('.download');
  $('#mobile-dl').innerHTML = `<span class="msg"></span>${main.outerHTML.replace(/<small>.*?<\/small>/, '')}`;
  fitPreview();
}

// Scale the preview down to the available width (phones, many columns). Exports are
// rendered off-screen at full size, so this affects only what is shown.
function fitPreview() {
  const preview = $('#preview');
  const node = preview.firstElementChild;
  if (!node) return;
  node.style.zoom = '';
  const avail = preview.clientWidth;
  if (avail <= 0) return; // hidden view; refit when shown
  const k = Math.min(1, avail / node.offsetWidth);
  node.style.zoom = k < 1 ? String(k) : '';
  node.style.setProperty('--kinv', String(1 / k));
}

function setView(view) {
  document.body.dataset.view = view;
  for (const b of document.querySelectorAll('[data-view]')) {
    if (b.tagName === 'BUTTON') b.classList.toggle('on', b.dataset.view === view);
  }
  if (view === 'preview') fitPreview();
  else autosizeAll();
}

function autosize(el) {
  el.style.height = 'auto';
  el.style.height = `${el.scrollHeight + 2}px`;
}
const autosizeAll = () => document.querySelectorAll('textarea.q').forEach(autosize);

function renderEditor() {
  $('#editor').innerHTML = state.mode === 'seq' ? seqEditorHtml() : ddEditorHtml();
  for (const b of document.querySelectorAll('#modes button')) b.classList.toggle('on', b.dataset.mode === state.mode);
  autosizeAll();
}

function renderAll() {
  renderEditor();
  renderPreview();
}

// ---------- export ----------

// Downloads are JPEG (flat UI, small files). The clipboard only accepts PNG, so copies use PNG.
async function toBlob(node, type = 'image/jpeg') {
  const canvas = await htmlToImage.toCanvas(node, { pixelRatio: Number(state.scale) || 1, skipFonts: true });
  const blob = await new Promise((resolve) => canvas.toBlob(resolve, type, 0.92));
  if (!blob) throw new Error('Rendering produced no image');
  return blob;
}

// On phones, open the share sheet (Save Image, send to an app); elsewhere, download.
async function deliver(blob, name) {
  const file = new File([blob], name, { type: blob.type });
  if (matchMedia('(pointer: coarse)').matches && navigator.canShare?.({ files: [file] })) {
    try {
      await navigator.share({ files: [file] });
      return 'Shared';
    } catch (err) {
      if (err.name === 'AbortError') return '';
      // NotAllowedError: the render outlasted the tap's permission window. Fall back.
    }
  }
  download(blob, name);
  return 'Saved';
}

function download(blob, name) {
  const a = document.createElement('a');
  a.href = URL.createObjectURL(blob);
  a.download = name;
  document.body.append(a);
  a.click();
  a.remove();
  setTimeout(() => URL.revokeObjectURL(a.href), 5000);
}

function flash(el, text, isError) {
  if (!el) return;
  el.textContent = text;
  el.style.color = isError ? '#ff7b72' : '';
  clearTimeout(el._t);
  el._t = setTimeout(() => { el.textContent = ''; }, 2500);
}

// Minimal ZIP writer (stored, no compression: JPEG data is already compressed).
const CRC_TABLE = (() => {
  const t = new Uint32Array(256);
  for (let n = 0; n < 256; n++) {
    let c = n;
    for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
    t[n] = c >>> 0;
  }
  return t;
})();

function crc32(bytes) {
  let c = 0xffffffff;
  for (let i = 0; i < bytes.length; i++) c = CRC_TABLE[(c ^ bytes[i]) & 0xff] ^ (c >>> 8);
  return (c ^ 0xffffffff) >>> 0;
}

function zipStore(files) {
  const d = new Date();
  const time = (d.getHours() << 11) | (d.getMinutes() << 5) | (d.getSeconds() >> 1);
  const date = ((d.getFullYear() - 1980) << 9) | ((d.getMonth() + 1) << 5) | d.getDate();
  const parts = [];
  const central = [];
  let offset = 0;
  for (const f of files) {
    const name = new TextEncoder().encode(f.name);
    const crc = crc32(f.bytes);
    const size = f.bytes.length;
    const local = new DataView(new ArrayBuffer(30));
    local.setUint32(0, 0x04034b50, true);
    local.setUint16(4, 20, true);
    local.setUint16(6, 0x0800, true); // UTF-8 names
    local.setUint16(10, time, true);
    local.setUint16(12, date, true);
    local.setUint32(14, crc, true);
    local.setUint32(18, size, true);
    local.setUint32(22, size, true);
    local.setUint16(26, name.length, true);
    parts.push(local, name, f.bytes);
    const cd = new DataView(new ArrayBuffer(46));
    cd.setUint32(0, 0x02014b50, true);
    cd.setUint16(4, 20, true);
    cd.setUint16(6, 20, true);
    cd.setUint16(8, 0x0800, true);
    cd.setUint16(12, time, true);
    cd.setUint16(14, date, true);
    cd.setUint32(16, crc, true);
    cd.setUint32(20, size, true);
    cd.setUint32(24, size, true);
    cd.setUint16(28, name.length, true);
    cd.setUint32(42, offset, true);
    central.push(cd, name);
    offset += 30 + name.length + size;
  }
  const cdSize = central.reduce((sum, p) => sum + p.byteLength, 0);
  const end = new DataView(new ArrayBuffer(22));
  end.setUint32(0, 0x06054b50, true);
  end.setUint16(8, files.length, true);
  end.setUint16(10, files.length, true);
  end.setUint32(12, cdSize, true);
  end.setUint32(16, offset, true);
  return new Blob([...parts, ...central, end], { type: 'application/zip' });
}

async function handleExport(btn) {
  const kind = btn.dataset.export;
  const msg = btn.parentElement.querySelector('.msg');
  // Safari only allows clipboard writes started inside the click, so hand it a promise.
  const copyImage = async (html) => {
    await navigator.clipboard.write([new ClipboardItem({ 'image/png': stageBlob(html, 'image/png') })]);
    flash(msg, 'Copied');
  };
  const saveImage = async (html, name) => flash(msg, await deliver(await stageBlob(html), name));
  try {
    if (kind === 'png' || kind === 'copy') {
      const html = panelHtml(btn.closest('.shot'));
      if (kind === 'copy') await copyImage(html);
      else await saveImage(html, btn.dataset.file);
    } else if (kind === 'main' || kind === 'main-copy') {
      if (kind === 'main-copy') await copyImage(ddPaneHtml());
      else await saveImage(ddPaneHtml(), btn.dataset.file);
    } else if (kind === 'zip') {
      btn.disabled = true;
      try {
        const files = [];
        for (let i = 0; i < state.seq.steps.length; i++) {
          flash(msg, `Rendering ${i + 1}/${state.seq.steps.length}…`);
          files.push({ name: stepFile(i), bytes: new Uint8Array(await (await stageBlob(seqPaneHtml(i))).arrayBuffer()) });
        }
        download(zipStore(files), 'booru-steps.zip');
        flash(msg, 'Saved');
      } finally {
        btn.disabled = false;
      }
    } else if (kind === 'stack') {
      flash(msg, 'Rendering…');
      await saveImage(stackHtml(), 'booru-strip.jpg');
    } else if (kind === 'link') {
      writeHash();
      await navigator.clipboard.writeText(location.href);
      flash(msg, 'Link copied');
    }
  } catch (err) {
    console.error(err);
    flash(msg, `Failed: ${err.message}`, true);
  }
}

// ---------- events ----------

document.addEventListener('input', (e) => {
  const el = e.target.closest('[data-path]');
  if (!el) return;
  let value = el.type === 'checkbox' ? el.checked : el.value;
  if (el.type === 'number' || 'num' in el.dataset) value = Number(value);
  if (/^dd\.cats\.\d+\.name$/.test(el.dataset.path)) {
    value = catName(value);
    // A renamed booru category keeps its colour instead of falling back to general's.
    const cat = state.dd.cats[Number(el.dataset.path.split('.')[2])];
    if (!cat.color) cat.color = catColor(cat);
  }
  setPath(el.dataset.path, value);
  if (el.matches('textarea.q')) {
    autosize(el);
    refreshInherit();
  }
  save();
  renderPreview();
});

// Renaming a category (on commit) carries the suggestions that used the old name along,
// and refreshes the editor so the reset button and colours stay current.
document.addEventListener('change', (e) => {
  const el = e.target.closest('[data-path^="dd.cats."]');
  if (!el) return;
  if (el.dataset.orig !== undefined) {
    const from = el.dataset.orig.toLowerCase();
    const to = catName(el.value);
    renameCatInItems(from, to);
  }
  save();
  renderAll();
});

// Step queries are one logical line; Enter finishes editing instead of adding a newline.
document.addEventListener('keydown', (e) => {
  if (e.key === 'Enter' && e.target.matches('textarea.q')) {
    e.preventDefault();
    e.target.blur();
  }
});

window.addEventListener('resize', () => {
  fitPreview();
  autosizeAll();
});

document.addEventListener('click', (e) => {
  const btn = e.target.closest('button');
  if (!btn) {
    if (!e.target.closest('#preview')) return; // e.g. the synthetic click on a download link
    // Tapping a panel selects it, revealing its download/copy tools on touch screens.
    const shot = e.target.closest('#preview .shot');
    for (const el of document.querySelectorAll('#preview .shot.sel')) if (el !== shot) el.classList.remove('sel');
    if (shot) shot.classList.toggle('sel');
    return;
  }
  if (btn.dataset.view) {
    setView(btn.dataset.view);
    return;
  }
  if (btn.dataset.mode) {
    state.mode = btn.dataset.mode;
  } else if (btn.dataset.act) {
    seqAction(btn.dataset.act, Number(btn.dataset.i), btn.dataset.tag);
  } else if (btn.dataset.export) {
    handleExport(btn);
    return;
  } else if (btn.id === 'reset') {
    if (!confirm('Replace everything with the sample data?')) return;
    state = structuredClone(DEFAULTS);
  } else {
    return;
  }
  save();
  renderAll();
});

// A pasted or edited link in the same tab restores its state.
window.addEventListener('hashchange', () => {
  if (location.hash === lastHash) return;
  const fromUrl = readHash();
  if (!fromUrl) return;
  state = normalize(fromUrl);
  lastHash = location.hash;
  try { localStorage.setItem(STORE_KEY, JSON.stringify(state)); } catch { /* ignore */ }
  renderAll();
});

renderAll();
setView(document.body.dataset.view);
