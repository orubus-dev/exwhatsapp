// exwa linking relay — Pages Function on /api/link/state
//
// POST  { sid, phase, phone, app, v, ts }  -> upsert one channel checkpoint
// GET   ?sid=<id>                          -> that session's last checkpoint
// GET   (no sid)                           -> the 20 most recent checkpoints
//
// Privacy by construction: phase + phone digits + timestamp only. The pairing
// code and all key material never leave the device — the WhatsApp handshake
// runs in the app's own foreground engine.

export async function onRequest(context) {
  const kv = context.env.RELAY; // bound in Pages settings / wrangler.toml
  const request = context.request;
  const url = new URL(request.url);
  const cors = {
    'Access-Control-Allow-Origin': '*',
    'Access-Control-Allow-Methods': 'GET, POST, OPTIONS',
    'Access-Control-Allow-Headers': 'Content-Type',
  };

  if (request.method === 'OPTIONS') {
    return new Response(null, { status: 204, headers: cors });
  }

  if (!kv) {
    return json({ error: 'relay storage not bound' }, 500, cors);
  }

  if (request.method === 'POST') {
    let body;
    try {
      body = await request.json();
    } catch {
      return json({ error: 'bad json' }, 400, cors);
    }
    const sid = String(body.sid || '').replace(/[^a-zA-Z0-9]/g, '').slice(0, 32);
    const phase = String(body.phase || 'unknown').replace(/[^a-zA-Z_-]/g, '').slice(0, 16);
    const phone = String(body.phone || '').replace(/\D/g, '').slice(0, 15);
    if (!sid || !phase) {
      return json({ error: 'sid and phase are required' }, 400, cors);
    }
    const record = {
      sid,
      phase,
      phone,
      app: String(body.app || 'exwa').slice(0, 16),
      v: String(body.v || '').slice(0, 12),
      ts: Number(body.ts) || Math.floor(Date.now() / 1000),
    };
    await kv.put('link:' + sid, JSON.stringify(record));
    return json({ ok: true, sid, phase }, 200, cors);
  }

  // GET
  const sid = (url.searchParams.get('sid') || '').replace(/[^a-zA-Z0-9]/g, '').slice(0, 32);
  if (sid) {
    const raw = await kv.get('link:' + sid);
    if (!raw) return json({ error: 'unknown sid' }, 404, cors);
    return json(JSON.parse(raw), 200, cors);
  }
  // recent channels — newest first
  const list = await kv.list({ prefix: 'link:', limit: 20 });
  const out = [];
  for (const key of list.keys) {
    const raw = await kv.get(key.name);
    if (raw) out.push(JSON.parse(raw));
  }
  out.sort((a, b) => (b.ts || 0) - (a.ts || 0));
  return json({ sessions: out }, 200, cors);
}

function json(obj, status, cors) {
  return new Response(JSON.stringify(obj), {
    status,
    headers: { 'Content-Type': 'application/json', ...cors },
  });
}
