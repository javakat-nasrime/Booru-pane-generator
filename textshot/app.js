'use strict';

const STORE_KEY = 'textshot:v1';
const SAMPLE = `# Cold brew without the gear

You need a jar, a sieve and **twelve hours**. Grind the beans about as coarse as sea salt; anything finer turns the jar to mud.

1. Stir 100 g of coffee into 800 ml of cold water.
2. Cover it and leave it on the counter overnight.
3. Strain twice, the second time through a paper filter.

| Drink | Concentrate | Add |
|:--|--:|:--|
| Iced black | 100 ml | 100 ml water |
| With milk | 80 ml | 120 ml milk |

> Bitter? Steep it for less time before you change the beans.

- [x] Buy filters
- [ ] Label the jar with the date
`;
const DEFAULTS = {
  text: SAMPLE, kind: 'auto', preset: 'clean', width: 720, size: 18, margin: 48, shape: 'fit',
  backdrop: true, color: '', format: 'png', scale: '2', breaks: true, smart: true, title: true,
};
const MIN_FIT_SIZE = 10;
const MINI_WIDTH = 380; // layout width of a style thumbnail before scaling

const $ = (sel) => document.querySelector(sel);
const esc = (s) => String(s).replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
const opts = $('#opts');
const presetOf = (id) => PRESETS.find((p) => p.id === id) || PRESETS[0];

// ---------- state ----------

function load() {
  const s = { ...DEFAULTS };
  try {
    const saved = JSON.parse(localStorage.getItem(STORE_KEY)) || {};
    for (const k of Object.keys(DEFAULTS)) if (typeof saved[k] === typeof DEFAULTS[k]) s[k] = saved[k];
  } catch { /* first visit, or storage is blocked */ }
  return s;
}
function save() {
  try { localStorage.setItem(STORE_KEY, JSON.stringify(state)); } catch { /* full or blocked */ }
}
const state = load();

// ---------- text to HTML ----------

const ALLOWED = {
  ALLOWED_TAGS: ['h1', 'h2', 'h3', 'h4', 'h5', 'h6', 'p', 'br', 'hr', 'ul', 'ol', 'li', 'blockquote', 'pre', 'code', 'kbd', 'a', 'strong', 'b', 'em', 'i',
    'u', 's', 'del', 'ins', 'mark', 'sub', 'sup', 'small', 'span', 'div', 'table', 'thead', 'tbody', 'tr', 'th', 'td', 'img', 'details', 'summary'],
  ALLOWED_ATTR: ['href', 'src', 'alt', 'align', 'start', 'class', 'colspan', 'rowspan', 'width', 'height', 'open'],
  RETURN_DOM_FRAGMENT: true,
};
// Hold image addresses back; loadImages fetches them so that they can be embedded.
DOMPurify.addHook('afterSanitizeAttributes', (node) => {
  if (node.nodeName !== 'IMG') return;
  node.dataset.src = node.getAttribute('src') || '';
  node.removeAttribute('src');
});

function highlight(code, lang) {
  if (lang && hljs.getLanguage(lang)) return hljs.highlight(code, { language: lang, ignoreIllegals: true }).value;
  return esc(code);
}

const RENDERER = {
  code: ({ text, lang }) => `<pre><code>${highlight(text, (lang || '').trim().split(/\s+/)[0])}</code></pre>\n`,
  checkbox: ({ checked }) => `<span class="box${checked ? ' on' : ''}"></span>`,
};

