// Minimal zero-dependency QR Code SVG generator (Byte mode, ECC level L, Versions 1..6).
// Supports UTF-8 payloads up to 134 bytes (sufficient for LAN share URLs).

const EXP = new Uint8Array(512);
const LOG = new Uint8Array(256);
(() => {
  let x = 1;
  for (let i = 0; i < 255; i++) {
    EXP[i] = x;
    LOG[x] = i;
    x <<= 1;
    if (x & 0x100) x ^= 0x11d;
  }
  for (let i = 255; i < 512; i++) EXP[i] = EXP[i - 255];
})();

function gfMul(a, b) {
  return a === 0 || b === 0 ? 0 : EXP[LOG[a] + LOG[b]];
}

function rsGenerator(degree) {
  let poly = [1];
  for (let i = 0; i < degree; i++) {
    const next = new Array(poly.length + 1).fill(0);
    for (let j = 0; j < poly.length; j++) {
      next[j] ^= poly[j];
      next[j + 1] ^= gfMul(poly[j], EXP[i]);
    }
    poly = next;
  }
  return poly;
}

function rsEncode(data, ecCount) {
  const gen = rsGenerator(ecCount);
  const res = new Uint8Array(data.length + ecCount);
  res.set(data);
  for (let i = 0; i < data.length; i++) {
    const coef = res[i];
    if (coef === 0) continue;
    for (let j = 0; j < gen.length; j++) {
      res[i + j] ^= gfMul(gen[j], coef);
    }
  }
  return res.slice(data.length);
}

// Single-block ECC-L tables for versions 1..6 (versions 1..5 are 1 block; v6 is 2 blocks).
const VERSION_SPEC = [
  null,
  { size: 21, total: 19, ec: 7, blocks: [19], align: [] },
  { size: 25, total: 34, ec: 10, blocks: [34], align: [6, 18] },
  { size: 29, total: 55, ec: 15, blocks: [55], align: [6, 22] },
  { size: 33, total: 80, ec: 20, blocks: [80], align: [6, 26] },
  { size: 37, total: 108, ec: 26, blocks: [108], align: [6, 30] },
  { size: 41, total: 136, ec: 18, blocks: [68, 68], align: [6, 34] },
];

// Format info bits for ECC-L (01) and mask 0..7 (precomputed with BCH + XOR 0x5412).
const FORMAT_BITS_L = [
  0x77c4, 0x72f3, 0x7daa, 0x789d, 0x662f, 0x6318, 0x6c41, 0x6976,
];

function buildCodewords(bytes, spec) {
  const bits = [];
  const push = (val, len) => {
    for (let i = len - 1; i >= 0; i--) bits.push((val >>> i) & 1);
  };
  push(0b0100, 4); // Byte mode
  push(bytes.length, 8);
  for (const b of bytes) push(b, 8);
  const maxBits = spec.total * 8;
  const term = Math.min(4, maxBits - bits.length);
  for (let i = 0; i < term; i++) bits.push(0);
  while (bits.length % 8 !== 0) bits.push(0);

  const data = new Uint8Array(spec.total);
  for (let i = 0; i < bits.length / 8; i++) {
    let v = 0;
    for (let b = 0; b < 8; b++) v = (v << 1) | bits[i * 8 + b];
    data[i] = v;
  }
  const padBytes = [0xec, 0x11];
  for (let i = bits.length / 8, p = 0; i < spec.total; i++, p++) {
    data[i] = padBytes[p & 1];
  }

  const dataBlocks = [];
  const ecBlocks = [];
  let offset = 0;
  for (const len of spec.blocks) {
    const blk = data.slice(offset, offset + len);
    dataBlocks.push(blk);
    ecBlocks.push(rsEncode(blk, spec.ec));
    offset += len;
  }

  const out = [];
  const maxData = Math.max(...dataBlocks.map((b) => b.length));
  for (let i = 0; i < maxData; i++) {
    for (const b of dataBlocks) if (i < b.length) out.push(b[i]);
  }
  for (let i = 0; i < spec.ec; i++) {
    for (const b of ecBlocks) out.push(b[i]);
  }
  return out;
}

function makeMatrix(size) {
  return Array.from({ length: size }, () => new Int8Array(size).fill(-1));
}

function placeFinder(mat, r, c) {
  const size = mat.length;
  for (let dr = -1; dr <= 7; dr++) {
    for (let dc = -1; dc <= 7; dc++) {
      const rr = r + dr;
      const cc = c + dc;
      if (rr < 0 || rr >= size || cc < 0 || cc >= size) continue;
      const inOuter = dr >= 0 && dr <= 6 && dc >= 0 && dc <= 6;
      const dark =
        inOuter &&
        (dr === 0 || dr === 6 || dc === 0 || dc === 6 || (dr >= 2 && dr <= 4 && dc >= 2 && dc <= 4));
      mat[rr][cc] = dark ? 1 : 0;
    }
  }
}

