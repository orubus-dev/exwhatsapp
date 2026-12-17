// Patches Baileys 7.x for Cloudflare Workers (workerd):
//  1. baileys-core: load the rust-cipher WASM via esbuild Data-rule imports
//     instead of fs.readFileSync(new URL(...)) (no real FS on workers).
//     Only simd.wasm is imported — workerd always supports WASM SIMD.
//  2. baileys: replace pino default logger (fs/stdout machinery) with a
//     minimal console logger that satisfies Baileys' logger interface.
//  3. ws: replace node_modules/ws with a native fetch-upgrade WebSocket shim
//     (workerd has no TCP/node-http; but outbound WebSockets work), keeping
//     custom Origin/headers that WhatsApp's endpoint expects.
// Run automatically on `npm install` (postinstall).
import { readFileSync, writeFileSync } from 'node:fs'
import { join, dirname } from 'node:path'
import { fileURLToPath } from 'node:url'

const root = dirname(fileURLToPath(import.meta.url))
const nm = join(root, '..', 'node_modules')

function patch(relPath, transform, label) {
  const p = join(nm, relPath)
  let src
  try { src = readFileSync(p, 'utf8') } catch (e) { console.log(`[patch] ${label}: ${relPath} not found, skipping`); return }
  const out = transform(src)
  if (out === src) { console.log(`[patch] ${label}: already patched / no change`); return }
  writeFileSync(p, out)
  console.log(`[patch] ${label}: patched ${relPath}`)
}

// ---- 1. baileys-core wasm via Data-rule import ------------------------------
patch('baileys-core/dist/index.js', (src) => {
  let out = src
  if (!out.includes('__exwa_wasm_patched__')) {
    // add the Data-rule import right after the first import statement
    out = out.replace(
      /^import .*$/m,
      (m) => `${m}\nimport __exwa_simd_wasm from "./wasm/simd.wasm"; // __exwa_wasm_patched__`
    )
    // wasmLocations: new URL() entries -> inlined module bytes
    out = out.replace(
      /var wasmLocations = \{[^}]*\};/,
      `var wasmLocations = { simd: __exwa_simd_wasm, nosimd: __exwa_simd_wasm };`
    )
    // readWasm: accept preloaded bytes OR a pre-compiled module (CompiledWasm rule)
    out = out.replace(
      /function readWasm\(location\) \{[\s\S]*?\n\}/,
      `function readWasm(location) {\n  if (location instanceof WebAssembly.Module) return location;\n  if (location instanceof Uint8Array || location instanceof ArrayBuffer) return location;\n  return readFileSync(location);\n}`
    )
    // compileWasm: identity for pre-compiled modules (runtime codegen from
    // raw bytes is disallowed on workers; CompiledWasm imports arrive compiled)
    out = out.replace(
      /function compileWasm\(location\) \{\n  return new WebAssembly\.Module\(readWasm\(location\)\);\n\}/,
      `function compileWasm(location) {\n  const r = readWasm(location);\n  if (r instanceof WebAssembly.Module) return r; // __exwa_wasm_patched__\n  return new WebAssembly.Module(r);\n}`
    )
    // force simd (workerd supports WASM simd) even if probe says otherwise
    out = out.replace(
      /const forceNoSimd = readFlag\("FORCE_NOSIMD"\) === "1";/,
      `const forceNoSimd = false;`
    )
    // WebAssembly.validate(bytes) is runtime codegen too — workerd always has SIMD
    out = out.replace(
      /const simdSupported = !forceNoSimd && WebAssembly\.validate\(SIMD_PROBE\);/,
      `const simdSupported = true; // __exwa_wasm_patched__ (workerd always supports SIMD; validate() is codegen)`
    )
    // lazy wasm init — workerd deploy validation forbids WebAssembly.Module()
    // at module top level, so compile on first use instead
    out = out.replace(
      /var __wasmSimdActive = initializeWasm\(resolveWasm\);/,
      `var __wasmSimdActive;\nfunction __ensureWasm() { if (__wasmSimdActive === undefined) { __wasmSimdActive = initializeWasm(resolveWasm); } return __wasmSimdActive; } // __exwa_wasm_patched__`
    )
    // append lazy wrappers for every wasm entry point baileys uses
    if (!out.includes('__exwa_lazy_wrappers__')) {
      const entries = [
        'generateKeyPair', 'calculateAgreement', 'calculateSignature', 'verifySignature',
        'NoiseSession', 'SessionRecord', 'importLegacySessionRecordV1', 'projectLegacySessionRecordV1',
        'readSessionSkippedKeyLimit', 'LTHashAntiTampering', 'GroupCipher', 'GroupSessionBuilder',
        'generateContentMac', 'generateIndexMac', 'generatePatchMac', 'generateSnapshotMac',
        'processAppStatePatch', 'processAppStateSnapshot', 'expandAppStateKeys',
      ]
      let block = `\n// __exwa_lazy_wrappers__ — defer wasm init to first use\n`
      block += `const __wasmClasses = new Set(['NoiseSession','SessionRecord','LTHashAntiTampering','GroupCipher','GroupSessionBuilder']);\n`
      for (const n of entries) {
        if (['NoiseSession', 'SessionRecord', 'LTHashAntiTampering', 'GroupCipher', 'GroupSessionBuilder'].includes(n)) {
          block += `{\nconst __orig = ${n};\n${n} = new Proxy(${n}, { construct(t, args, nt) { __ensureWasm(); return Reflect.construct(t, args, nt); } });\n}\n`
        } else {
          block += `{\nconst __orig = ${n};\n${n} = function (...a) { __ensureWasm(); return __orig(...a); };\n}\n`
        }
      }
      out += block
    }
  }
  return out
}, 'wasm')