const linkify = (text) => esc(text).replace(/\bhttps?:\/\/[^\s<]*[^\s<.,:;!?)'"\]]/g, (u) => `<a href="${u}">${u}</a>`);

function plainHtml(text) {
  const blocks = text.replace(/^\n+|\s+$/g, '').split(/\n[ \t]*\n+/);
  let title = '';
  const first = blocks[0].trim();
  if (state.title && blocks.length > 1 && !first.includes('\n') && first.length <= 80 && !/[.,;:]$/.test(first)) {
    title = `<h1>${linkify(first)}</h1>`;
    blocks.shift();
  }
  return title + blocks.map((b) => `<p>${linkify(state.breaks ? b : b.replace(/\s*\n\s*/g, ' '))}</p>`).join('');
}

// Curly quotes, dashes and ellipses, outside code.
function smarten(root) {
  const walker = document.createTreeWalker(root, NodeFilter.SHOW_TEXT);
  let prev = '';
  let block = null;
  for (let node = walker.nextNode(); node; node = walker.nextNode()) {
    const parent = node.parentElement;
    const own = parent?.closest('p,li,h1,h2,h3,h4,h5,h6,td,th,blockquote,div,pre') || null;
    if (own !== block) { prev = ''; block = own; }
    if (!parent?.closest('pre,code,kbd')) {
      const text = node.data.replace(/(^|\s)--(?=\s|$)/g, '$1\u2014').replace(/(?<!\.)\.{3}(?!\.)/g, '\u2026');
      node.data = text.replace(/["']/g, (q, at) => {
        const before = at ? text[at - 1] : prev;
        const opens = !before || /[\s([{\u2014\u2013/"']/.test(before);
        if (q === '"') return opens ? '\u201c' : '\u201d';
        return opens && !/^\d\ds?\b/.test(text.slice(at + 1)) ? '\u2018' : '\u2019';
      });
    }
    prev = node.data.slice(-1) || prev;
  }
}

// Chat and AI output often uses a line of bold text as a heading. Style it as one.
function promoteBoldLines(body) {
  for (const p of body.querySelectorAll(':scope > p')) {
    const only = p.childNodes.length === 1 && p.firstChild;
    if (!only || only.nodeName !== 'STRONG' || only.textContent.length > 80) continue;
    const h = document.createElement(p === body.firstElementChild && !body.querySelector('h1') ? 'h1' : 'h2');
    h.append(...only.childNodes);
    p.replaceWith(h);
  }
}

function buildContent(text) {
  const found = state.kind === 'auto' ? detectKind(text) : { kind: state.kind, signs: [] };
  let html;
  if (found.kind === 'markdown') {
    const body = text.replace(/^---\n(?:[\w-]+:.*\n|[ \t]+.*\n|- .*\n)+---\n/, ''); // YAML front matter
    html = new marked.Marked({ gfm: true, breaks: state.breaks, renderer: RENDERER }).parse(body);
  } else if (found.kind === 'code') {
    const code = text.replace(/^\n+|\s+$/g, '');
    const res = hljs.highlightAuto(code);
    found.lang = res.language && res.relevance > 4 ? hljs.getLanguage(res.language).name : '';
    html = `<pre><code>${found.lang ? res.value : esc(code)}</code></pre>`;
  } else {
    html = plainHtml(text);
  }
  const body = document.createElement('div');
  body.className = `body ${found.kind}`;
  body.append(DOMPurify.sanitize(html, ALLOWED));
  if (found.kind === 'markdown') promoteBoldLines(body);
  if (state.smart && found.kind !== 'code') smarten(body);
  return { body, found };
}

// ---------- images ----------

const imageCache = new Map(); // address -> Promise<data URL, or '' when it cannot be read>

function imageData(src) {
  if (!imageCache.has(src)) {
    imageCache.set(src, (async () => {
      if (src.startsWith('data:image/')) return src;
      const res = await fetch(src, { referrerPolicy: 'no-referrer', credentials: 'omit' });
      const blob = await res.blob();
      if (!res.ok || !blob.type.startsWith('image/')) return '';
      return new Promise((resolve, reject) => {
        const r = new FileReader();
        r.onload = () => resolve(r.result);
        r.onerror = reject;
        r.readAsDataURL(blob);
      });
    })().catch(() => ''));
  }
  return imageCache.get(src);
}

async function loadImages(body) {
  await Promise.all([...body.querySelectorAll('img')].map(async (img) => {
    const data = await imageData(img.dataset.src);
    delete img.dataset.src;
    if (data) {
      img.src = data;
      if (await img.decode().then(() => true, () => false)) return;
    }
    const box = document.createElement('span');
    box.className = 'noimg';
    box.textContent = `Image not available${img.alt ? `: ${img.alt}` : ''}`;
    img.replaceWith(box);
  }));
}

// ---------- fonts ----------

const fontJobs = new Map();

function loadFont(key) {
  if (!fontJobs.has(key)) {
    fontJobs.set(key, new Promise((resolve) => {
      const s = document.createElement('script');
      s.src = `textshot/fonts/${key}.js`;
      s.onload = () => {
        const style = document.createElement('style');
        style.textContent = TEXTSHOT_FONTS[key];
        document.head.append(style);
        Promise.all([...style.sheet.cssRules].map((r) => document.fonts.load(
          `${r.style.fontStyle} ${r.style.fontWeight.split(' ')[0]} 16px ${r.style.fontFamily}`))).then(resolve, resolve);
      };
      s.onerror = () => { fontJobs.delete(key); resolve(); }; // the design's fallback fonts apply
      document.head.append(s);
    }));
  }
  return fontJobs.get(key);
}
const loadFonts = (preset) => Promise.all(preset.fonts.map(loadFont));

// ---------- the image ----------

function shotNode(preset, body, { width, size, margin, backdrop = true, color = '' }) {
  const shot = document.createElement('div');
  shot.className = `shot${backdrop ? '' : ' bare'}`;
  shot.style.setProperty('--w', `${width}px`);
  shot.style.setProperty('--m', backdrop ? `${margin}px` : '0px');
  shot.style.setProperty('--back', backdrop ? color || preset.back : 'transparent');
  setSize(shot, size);
  const card = document.createElement('div');
  card.className = 'card';
  card.append(body);
  shot.append(card);
  return shot;
}

function setSize(shot, size) {
  shot.style.setProperty('--fs', `${size}px`);
  shot.style.setProperty('--lh', `${Math.round(size * 1.75)}px`); // whole pixels keep ruled lines sharp
}

function mount(host, preset, shot) {
  const root = host.shadowRoot || host.attachShadow({ mode: 'open' });
  const style = document.createElement('style');
  style.textContent = SHOT_CSS + preset.css;
  root.replaceChildren(style, shot);
}

// With a fixed shape, shrink the text until it fits. Returns a note for the user.
function fitShape(shot) {
  if (state.shape === 'fit') return '';
  const height = Math.round(state.width * Number(state.shape));
  const fits = (size) => { setSize(shot, size); return shot.offsetHeight <= height; };
  let note = '';
  if (!fits(state.size)) {
    let lo = MIN_FIT_SIZE;
    let hi = state.size;
    if (fits(lo)) {
      while (hi - lo > 0.5) {
        const mid = (lo + hi) / 2;
        if (fits(mid)) lo = mid; else hi = mid;
      }
      setSize(shot, lo);
      note = `Text reduced to ${Math.round(lo)} px to fit the shape`;
    } else {
      note = 'The text is too long for this shape, so the image is taller';
    }
  }
  shot.style.setProperty('--h', `${height}px`);
  return note;
}

let current = null; // { shot, preset }
let renderId = 0;

async function render() {
  const id = ++renderId;
  const preset = presetOf(state.preset);
  const text = state.text.replace(/\r\n?/g, '\n').replace(/[\u0000-\u0008\u000b\u000c\u000e-\u001f\ufffe\uffff]/g, '');
  const empty = !text.trim();
  const { body, found } = buildContent(empty ? 'Your text appears here' : text);
  syncControls(empty, found);
  const mini = miniContent(body);
  await Promise.all([loadFonts(preset), loadImages(body)]);
  if (id !== renderId) return;
  const shot = shotNode(preset, body, state);
  mount($('#preview'), preset, shot);
  // On a phone the preview is hidden while editing; "measure" gives it a layout for a moment.
  const view = document.body.dataset.view;
  document.body.dataset.view = 'measure';
  const note = fitShape(shot);
  // Whole-pixel height: a fractional one leaves a half-transparent last row in the export.
  shot.style.setProperty('--h', `${Math.ceil(parseFloat(getComputedStyle(shot).height))}px`);
  current = { shot, preset, empty, width: shot.offsetWidth, height: shot.offsetHeight, note };
  document.body.dataset.view = view;
  $('#frame').classList.toggle('clear', !state.backdrop);
  showDims();
  fitPreview();
  renderMinis(mini);
}

function showDims() {
  const { width, height, note } = current;
  const scale = safeScale(width, height);
  const parts = [`${Math.round(width * scale)} × ${Math.round(height * scale)} px`];
  if (scale < Number(state.scale)) parts.push('Resolution lowered: the image is at the browser\u2019s size limit');
  if (note) parts.push(note);
  $('#dims').textContent = parts.join('. ');
}

function fitPreview() {
  if (!current) return;
  const stage = $('#stage');
  if (!stage.clientWidth) return;
  const cs = getComputedStyle(stage);
  const room = stage.clientWidth - parseFloat(cs.paddingLeft) - parseFloat(cs.paddingRight);
  const k = Math.min(1, room / current.width);
  $('#preview').style.transform = `scale(${k})`;
  $('#preview').style.width = `${current.width}px`;
  $('#frame').style.width = `${current.width * k}px`;
  $('#frame').style.height = `${current.height * k}px`;
}

// ---------- preset picker: each thumbnail shows the start of the user's own text ----------

function miniContent(body) {
  const copy = document.createElement('div');
  copy.className = body.className;
  for (const el of [...body.children].slice(0, 3)) {
    const c = el.cloneNode(true);
    if (c.textContent.length > 600) c.textContent = c.textContent.slice(0, 600);
    c.querySelectorAll('img').forEach((i) => i.remove());
    copy.append(c);
  }
  return copy;
}

function renderMinis(body) {
  for (const btn of $('#presets').children) {
    const preset = presetOf(btn.dataset.preset);
    const host = btn.querySelector('.mini > span');
    mount(host, preset, shotNode(preset, body.cloneNode(true), { width: MINI_WIDTH, size: 18, margin: 18 }));
  }
  fitMinis();
}

function fitMinis() {
  for (const el of document.querySelectorAll('.mini')) el.firstElementChild.style.transform = `scale(${el.clientWidth / MINI_WIDTH})`;
}

$('#presets').innerHTML = PRESETS.map((p) => `<button type="button" class="preset" data-preset="${p.id}">
  <span class="mini" aria-hidden="true"><span></span></span><span class="name">${p.name}</span></button>`).join('');

// ---------- controls ----------

const KIND_NAMES = { markdown: 'Markdown', plain: 'plain text', code: 'code' };

function listWords(words) {
  return words.length < 2 ? words.join('') : `${words.slice(0, -1).join(', ')} and ${words.at(-1)}`;
}

function syncControls(empty, found) {
  for (const b of $('#kind').children) b.setAttribute('aria-pressed', b.dataset.kind === state.kind);
  for (const b of $('#presets').children) b.setAttribute('aria-pressed', b.dataset.preset === state.preset);
  let line = '';
  if (!empty && state.kind === 'auto') {
    line = `Detected ${found.kind === 'code' && found.lang ? `code (${found.lang})` : KIND_NAMES[found.kind]}`;
    if (found.signs.length) line += `: found ${listWords(found.signs.slice(0, 3))}`;
    line += '.';
  }
  $('#detected').textContent = line;
  for (const el of opts.elements) {
    if (!el.name) continue;
    if (el.type === 'checkbox') el.checked = state[el.name];
    else if (el.name === 'color') el.value = state.color || presetOf(state.preset).back;
    else el.value = state[el.name];
    if (el.type === 'range') el.nextElementSibling.textContent = `${state[el.name]} px`;
  }
  opts.elements.margin.disabled = opts.elements.color.disabled = !state.backdrop;
  $('#color-reset').hidden = !state.color || !state.backdrop;
  $('#title-opt').hidden = found.kind !== 'plain';
  opts.elements.breaks.closest('label').hidden = found.kind === 'code';
  opts.elements.smart.closest('label').hidden = found.kind === 'code';
  $('#copy').disabled = $('#download').disabled = empty;
}

function changed() { save(); render(); }
let typing = 0;
function setText(text) {
  state.text = text;
  clearTimeout(typing);
  typing = setTimeout(changed, 150);
}

$('#text').value = state.text;
$('#text').addEventListener('input', (e) => setText(e.target.value));
$('#text').addEventListener('dragover', (e) => {
  if (![...e.dataTransfer.types].includes('Files')) return;
  e.preventDefault();
  e.target.classList.add('drop');
});
$('#text').addEventListener('dragleave', (e) => e.target.classList.remove('drop'));
$('#text').addEventListener('drop', async (e) => {
  e.target.classList.remove('drop');
  const file = e.dataTransfer.files[0];
  if (!file) return;
  e.preventDefault();
  if (file.size > 1e6 || /^(image|audio|video)\/|pdf|zip/.test(file.type)) {
    say('Drop a text file smaller than 1 MB.', true);
    return;
  }
  const text = await file.text();
  $('#text').value = text;
  setText(text);
});

opts.addEventListener('submit', (e) => e.preventDefault());
opts.addEventListener('input', (e) => {
  const el = e.target;
  if (!el.name) return;
  state[el.name] = el.type === 'checkbox' ? el.checked : el.type === 'range' ? Number(el.value) : el.value;
  changed();
});
$('#color-reset').addEventListener('click', () => { state.color = ''; changed(); });
$('#kind').addEventListener('click', (e) => {
  if (e.target.dataset.kind) { state.kind = e.target.dataset.kind; changed(); }
});
$('#presets').addEventListener('click', (e) => {
  const btn = e.target.closest('.preset');
  if (btn) { state.preset = btn.dataset.preset; changed(); }
});

function setView(view) {
  document.body.dataset.view = view;
  for (const b of document.querySelectorAll('.views button')) b.setAttribute('aria-pressed', b.dataset.view === view);
  fitPreview();
  fitMinis();
}
document.querySelector('.views').addEventListener('click', (e) => { if (e.target.dataset.view) setView(e.target.dataset.view); });
addEventListener('resize', () => { fitPreview(); fitMinis(); });

let msgTimer = 0;
function say(text, bad = false) {
  $('#msg').textContent = text;
  $('#msg').classList.toggle('bad', bad);
  clearTimeout(msgTimer);
  msgTimer = setTimeout(() => { $('#msg').textContent = ''; }, bad ? 6000 : 2500);
}

// ---------- export ----------

const IS_WEBKIT = /AppleWebKit/.test(navigator.userAgent) && !/Chrome|Chromium|Edg|Android/.test(navigator.userAgent);

// Browsers cap canvas size (iOS much lower); past the cap the canvas comes out blank.
function safeScale(w, h) {
  const area = IS_WEBKIT ? 16e6 : 120e6;
  return Math.min(Number(state.scale) || 2, 16000 / Math.max(w, h), Math.sqrt(area / (w * h)));
}

async function makeBlob(type) {
  clearTimeout(typing);
  await render();
  const { shot, preset, width, height } = current;
  const scale = safeScale(width, height);
  const fonts = preset.fonts.map((f) => window.TEXTSHOT_FONTS?.[f] || '').join('');
  const markup = new XMLSerializer().serializeToString(shot);
  const css = (fonts + SHOT_CSS + preset.css).replace(/&/g, '&amp;').replace(/</g, '&lt;');
  const pxW = Math.round(width * scale);
  const pxH = Math.round(height * scale);
  const svg = `<svg xmlns="http://www.w3.org/2000/svg" width="${pxW}" height="${pxH}" viewBox="0 0 ${width} ${height}">`
    + `<foreignObject width="${width}" height="${height}"><div xmlns="http://www.w3.org/1999/xhtml"><style>${css}</style>${markup}</div></foreignObject></svg>`;
  const img = new Image();
  img.src = `data:image/svg+xml;charset=utf-8,${encodeURIComponent(svg)}`;
  await img.decode();
  // WebKit reports the image ready before its embedded fonts and pictures are.
  if (IS_WEBKIT) await new Promise((r) => setTimeout(r, 400));
  const canvas = document.createElement('canvas');
  canvas.width = pxW;
  canvas.height = pxH;
  const ctx = canvas.getContext('2d');
  if (type === 'image/jpeg') { ctx.fillStyle = '#fff'; ctx.fillRect(0, 0, pxW, pxH); }
  ctx.drawImage(img, 0, 0, pxW, pxH);
  const blob = await new Promise((resolve) => canvas.toBlob(resolve, type, 0.93));
  if (!blob) throw new Error('The browser returned no image');
  return blob;
}

function fileName() {
  const line = current.shot.querySelector('h1,h2,h3,p,li')?.textContent || '';
  const slug = line.toLowerCase().normalize('NFKD').replace(/[^\p{L}\p{N}]+/gu, '-').slice(0, 48).replace(/^-+|-+$/g, '');
  return `${slug || 'text'}.${state.format === 'jpeg' ? 'jpg' : 'png'}`;
}

async function deliver(blob, name) {
  const file = new File([blob], name, { type: blob.type });
  if (matchMedia('(pointer: coarse)').matches && navigator.canShare?.({ files: [file] })) {
    try {
      await navigator.share({ files: [file] });
      return 'Shared';
    } catch (err) {
      if (err.name === 'AbortError') return '';
    }
  }
  const a = document.createElement('a');
  a.href = URL.createObjectURL(blob);
  a.download = name;
  a.click();
  setTimeout(() => URL.revokeObjectURL(a.href), 10000);
  return 'Downloaded';
}

async function run(btn, job, failure) {
  btn.disabled = true;
  try {
    say(await job());
  } catch (err) {
    console.error(err);
    say(failure, true);
  } finally {
    btn.disabled = false;
  }
}
$('#download').addEventListener('click', (e) => run(e.currentTarget, async () => {
  const blob = await makeBlob(`image/${state.format}`);
  return deliver(blob, fileName());
}, 'Could not make the image. Try 1x resolution.'));
$('#copy').addEventListener('click', (e) => run(e.currentTarget, async () => {
  // Clipboards take PNG only. Safari needs the promise passed in during the click.
  await navigator.clipboard.write([new ClipboardItem({ 'image/png': makeBlob('image/png') })]);
  return 'Copied';
}, 'Could not copy the image. Use Download instead.'));

setView('edit');
render().then(() => Promise.all(PRESETS.map(loadFonts)));
