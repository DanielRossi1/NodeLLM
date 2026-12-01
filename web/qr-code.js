// QR Code encoder (ISO/IEC 18004), byte mode, error correction M, versions 1-10 (up to 213 bytes). No dependency:
// enough for a node address and a one-time key. Written from the specification, not copied from a library.

const TOTAL = [0, 26, 44, 70, 100, 134, 172, 196, 242, 292, 346];          // raw codewords per version
const EC_PER_BLOCK = [0, 10, 16, 26, 18, 24, 16, 18, 22, 22, 26];          // level M
const BLOCKS = [0, 1, 1, 1, 2, 2, 4, 4, 4, 5, 5];                          // level M
const ALIGN = [[], [], [6, 18], [6, 22], [6, 26], [6, 30], [6, 34], [6, 22, 38], [6, 24, 42], [6, 26, 46], [6, 28, 50]];
const MAX_VERSION = 10;

/** GF(256) multiplication with the QR polynomial x^8 + x^4 + x^3 + x^2 + 1. */
function multiply(x, y) {
  let z = 0;
  for (let i = 7; i >= 0; i--) { z = (z << 1) ^ ((z >>> 7) * 0x11d); z ^= ((y >>> i) & 1) * x; }
  return z & 0xff;
}

/** Reed-Solomon generator of the given degree, highest coefficient implicit, as in the specification. */
function divisor(degree) {
  const result = new Array(degree).fill(0); result[degree - 1] = 1; let root = 1;
  for (let i = 0; i < degree; i++) {
    for (let j = 0; j < degree; j++) { result[j] = multiply(result[j], root); if (j + 1 < degree) result[j] ^= result[j + 1]; }
    root = multiply(root, 2);
  }
  return result;
}

/** Error-correction codewords of one block. */
export function remainder(data, degree) {
  const generator = divisor(degree), result = new Array(degree).fill(0);
  for (const byte of data) {
    const factor = byte ^ result.shift(); result.push(0);
    generator.forEach((coefficient, i) => { result[i] ^= multiply(coefficient, factor); });
  }
  return result;
}

const dataCodewords = version => TOTAL[version] - EC_PER_BLOCK[version] * BLOCKS[version];
const countBits = version => version < 10 ? 8 : 16;

/** Smallest version whose capacity fits the bytes; throws when the text is too long for a phone-scannable code. */
export function chooseVersion(length) {
  for (let version = 1; version <= MAX_VERSION; version++) if (4 + countBits(version) + 8 * length <= 8 * dataCodewords(version)) return version;
  throw new Error(`Text too long for a QR code (${length} bytes; at most ${Math.floor((8 * dataCodewords(MAX_VERSION) - 20) / 8)})`);
}

/** Mode, count, bytes, terminator, byte padding and the 0xEC/0x11 pad codewords. */
export function encodeData(bytes, version) {
  const bits = [], push = (value, length) => { for (let i = length - 1; i >= 0; i--) bits.push((value >>> i) & 1); };
  push(0b0100, 4); push(bytes.length, countBits(version)); bytes.forEach(byte => push(byte, 8));
  const capacity = 8 * dataCodewords(version);
  push(0, Math.min(4, capacity - bits.length)); push(0, (8 - bits.length % 8) % 8);
  const codewords = [];
  for (let i = 0; i < bits.length; i += 8) codewords.push(bits.slice(i, i + 8).reduce((acc, bit) => (acc << 1) | bit, 0));
  for (let pad = 0xec; codewords.length < dataCodewords(version); pad ^= 0xec ^ 0x11) codewords.push(pad);
  return codewords;
}

/** Splits data into blocks (short blocks first), adds error correction and interleaves column by column. */
export function interleave(codewords, version) {
  const count = BLOCKS[version], degree = EC_PER_BLOCK[version], total = codewords.length;
  const shortLength = Math.floor(total / count), shortBlocks = count - total % count, data = [];
  for (let i = 0, offset = 0; i < count; i++) { const length = shortLength + (i < shortBlocks ? 0 : 1); data.push(codewords.slice(offset, offset += length)); }
  const ecc = data.map(block => remainder(block, degree)), result = [];
  for (let i = 0; i <= shortLength; i++) data.forEach(block => { if (i < block.length) result.push(block[i]); });
  for (let i = 0; i < degree; i++) ecc.forEach(block => result.push(block[i]));
  return result;
}

/** 15 format bits for level M (bits 00) and a mask: BCH(15,5) with generator 0x537, XOR 0x5412. */
export function formatBits(mask) {
  const data = (0b00 << 3) | mask; let rem = data;
  for (let i = 0; i < 10; i++) rem = (rem << 1) ^ ((rem >>> 9) * 0x537);
  return ((data << 10) | rem) ^ 0x5412;
}

/** 18 version bits (versions >= 7): BCH(18,6) with generator 0x1F25. */
export function versionBits(version) {
  let rem = version;
  for (let i = 0; i < 12; i++) rem = (rem << 1) ^ ((rem >>> 11) * 0x1f25);
  return (version << 12) | rem;
}

export const MASKS = [(r, c) => (r + c) % 2 === 0, r => r % 2 === 0, (r, c) => c % 3 === 0, (r, c) => (r + c) % 3 === 0,
  (r, c) => (Math.floor(r / 2) + Math.floor(c / 3)) % 2 === 0, (r, c) => (r * c) % 2 + (r * c) % 3 === 0,
  (r, c) => ((r * c) % 2 + (r * c) % 3) % 2 === 0, (r, c) => ((r + c) % 2 + (r * c) % 3) % 2 === 0];

export { ALIGN, MAX_VERSION };
