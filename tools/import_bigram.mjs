// ============================================================
// import_bigram.mjs
// 从 Rime 的开源八股文语言模型 (.gram) 提取并裁剪简体中文搭配表，
// 生成引擎可直接二分查找的紧凑二进制文件 `bigrams.bin`（SHPBIG01 格式）。
//
// 默认输入：lotem/rime-octagram-data 的 zh-hans-t-essay-bgw.gram（LGPL-3.0）
//   https://raw.githubusercontent.com/lotem/rime-octagram-data/hans/zh-hans-t-essay-bgw.gram
//
// 输出格式（SHPBIG01，little-endian）：
//   [0..7]   ASCII "SHPBIG01"
//   [8..11]  int32 count
//   [12..15] int32 flags (= 0)
//   [16..]   count 个递增排序的 int64：
//            - 高 55 位 (bits 8..62, bit 63 恒为 0)：UTF-16 搭配串 SplitMix64 哈希
//            - 低 8 位 (bits 0..7)：量化对数得分 (1..255)
//
// 用法：
//   node --max-old-space-size=4096 tools/import_bigram.mjs --gram D:\tmp\ime-analysis\zh-hans-t-essay-bgw.gram
// ============================================================
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const ROOT = path.resolve(__dirname, '..');
const IME_DIR = path.join(ROOT, 'android', 'engine', 'src', 'main', 'resources', 'ime');

const args = process.argv.slice(2);
const argOf = (name, fallback) => {
  const i = args.indexOf(`--${name}`);
  return i >= 0 && args[i + 1] ? args[i + 1] : fallback;
};

const GRAM_PATH = argOf('gram', 'D:\\tmp\\ime-analysis\\zh-hans-t-essay-bgw.gram');
const OUT_PATH = argOf('out', path.join(IME_DIR, 'bigrams.bin'));
const LIMIT = Number(argOf('limit', 750000));
const FLOOR = Number(argOf('floor', 6.0));
const SCALE = Number(argOf('scale', 16.0));

const MIX_PRIME = 0x9e3779b97f4a7c15n;
const FMIX_C1 = 0xbf58476d1ce4e5b9n;
const FMIX_C2 = 0x94d049bb133111ebn;

function hash55(str) {
  let h = MIX_PRIME;
  for (let i = 0; i < str.length; i++) {
    h = BigInt.asUintN(64, (h ^ BigInt(str.charCodeAt(i))) * MIX_PRIME);
  }
  h = h ^ (h >> 30n);
  h = BigInt.asUintN(64, h * FMIX_C1);
  h = h ^ (h >> 27n);
  h = BigInt.asUintN(64, h * FMIX_C2);
  h = h ^ (h >> 31n);
  return h >> 9n;
}

function loadValidChars() {
  const valid = new Set(['$']);
  for (const fn of ['chars.txt', 'phrases.txt']) {
    const raw = fs.readFileSync(path.join(IME_DIR, fn), 'utf8');
    for (const line of raw.split(/\r?\n/)) {
      const s = line.trim();
      if (!s || s.startsWith('#')) continue;
      const tab = s.indexOf('\t');
      if (tab < 0) continue;
      for (const part of s.slice(tab + 1).split(',')) {
        const colon = part.lastIndexOf(':');
        if (colon <= 0) continue;
        const word = part.slice(0, colon);
        for (const ch of word) valid.add(ch);
      }
    }
  }
  return valid;
}

function decodeGramBytes(bytes) {
  let out = '';
  let i = 0;
  while (i < bytes.length) {
    const c = bytes[i];
    if ((c & 0x80) === 0) {
      out += String.fromCodePoint(c);
      i++;
    } else if ((c & 0xf0) === 0xe0) {
      const k = c & 0x0f;
      if (k === 0) {
        out += '\0';
        i++;
      } else if (k === 1) {
        out += String.fromCodePoint((bytes[i + 1] - 0x40) << 8);
        i += 2;
      } else {
        let u = 0;
        for (let j = 1; j <= k; j++) u = (u << 7) | (bytes[i + j] & 0x7f);
        if (u > 0x10ffff) return '';
        out += String.fromCodePoint(u);
        i += k + 1;
      }
    } else {
      out += String.fromCodePoint(((c - 0x40) << 8) | bytes[i + 1]);
      i += 2;
    }
  }
  return out;
}

