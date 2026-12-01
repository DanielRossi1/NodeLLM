import assert from 'node:assert/strict';
import { readFileSync, readdirSync } from 'node:fs';
import path from 'node:path';

// Static markup check for web/ templates. No DOM library is vendored, so this tokenizes tags:
// it reports a <dialog> inside a hidden or display:none container, a <dialog> inside a <form>,
// and any <form> nested in another <form> (the HTML parser silently drops the inner form).
// Hidden state set only by script at runtime is covered by web/dialog-open.js, not here.
const VOID = new Set(['area', 'base', 'br', 'col', 'embed', 'hr', 'img', 'input', 'link', 'meta', 'param', 'source', 'track', 'wbr']);
const TAG = /<(\/?)([a-zA-Z][a-zA-Z0-9-]*)([^>]*)>/g;
const hiddenAttribute = attributes => /(^|\s)hidden(\s|=|$)/.test(attributes) || /display\s*:\s*none/.test(attributes);

export function placementProblems(markup, label) {
  const problems = [], stack = [];
  for (const match of markup.matchAll(TAG)) {
    const [whole, closing, rawName, attributes] = match;
    const name = rawName.toLowerCase();
    const where = `${label}:${markup.slice(0, match.index).split('\n').length}`;
    if (closing) {
      const index = stack.map(entry => entry.name).lastIndexOf(name);
      if (index >= 0) stack.length = index;
      continue;
    }
    if (VOID.has(name) || whole.endsWith('/>')) continue;
    if (name === 'form' && stack.some(entry => entry.name === 'form')) problems.push(`${where}: <form> nested inside another <form>`);
    if (name === 'dialog') {
      if (stack.some(entry => entry.name === 'form')) problems.push(`${where}: <dialog> inside a <form>`);
      if (stack.some(entry => entry.hidden)) problems.push(`${where}: <dialog> inside a hidden container`);
    }
    stack.push({ name, hidden: hiddenAttribute(attributes) });
  }
  return problems;
}

// Fixtures: each bad case must fail and each good case must pass. A failing fixture here means the checker itself is broken.
assert.equal(placementProblems('<section hidden><dialog id="d"></dialog></section>', 'f').length, 1);
assert.equal(placementProblems('<div style="display: none"><dialog></dialog></div>', 'f').length, 1);
assert.equal(placementProblems('<form><dialog><form method="dialog"></form></dialog></form>', 'f').length, 2);
assert.equal(placementProblems('<form><input><button>x</button></form><dialog><form method="dialog"></form></dialog>', 'f').length, 0);
assert.equal(placementProblems('<section hidden><p>x</p></section><dialog></dialog>', 'f').length, 0, 'a closed hidden sibling does not hide the dialog');
assert.equal(placementProblems('<div><dialog></dialog></div><form><p>x</p></form>', 'f').length, 0);

const webDirectory = path.resolve(import.meta.dirname, '../web');
const scanned = readdirSync(webDirectory).filter(name => /\.(js|html)$/.test(name));
const problems = scanned.flatMap(name => placementProblems(readFileSync(path.join(webDirectory, name), 'utf8'), `web/${name}`));
assert.deepEqual(problems, [], 'Dialogs and forms must be placed so the browser renders them');

// Every modal goes through openDialog, which moves a dialog that cannot be rendered to <body> first.
const bareModal = scanned.filter(name => name !== 'dialog-open.js')
  .filter(name => /\.showModal\(/.test(readFileSync(path.join(webDirectory, name), 'utf8')));
assert.deepEqual(bareModal, [], 'Call openDialog(dialog) from web/dialog-open.js instead of showModal()');
console.log(`Dialog placement checks passed: ${scanned.length} web files, no hidden or nested dialogs or forms.`);