// ---- 2. baileys logger -------------------------------------------------------
const loggerStub = `// __exwa_logger_patched__ — workerd-safe console logger
const emit = (lvl) => (obj, msg) => {
  try { console.log('[' + lvl + ']', typeof msg === 'string' ? msg : JSON.stringify(msg).slice(0, 400), typeof obj === 'object' ? JSON.stringify(obj).slice(0, 300) : ''); } catch (e) {}
};
const mkChild = (bindings) => ({
  level: 'info', isLevelEnabled: () => true,
  trace: () => {}, debug: () => {},
  info: emit('info'), warn: emit('warn'), error: emit('error'), fatal: emit('fatal'),
  child: (b) => mkChild({ ...bindings, ...b }),
});
const base = mkChild({});
export default base;
`
patch('baileys/lib/Utils/logger.js', () => loggerStub, 'logger')

// ---- 2b. lt-hash: eager wasm instantiation at module load breaks workerd
// deploy validation — make the exported instance lazily constructed
const ltHashPatch = (src) => {
  if (src.includes('__exwa_lt_lazy__')) return src
  return src.replace(
    /export const LT_HASH_ANTI_TAMPERING = new LTHashAntiTampering\(\);/,
    `let __ltInstance = null;\nfunction __lt() { if (!__ltInstance) __ltInstance = new LTHashAntiTampering(); return __ltInstance; }\n// __exwa_lt_lazy__\nexport const LT_HASH_ANTI_TAMPERING = new Proxy({}, {\n  get(t, prop) { const v = __lt()[prop]; return typeof v === 'function' ? v.bind(__lt()) : v; },\n  set(t, prop, val) { __lt()[prop] = val; return true; },\n  has(t, prop) { return prop in __lt(); },\n});`
  )
}
patch('baileys/lib/Utils/lt-hash.js', ltHashPatch, 'lt-hash')

// ---- 2c. unref shims: workerd timers return numbers without .unref
const unrefFiles = [
  '@cacheable/node-cache/dist/index.js',
  '@cacheable/node-cache/dist/index.cjs',
  '@cacheable/memory/dist/index.cjs',
  '@cacheable/memory/dist/index.mjs',
  'lru-cache/dist/esm/index.js',
  'lru-cache/dist/commonjs/index.js',
  'lru-cache/dist/esm/node/index.js',
  'lru-cache/dist/commonjs/node/index.js',
  'baileys/lib/Socket/messages-send.js',
]
for (const f of unrefFiles) {
  patch(f, (src) => {
    if (f.endsWith('messages-send.js')) {
      if (src.includes('expiry?.unref?.()')) return src
      return src.replace('expiry?.unref();', 'expiry?.unref?.();')
    }
    if (!src.includes('.unref()')) return src
    return src.replace(/\.unref\(\)/g, '')
  }, `unref:${f.split('/')[0]}`)
}

// ---- 2d. derivePairingCodeKey: workerd caps PBKDF2 at 100k iterations;
// WhatsApp's pairing KDF needs 131072 (2<<16). Use pure-JS PBKDF2 (@noble).
patch('baileys/lib/Utils/crypto.js', (src) => {
  if (src.includes('__exwa_noble_pbkdf2__')) return src
  let out = src
  if (!out.includes("@noble/hashes/pbkdf2.js")) {
    out = out.replace(
      "import { createCipheriv, createDecipheriv, createHash, createHmac, randomBytes } from 'crypto';",
      "import { createCipheriv, createDecipheriv, createHash, createHmac, randomBytes } from 'crypto';\nimport { pbkdf2 as __noblePbkdf2 } from '@noble/hashes/pbkdf2.js';\nimport { sha256 as __nobleSha256 } from '@noble/hashes/sha2.js'; // __exwa_noble_pbkdf2__"
    )
  }
  out = out.replace(
    /export async function derivePairingCodeKey\(pairingCode, salt\) \{[\s\S]*?\n\}/,
    `export async function derivePairingCodeKey(pairingCode, salt) {
  // __exwa_noble_pbkdf2__ — workerd caps PBKDF2 at 100k iterations but the
  // WhatsApp pairing KDF is exactly 2<<16 = 131072, so derive in pure JS.
  const encoder = new TextEncoder();
  const password = encoder.encode(pairingCode);
  const saltBuffer = salt instanceof Uint8Array ? salt : new Uint8Array(salt);
  const derived = __noblePbkdf2(__nobleSha256, password, saltBuffer, { c: 2 << 16, dkLen: 32 });
  return Buffer.from(derived);
}`
  )
  return out
}, 'noble-pbkdf2')

