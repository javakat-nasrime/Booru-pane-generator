'use strict';

// Decides whether text is Markdown, code or plain text.
// Returns { kind: 'markdown' | 'code' | 'plain', signs: string[], lang?: string }.
// Code is checked first: "# comment" in Python or shell looks like a Markdown heading.

const MARKDOWN_SIGNS = [
  // [name shown to the user, pattern, points for one match, points for two or more]
  ['a code block', /^ {0,3}(`{3,}|~{3,})[^\n`]*\n[\s\S]*?^ {0,3}\1/gm, 4, 4],
  ['a table', /^.*\|.*\n[ \t]*\|?[ \t]*:?-{2,}:?[ \t]*(\|[ \t]*:?-{2,}:?[ \t]*)*\|?[ \t]*$/gm, 4, 4],
  ['a task list', /^[ \t]*[-*+] \[[ xX]\] \S/gm, 3, 3],
  ['an image', /!\[[^\]\n]*\]\([^)\s]+[^)\n]*\)/g, 3, 3],
  ['a link', /(?<!!)\[[^\]\n]+\]\((?:https?:|mailto:|[/#.])[^)\n]*\)/g, 3, 3],
  ['a heading', /^ {0,3}#{1,6}[ \t]+\S.*$|^\S.*\n(?:={3,}|-{3,})[ \t]*$/gm, 2, 3],
  ['bold text', /(\*\*|__)(?=\S)[^\n]*?\S\1/g, 2, 3],
  ['a list', /^[ \t]*(?:[-*+]|\d{1,3}[.)])[ \t]+\S/gm, 0, 2],
  ['a quote', /^ {0,3}>[ \t]?\S/gm, 2, 2],
  ['inline code', /(?<!`)`[^`\n]+`(?!`)/g, 2, 2],
  ['struck-out text', /~~\S[^\n]*?~~/g, 2, 2],
  ['italic text', /(?<![*\w])\*(?=[^\s*])[^*\n]*[^\s*]\*(?![*\w])/g, 1, 2],
  ['a divider', /^ {0,3}(?:-{3,}|\*{3,}|_{3,})[ \t]*$/gm, 1, 1],
];

const CODE_LINE = new RegExp([
  /[;{}]\s*$/, /^\s*[}\])]+[;,]?\s*$/, /^\s*(\/\/|\/\*|\*\/|#!|#include\b|#define\b|<!--|<\/?[a-z][\w-]*[\s>/])/,
  /^\s*(const|let|var|function|class|import|from|export|return|def|async|await|package|using|namespace|public|private|static|func|fn|struct|impl|enum|interface|type)\b.*[=({:;"'<]/,
  /^\s*import\s+[\w.]+\s*$/, /^\s*from\s+[\w.]+\s+import\s/, /^\s*return\s+[\w.([{"'-]+\s*$/,
  /^\s*(if|elif|for|while|with|try|except|else|finally)\b.*:\s*$/, /^\s*@\w+(\(.*\))?\s*$/,
  /^\s*[\w.[\]$]+\s*(=|\+=|-=|:=)\s*\S/, /^\s*[\w.$]+\([^)]*\)\s*$/,
  /^\s*(SELECT|INSERT INTO|UPDATE|DELETE FROM|CREATE TABLE|FROM|WHERE|(LEFT |INNER )?JOIN|GROUP BY|ORDER BY)\b/,
  /^\s*(\$ |sudo |npm |npx |pip |git |docker |cd |echo |curl |apt(-get)? )\S/, /^\s*(fi|done|esac|then|do)\s*$/,
].map((r) => r.source).join('|'));

function looksLikeCode(text) {
  if (/^\s*[[{]/.test(text)) {
    try {
      if (typeof JSON.parse(text) === 'object') return true;
    } catch { /* not JSON */ }
  }
  if (/^#!\//.test(text) || /^\s*<(!doctype|html|\?xml)\b/i.test(text)) return true;
  // Comment lines count neither for nor against.
  const lines = text.split('\n').filter((l) => l.trim() && !/^\s*(#(?!!|include|define)|--\s)/.test(l));
  const hits = lines.filter((l) => CODE_LINE.test(l)).length;
  return hits >= 2 && hits / lines.length >= 0.5;
}

function detectKind(text) {
  const fenced = /^ {0,3}(`{3,}|~{3,})[^\n`]*\n[\s\S]*?^ {0,3}\1/m.test(text);
  if (!fenced && looksLikeCode(text)) return { kind: 'code', signs: [] };
  let score = 0;
  const signs = [];
  for (const [name, re, one, many] of MARKDOWN_SIGNS) {
    const n = (text.match(re) || []).length;
    const points = n === 0 ? 0 : n === 1 ? one : many;
    if (points) signs.push(name);
    score += points;
  }
  return score >= 2 ? { kind: 'markdown', signs } : { kind: 'plain', signs: [] };
}

if (typeof module !== 'undefined') module.exports = { detectKind };