function placeAlignment(mat, r, c) {
  for (let dr = -2; dr <= 2; dr++) {
    for (let dc = -2; dc <= 2; dc++) {
      const dark = Math.max(Math.abs(dr), Math.abs(dc)) !== 1;
      mat[r + dr][c + dc] = dark ? 1 : 0;
    }
  }
}

function placeFormatBits(mat, mask) {
  const size = mat.length;
  const bits = FORMAT_BITS_L[mask];
  for (let i = 0; i <= 5; i++) mat[8][i] = (bits >>> (14 - i)) & 1;
  mat[8][7] = (bits >>> 8) & 1;
  mat[8][8] = (bits >>> 7) & 1;
  mat[7][8] = (bits >>> 6) & 1;
  for (let i = 0; i <= 5; i++) mat[5 - i][8] = (bits >>> (5 - i)) & 1;

  for (let i = 0; i <= 7; i++) mat[8][size - 1 - i] = (bits >>> i) & 1;
  for (let i = 0; i <= 6; i++) mat[size - 7 + i][8] = (bits >>> (14 - i)) & 1;
}

function encodeQrMatrix(text) {
  const bytes = new TextEncoder().encode(String(text || ""));
  let version = -1;
  for (let v = 1; v < VERSION_SPEC.length; v++) {
    if (bytes.length + 2 <= VERSION_SPEC[v].total) {
      version = v;
      break;
    }
  }
  if (version < 0) {
    throw new Error("URL too long for compact QR SVG");
  }
  const spec = VERSION_SPEC[version];
  const size = spec.size;
  const mat = makeMatrix(size);

  placeFinder(mat, 0, 0);
  placeFinder(mat, 0, size - 7);
  placeFinder(mat, size - 7, 0);

  for (let i = 8; i < size - 8; i++) {
    const bit = i % 2 === 0 ? 1 : 0;
    if (mat[6][i] === -1) mat[6][i] = bit;
    if (mat[i][6] === -1) mat[i][6] = bit;
  }

  for (const ar of spec.align) {
    for (const ac of spec.align) {
      if ((ar === 6 && ac === 6) || (ar === 6 && ac === size - 7) || (ar === size - 7 && ac === 6)) {
        continue;
      }
      placeAlignment(mat, ar, ac);
    }
  }

  mat[size - 8][8] = 1; // dark module

  // Reserve format info slots
  for (let i = 0; i < 9; i++) {
    if (mat[8][i] === -1) mat[8][i] = 0;
    if (mat[i][8] === -1) mat[i][8] = 0;
  }
  for (let i = 0; i < 8; i++) {
    if (mat[8][size - 1 - i] === -1) mat[8][size - 1 - i] = 0;
    if (mat[size - 1 - i][8] === -1) mat[size - 1 - i][8] = 0;
  }

  const codewords = buildCodewords(bytes, spec);
  const mask = 0; // (r + c) % 2 === 0
  let bitIdx = 0;
  let upward = true;
  for (let col = size - 1; col >= 1; col -= 2) {
    if (col === 6) col--;
    for (let i = 0; i < size; i++) {
      const r = upward ? size - 1 - i : i;
      for (let dc = 0; dc < 2; dc++) {
        const c = col - dc;
        if (mat[r][c] !== -1) continue;
        // Re-check reserved: we initialized format slots to 0 above, so only fill empty (-1)
        const cw = codewords[bitIdx >> 3] ?? 0;
        let bit = (cw >>> (7 - (bitIdx & 7))) & 1;
        if ((r + c) % 2 === 0) bit ^= 1;
        mat[r][c] = bit;
        bitIdx++;
      }
    }
    upward = !upward;
  }

  placeFormatBits(mat, mask);
  return mat;
}

export function renderQrSvg(text, px = 148) {
  const mat = encodeQrMatrix(text);
  const size = mat.length;
  const quiet = 2;
  const dim = size + quiet * 2;
  let paths = "";
  for (let r = 0; r < size; r++) {
    for (let c = 0; c < size; c++) {
      if (mat[r][c] === 1) {
        paths += `M${c + quiet},${r + quiet}h1v1h-1z`;
      }
    }
  }
  return `<svg xmlns="http://www.w3.org/2000/svg" width="${px}" height="${px}" viewBox="0 0 ${dim} ${dim}" shape-rendering="crispEdges" role="img" aria-label="QR Code"><rect width="${dim}" height="${dim}" fill="#ffffff"/><path d="${paths}" fill="#1a1714"/></svg>`;
}
