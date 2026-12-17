// Sanity test for PairDO.exportPreKeys value-shape handling.
// The DO store holds `key:pre-key:{id}` entries written by baileys' signal
// key store — the value shape varies across libsignal builds:
//   { publicKey: Uint8Array, privateKey: Uint8Array }  (rust libsignal 7.x)
//   { publicKey: Buffer, privateKey: Buffer }          (older)
//   base64 strings                                      (jsonified storage)
// The export MUST normalize every shape to {id, private: hex32}, skipping
// junk — a missed shape means inbound pkmsg stays undecryptable.

class FakeStorage {
  constructor() { this.map = new Map(); }
  async get(k) { return this.map.get(k); }
  async put(k, v) { this.map.set(k, v); }
  async list({ prefix }) {
    const keys = [...this.map.keys()].filter((k) => k.startsWith(prefix));
    return { keys };
  }
}

function hexOf(v) {
  if (v == null) return '';
  if (typeof v === 'string') {
    if (/^[0-9a-fA-F]{64}$/.test(v)) return v.toLowerCase();
    try { return Buffer.from(v, 'base64').toString('hex'); } catch (e) { return ''; }
  }
  if (v instanceof Uint8Array) return Buffer.from(v.buffer, v.byteOffset, v.byteLength).toString('hex');
  if (v && v.type === 'Buffer' && Array.isArray(v.data)) return Buffer.from(v.data).toString('hex');
  if (typeof v === 'object' && typeof v.length === 'number') {
    try { return Buffer.from(Object.values(v)).toString('hex'); } catch (e) { return ''; }
  }
  return '';
}

async function exportPreKeys(storage) {
  const out = [];
  const list = await storage.list({ prefix: 'key:pre-key:' });
  for (const name of list.keys) {
    const id = parseInt(name.slice('key:pre-key:'.length), 10);
    if (!Number.isFinite(id) || id <= 0) continue;
    const v = await storage.get(name);
    if (v == null) continue;
    let raw;
    if (v && typeof v === 'object' && !Array.isArray(v)) {
      if ('privateKey' in v) raw = v.privateKey;
      else if ('private' in v) raw = v.private;
      else raw = v;
    } else {
      raw = v;
    }
    const priv = hexOf(raw);
    if (priv && priv.length === 64) out.push({ id, private: priv });
  }
  out.sort((a, b) => a.id - b.id);
  return out;
}

(async () => {
  const storage = new FakeStorage();
  const raw32 = (n) => Uint8Array.from({ length: 32 }, (_, i) => (i + n) % 256);

  // shape A: rust libsignal {publicKey, privateKey} Uint8Arrays
  await storage.put('key:pre-key:1', { publicKey: raw32(1), privateKey: raw32(2) });
  // shape B: JSON-revived {type:'Buffer',data:[...]} private only
  await storage.put('key:pre-key:2', { type: 'Buffer', data: Array.from(raw32(3)) });
  // shape C: base64 string value
  await storage.put('key:pre-key:3', Buffer.from(raw32(4)).toString('base64'));
  // shape D: hex string passthrough
  await storage.put('key:pre-key:4', Buffer.from(raw32(5)).toString('hex'));
  // junk that must be skipped
  await storage.put('key:pre-key:5', { privateKey: 'zz' });
  await storage.put('key:pre-key:0', { privateKey: raw32(9) }); // id 0 filtered
  await storage.put('key:pre-key:signed', { privateKey: raw32(9) }); // non-numeric id filtered
  await storage.put('key:pre-key:6', null);

  const exported = await exportPreKeys(storage);
  console.log(JSON.stringify(exported.map((e) => e.id)));

  const expect = (cond, msg) => { if (!cond) { console.error('FAIL:', msg); process.exit(1); } };
  expect(exported.length === 4, `expected 4 prekeys, got ${exported.length}`);
  expect(exported[0].id === 1 && exported[0].private === Buffer.from(raw32(2)).toString('hex'), 'shape A privateKey');
  expect(exported[1].id === 2 && exported[1].private === Buffer.from(raw32(3)).toString('hex'), 'shape B Buffer-json');
  expect(exported[2].id === 3 && exported[2].private === Buffer.from(raw32(4)).toString('hex'), 'shape C base64');
  expect(exported[3].id === 4 && exported[3].private === Buffer.from(raw32(5)).toString('hex'), 'shape D hex');
  expect(!exported.some((e) => e.id === 5), 'junk skipped');
  console.log('exportPreKeys shapes: ALL PASS');
})();
