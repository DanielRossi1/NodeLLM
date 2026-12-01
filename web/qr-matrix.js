// QR matrix: function patterns, codeword placement, masking and format/version information (ISO/IEC 18004).
import { ALIGN, MASKS, chooseVersion, encodeData, formatBits, interleave, versionBits } from './qr-code.js';

/** Encodes text (UTF-8) into {size, dark(row, column)}; the mask is the lowest-penalty one unless given. */
export function qr(text, forcedMask = null) {
  const bytes = [...new TextEncoder().encode(text)], version = chooseVersion(bytes.length);
  const size = 17 + 4 * version, modules = grid(size), fixed = grid(size);
  const set = (row, column, dark) => { modules[row][column] = dark; fixed[row][column] = true; };
  functionPatterns(version, size, set);
  place(interleave(encodeData(bytes, version), version), size, modules, fixed);
  const candidates = forcedMask === null ? MASKS.map((_, mask) => mask) : [forcedMask];
  let best = null;
  for (const mask of candidates) {
    const trial = modules.map((row, r) => row.map((dark, c) => fixed[r][c] ? dark : dark !== MASKS[mask](r, c)));
    format(trial, size, mask);
    const score = penalty(trial, size);
    if (!best || score < best.score) best = { mask, score, modules: trial };
  }
  return { version, size, mask: best.mask, dark: (row, column) => best.modules[row][column] };
}

const grid = size => Array.from({ length: size }, () => new Array(size).fill(false));

function functionPatterns(version, size, set) {
  for (let i = 0; i < size; i++) { set(6, i, i % 2 === 0); set(i, 6, i % 2 === 0); }            // timing
  for (const [r0, c0] of [[0, 0], [0, size - 7], [size - 7, 0]])                               // finders + separators
    for (let r = -1; r <= 7; r++) for (let c = -1; c <= 7; c++) {
      const row = r0 + r, column = c0 + c;
      if (row < 0 || column < 0 || row >= size || column >= size) continue;
      const ring = Math.max(Math.abs(r - 3), Math.abs(c - 3));
      set(row, column, r >= 0 && r <= 6 && c >= 0 && c <= 6 && ring !== 2);
    }
  const centers = ALIGN[version], last = centers.length - 1;
  centers.forEach((r, i) => centers.forEach((c, j) => {
    if ((i === 0 && j === 0) || (i === 0 && j === last) || (i === last && j === 0)) return;   // under a finder
    for (let dr = -2; dr <= 2; dr++) for (let dc = -2; dc <= 2; dc++) set(r + dr, c + dc, Math.max(Math.abs(dr), Math.abs(dc)) !== 1);
  }));
  format(null, size, 0, set);                                                                  // reserve format areas
  if (version >= 7) {
    const bits = versionBits(version);
    for (let i = 0; i < 18; i++) {
      const dark = ((bits >>> i) & 1) === 1, a = size - 11 + (i % 3), b = Math.floor(i / 3);
      set(b, a, dark); set(a, b, dark);
    }
  }
}

/** Writes the two copies of the format bits and the dark module; with `set` it only reserves the area. */
function format(modules, size, mask, set = (row, column, dark) => { modules[row][column] = dark; }) {
  const bits = formatBits(mask), bit = i => ((bits >>> i) & 1) === 1;
  for (let i = 0; i <= 5; i++) set(i, 8, bit(i));
  set(7, 8, bit(6)); set(8, 8, bit(7)); set(8, 7, bit(8));
  for (let i = 9; i < 15; i++) set(8, 14 - i, bit(i));
  for (let i = 0; i < 8; i++) set(8, size - 1 - i, bit(i));
  for (let i = 8; i < 15; i++) set(size - 15 + i, 8, bit(i));
  set(size - 8, 8, true);                                                                      // dark module
}

/** Zigzag placement in column pairs from the bottom right, skipping the vertical timing column; MSB first. */
function place(codewords, size, modules, fixed) {
  let index = 0;
  for (let right = size - 1; right >= 1; right -= 2) {
    if (right === 6) right = 5;
    const upward = ((right + 1) & 2) === 0;
    for (let step = 0; step < size; step++) for (let j = 0; j < 2; j++) {
      const column = right - j, row = upward ? size - 1 - step : step;
      if (fixed[row][column] || index >= codewords.length * 8) continue;
      modules[row][column] = ((codewords[index >>> 3] >>> (7 - (index & 7))) & 1) === 1; index++;
    }
  }
}

/** Penalty rules N1-N4 of the specification: runs, 2x2 blocks, finder-like patterns, dark balance. */
export function penalty(modules, size) {
  let score = 0, dark = 0;
  const lines = [...modules, ...modules[0].map((_, c) => modules.map(row => row[c]))];
  for (const line of lines) {
    let run = 1;
    for (let i = 1; i <= size; i++) {
      if (i < size && line[i] === line[i - 1]) { run++; continue; }
      if (run >= 5) score += 3 + run - 5; run = 1;
    }
    const text = line.map(d => d ? '1' : '0').join('');
    for (const pattern of ['00001011101', '10111010000']) for (let at = text.indexOf(pattern); at >= 0; at = text.indexOf(pattern, at + 1)) score += 40;
  }
  for (let r = 0; r < size - 1; r++) for (let c = 0; c < size - 1; c++) {
    const v = modules[r][c];
    if (v === modules[r][c + 1] && v === modules[r + 1][c] && v === modules[r + 1][c + 1]) score += 3;
  }
  modules.forEach(row => row.forEach(d => { if (d) dark++; }));
  return score + 10 * Math.floor(Math.abs(dark * 100 / (size * size) - 50) / 5);
}