function quantize(rawVal) {
  const q = Math.round((rawVal / 10000.0 - FLOOR) * SCALE);
  return Math.max(1, Math.min(255, q));
}

function main() {
  const t0 = Date.now();
  const validChars = loadValidChars();
  console.log(`Loaded vocab chars: ${validChars.size}`);

  const gramBuf = fs.readFileSync(GRAM_PATH);
  const fmt = gramBuf.subarray(0, 32).toString('ascii').split('\0')[0];
  if (!fmt.startsWith('Rime::Grammar/')) {
    throw new Error(`Unsupported grammar header: ${fmt}`);
  }
  const daSize = gramBuf.readUInt32LE(36);
  const daRel = gramBuf.readInt32LE(40);
  const arr = new Uint32Array(gramBuf.buffer, gramBuf.byteOffset + 40 + daRel, daSize);

  const entries = [];
  const pathBytes = new Uint8Array(64);
  const stack = [[0, 0, -1]];
  while (stack.length > 0) {
    const [node, depth, ib] = stack.pop();
    if (ib > 0) pathBytes[depth - 1] = ib;
    const u = arr[node];
    const off = (u >>> 10) << ((u & 0x200) >>> 6);
    if ((u >>> 8) & 1) {
      const val = arr[(node ^ off) >>> 0] & 0x7fffffff;
      const key = decodeGramBytes(pathBytes.subarray(0, depth));
      if (key.length >= 2 && key.length <= 5) {
        let ok = true;
        for (let k = 0; k < key.length; k++) {
          if (!validChars.has(key[k])) {
            ok = false;
            break;
          }
        }
        if (ok) entries.push([key, val]);
      }
    }
    if (depth >= 10) continue;
    for (let b = 1; b < 256; b++) {
      const nxt = (node ^ off ^ b) >>> 0;
      if (nxt < daSize && ((arr[nxt] & 0x800000ff) >>> 0) === b) {
        stack.push([nxt, depth + 1, b]);
      }
    }
  }
  console.log(`Extracted ${entries.length} simplified entries (len 2..5) in ${Date.now() - t0} ms`);

  entries.sort((a, b) => b[1] - a[1]);
  const kept = entries.slice(0, LIMIT);
  const minKeptVal = kept.length > 0 ? kept[kept.length - 1][1] : 0;
  const maxKeptVal = kept.length > 0 ? kept[0][1] : 0;

  const packed = new BigUint64Array(kept.length);
  for (let i = 0; i < kept.length; i++) {
    const [key, val] = kept[i];
    const h = hash55(key);
    const q = BigInt(quantize(val));
    packed[i] = (h << 8n) | q;
  }
  packed.sort();

  // Deduplicate exact hash collisions (expected 0 across 750k keys)
  let write = 0;
  let collisions = 0;
  for (let r = 0; r < packed.length; r++) {
    const e = packed[r];
    if (write > 0 && (packed[write - 1] >> 8n) === (e >> 8n)) {
      collisions++;
      if ((e & 0xffn) > (packed[write - 1] & 0xffn)) packed[write - 1] = e;
    } else {
      packed[write++] = e;
    }
  }

  const outBuf = Buffer.allocUnsafe(16 + write * 8);
  outBuf.write('SHPBIG01', 0, 'ascii');
  outBuf.writeInt32LE(write, 8);
  outBuf.writeInt32LE(0, 12);
  for (let i = 0; i < write; i++) {
    outBuf.writeBigUInt64LE(packed[i], 16 + i * 8);
  }
  fs.writeFileSync(OUT_PATH, outBuf);
  console.log(
    `Wrote ${OUT_PATH}: ${write} entries (${(outBuf.length / (1024 * 1024)).toFixed(2)} MB), ` +
      `collisions=${collisions}, rawVal=[${minKeptVal}..${maxKeptVal}]`
  );
}

main();
