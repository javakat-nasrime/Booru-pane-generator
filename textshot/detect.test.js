'use strict';
const test = require('node:test');
const assert = require('node:assert');
const { detectKind } = require('./detect.js');

const CASES = [
  ['plain','Hello there.\nHow are you?'],
  ['plain','Dear Sam,\n\nThe price is 5 * 3 = 15 and 2 * 4 = 8. See file_name_here.\n\nThanks'],
  ['plain','Ticket #42 is done; see https://a.b/c_d_e'],
  ['plain','I paid $5 (really).\nThen:\nwe left;\nand slept.'],
  ['plain','- one thing only'],
  ['plain','Milk = 2\nEggs are out.\nBuy bread and some butter.\nCall mum'],
  ['markdown','# Title\ntext'],
  ['markdown','- a\n- b'],
  ['markdown','This is **bold**'],
  ['markdown','| a | b |\n|---|---|\n| 1 | 2 |'],
  ['markdown','see [x](https://a.b)'],
  ['markdown','Use `npm i` now'],
  ['markdown','Intro\n\n```py\nx = 1\ny = 2\n```'],
  ['markdown','Title\n=====\nhello'],
  ['markdown','> quoted'],
  ['markdown','1. a\n2. b'],
  ['code','# load it\nimport os\n# comment\ndef f(x):\n    return x\n'],
  ['code','{"a": [1,2]}'],
  ['code','#!/bin/sh\n# hi\necho hi'],
  ['code','const a = 1;\nfunction b() {\n  return a;\n}'],
  ['code','SELECT *\nFROM t\nWHERE a = 1'],
  ['code','<div class="a">\n  <p>hi</p>\n</div>'],
  ['code','# setup\nnpm install\nnpm run build'],
];

for (const [kind, text] of CASES) {
  test(`${kind}: ${JSON.stringify(text.slice(0, 40))}`, () => assert.equal(detectKind(text).kind, kind));
}