// ---- 3. ws -> native WebSocket shim -----------------------------------------
const wsShim = `'use strict';
// __exwa_ws_shim__ — ws-compatible WebSocket over fetch-upgrade
// (workerd has no node:http/TCP; outbound WebSockets via fetch ARE supported,
// and fetch lets us set the Origin/UA headers WhatsApp expects).
const { EventEmitter } = require('node:events');
const { Buffer } = require('node:buffer');

const CONNECTING = 0, OPEN = 1, CLOSING = 2, CLOSED = 3;

class WebSocketClient extends EventEmitter {
  constructor(url, opts) {
    super();
    this.url = url;
    this.opts = opts || {};
    this.readyState = CONNECTING;
    this._native = null;
    this._connect();
  }
  async _connect() {
    try {
      const headers = { Upgrade: 'websocket' };
      if (this.opts.origin) headers['Origin'] = this.opts.origin;
      if (this.opts.headers) {
        for (const [k, v] of Object.entries(this.opts.headers)) {
          const low = k.toLowerCase();
          if (low === 'upgrade' || low === 'connection' || low === 'sec-websocket-key' || low === 'sec-websocket-version') continue;
          headers[k] = v;
        }
      }
      if (!headers['User-Agent'] && !headers['user-agent']) {
        headers['User-Agent'] = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36';
      }
      let httpUrl = String(this.url).replace(/^ws:\\/\\//, 'http://').replace(/^wss:\\/\\//, 'https://');
      const resp = await fetch(httpUrl, { headers });
      if (!resp.webSocket) {
        throw new Error('websocket upgrade failed: HTTP ' + resp.status);
      }
      const ws = resp.webSocket;
      ws.accept();
      ws.binaryType = 'arraybuffer';
      this._native = ws;
      if (this.readyState !== CLOSED) {
        this.readyState = OPEN;
        this.emit('open');
      }
      ws.addEventListener('message', (ev) => {
        const d = ev && ev.data != null ? ev.data : null;
        let data;
        if (typeof d === 'string') data = Buffer.from(d, 'utf8');
        else if (d instanceof ArrayBuffer) data = Buffer.from(d);
        else if (ArrayBuffer.isView(d)) data = Buffer.from(d.buffer, d.byteOffset, d.byteLength);
        else data = Buffer.alloc(0);
        this.emit('message', data, false);
      });
      ws.addEventListener('error', (ev) => {
        this.emit('error', (ev && ev.error) || new Error('websocket error'));
      });
      ws.addEventListener('close', (ev) => {
        this.readyState = CLOSED;
        this.emit('close', (ev && ev.code) || 1006, (ev && ev.reason) || '');
      });
    } catch (err) {
      this.readyState = CLOSED;
      this.emit('error', err instanceof Error ? err : new Error(String(err)));
      this.emit('close', 1006, 'handshake-failed');
    }
  }
  setMaxListeners() { /* EventEmitter supports; keep signature */ return this; }
  get OPEN() { return OPEN; }
  get CLOSED() { return CLOSED; }
  get CLOSING() { return CLOSING; }
  get CONNECTING() { return CONNECTING; }
  send(data, cb) {
    if (this.readyState !== OPEN || !this._native) {
      const err = new Error('WebSocket is not open: readyState ' + this.readyState);
      if (typeof cb === 'function') cb(err);
      else this.emit('error', err);
      return;
    }
    try {
      this._native.send(typeof data === 'string' ? data : new Uint8Array(data.buffer, data.byteOffset, data.byteLength));
      if (typeof cb === 'function') cb(null);
    } catch (e) {
      if (typeof cb === 'function') cb(e); else this.emit('error', e);
    }
  }
  close(code, reason) {
    if (this._native && this.readyState === OPEN) {
      this.readyState = CLOSING;
      try { this._native.close(code || 1000, reason || ''); } catch (e) { /* noop */ }
    } else if (this.readyState !== CLOSED) {
      this.readyState = CLOSED;
      this.emit('close', code || 1000, reason || '');
    }
  }
  terminate() { this.close(1006, 'terminated'); }
  ping() { /* app-level keepalive only; protocol pings unsupported on workerd */ }
  pong() {}
}

WebSocketClient.CONNECTING = CONNECTING;
WebSocketClient.OPEN = OPEN;
WebSocketClient.CLOSING = CLOSING;
WebSocketClient.CLOSED = CLOSED;

module.exports = WebSocketClient;
module.exports.default = module.exports;
module.exports.WebSocket = WebSocketClient;
module.exports.WebSocketClient = WebSocketClient;
`
patch('ws/index.js', () => wsShim, 'ws-shim')

// ---- 3b. ws package.json: drop the browser field so esbuild (browser
// platform) resolves index.js (our shim) instead of browser.js
patch('ws/package.json', (src) => {
  const j = JSON.parse(src)
  if (!j.browser) return src
  delete j.browser
  return JSON.stringify(j, null, 2)
}, 'ws-pkg')

console.log('[patch] baileys workerd patches complete')
