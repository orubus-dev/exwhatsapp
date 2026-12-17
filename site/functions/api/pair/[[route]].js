// /api/pair/* — proxy to the exwa-relay worker (the pairing engine).
//
// exwa.pages.dev IS the endpoint: the app and the /link page talk to this
// canonical HTTPS surface, and the request is forwarded to the relay where
// the WhatsApp connection is held open while the user is away pasting the
// code into WhatsApp.
//
//   POST /api/pair/start  { phone }      -> { ok, sid, pin, phase, code? }
//   GET  /api/pair/state?sid=…           -> { ok, phase, code?, jid?, … }
//   POST /api/pair/claim  { sid, pin }   -> { ok, creds }   (one-time handoff)
//   POST /api/pair/cancel { sid }        -> { ok }
export async function onRequest(context) {
  const request = context.request;
  const url = new URL(request.url);
  // /api/pair/start -> /pair/start on the worker (the worker mounts /pair/*)
  const path = url.pathname.replace(/^\/api\/pair/, '/pair') || '/pair';
  const upstream = 'https://exwa-relay.orubus.workers.dev' + path + (url.search || '');

  const cors = {
    'Access-Control-Allow-Origin': '*',
    'Access-Control-Allow-Methods': 'GET, POST, OPTIONS',
    'Access-Control-Allow-Headers': 'Content-Type',
  };

  if (request.method === 'OPTIONS') {
    return new Response(null, { status: 204, headers: cors });
  }

  try {
    const init = {
      method: request.method,
      headers: { 'content-type': 'application/json' },
    };
    if (request.method === 'POST') {
      init.body = await request.text();
    }
    const resp = await fetch(upstream, init);
    const text = await resp.text();
    return new Response(text, {
      status: resp.status,
      headers: {
        'Content-Type': 'application/json',
        'Cache-Control': 'no-store',
        ...cors,
      },
    });
  } catch (e) {
    return new Response(
      JSON.stringify({ ok: false, error: 'relay unreachable: ' + (e && e.message) }),
      { status: 502, headers: { 'Content-Type': 'application/json', 'Cache-Control': 'no-store', ...cors } }
    );
  }
}
