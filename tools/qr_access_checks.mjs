// Reviewed QR contract regressions. Independent frozen matrices are checked below.
// Synthetic keys only; never contact the node or a third party.
import { readFileSync } from 'node:fs';
import { createHash } from 'node:crypto';
import { bind as bindAdmin } from '../web/admin-state.js';
import { remainder, formatBits, versionBits, chooseVersion, encodeData, interleave } from '../web/qr-code.js';
import { qr } from '../web/qr-matrix.js';
import { takeHandoffKey } from '../web/key-handoff.js';
const expected = JSON.parse(readFileSync(new URL('../test-fixtures/qr-contract.json', import.meta.url)));
const failures = [], expect = (name, actual, wanted) => { if (JSON.stringify(actual) !== JSON.stringify(wanted)) failures.push(`${name}: ${JSON.stringify(actual)} != ${JSON.stringify(wanted)}`); };
for (const c of expected.reedSolomon) expect(`RS ${c.case}`, remainder(c.data, c.degree), c.ecc);
expected.formatBitsLevelM.forEach((bits, mask) => expect(`format M mask ${mask}`, formatBits(mask).toString(2).padStart(15, '0'), bits));
for (const [version, bits] of Object.entries(expected.versionBits)) expect(`version ${version}`, versionBits(Number(version)).toString(2).padStart(18, '0'), bits);
expected.byteCapacityLevelM.forEach((capacity, i) => {
  expect(`capacity v${i + 1} fits`, chooseVersion(capacity) <= i + 1, true);
  if (i < 9) expect(`capacity v${i + 1} +1 needs more`, chooseVersion(capacity + 1), i + 2);
});
let tooLong = false; try { chooseVersion(214); } catch { tooLong = true; } expect('214 bytes refused', tooLong, true);
for (const p of expected.payloads) {
  const code = qr(p.text), n = code.size, finder = (r0, c0) => [0, 6].every(k => code.dark(r0 + k, c0 + 3) && code.dark(r0 + 3, c0 + k)) && code.dark(r0 + 3, c0 + 3) && !code.dark(r0 + 1, c0 + 1);
  expect(`version ${p.text.length} bytes`, code.version, p.version);
  expect('finders', [finder(0, 0), finder(0, n - 7), finder(n - 7, 0)], [true, true, true]);
  expect('timing', Array.from({ length: n - 16 }, (_, i) => code.dark(6, 8 + i) === ((8 + i) % 2 === 0)).every(Boolean), true);
  expect('dark module', code.dark(n - 8, 8), true);
  const bits = formatBits(code.mask), first = [0, 1, 2, 3, 4, 5].map(i => code.dark(i, 8)), wanted = [0, 1, 2, 3, 4, 5].map(i => ((bits >>> i) & 1) === 1);
  expect('format copy 1', first, wanted);
  expect('interleave length', interleave(encodeData([...new TextEncoder().encode(p.text)], code.version), code.version).length, [0, 26, 44, 70, 100, 134, 172, 196, 242, 292, 346][code.version]);
}
for (const h of expected.handoff) {
  let replaced = 0, stateCalls = 0;
  const location = { hash: h.hash, pathname: '/', search: '', replace: () => { replaced++; if (h.replaceThrows) throw new Error('SecurityError'); } };
  const history = { replaceState: () => { stateCalls++; if (h.history === 'throws') throw new Error('SecurityError'); } };
  const result = takeHandoffKey(location, history);
  expect(`handoff ${h.hash.slice(0, 24)} ${h.history}`, [result.key, result.cleared, replaced], [h.key, h.cleared, h.replaceCalls]);
  if (h.untouched) expect(`handoff untouched ${h.hash}`, stateCalls, 0);
}
const matrices = JSON.parse(readFileSync(new URL('../test-fixtures/qr-matrices.json', import.meta.url)));
for (const test of matrices.cases) for (let mask = 0; mask < 8; mask++) {
  const code = qr(test.text, mask), bits = Array.from({ length: code.size }, (_, r) => Array.from({ length: code.size }, (_, c) => code.dark(r, c) ? '1' : '0').join('')).join('');
  expect('independent matrix', createHash('sha256').update(bits).digest('hex'), test.maskSha256[mask]);
  expect('independent version', code.version, test.version);
}
globalThis.document = { getElementById() { throw Error('Browser client must not bind master controls'); } };
expect('browser admin remains inert', typeof bindAdmin('clients'), 'function');
console.log(failures.length ? failures.join('\n') : 'QR contract, 208 independent matrices and browser master exclusion passed');
process.exit(failures.length ? 1 : 0);
