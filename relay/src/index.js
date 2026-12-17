// exwa-relay — worker entry: the pairing API the app and the website call.
//
//   POST /pair/start { phone }           -> { ok, sid, pin, phase, code? }
//   GET  /pair/state?sid=…               -> { ok, phase, code?, jid?, … }
//   POST /pair/claim  { sid, pin }       -> { ok, creds }  (one-time session handoff)
//   POST /pair/cancel { sid }            -> { ok }
//   GET  /health                         -> liveness
//
// The website (exwa.pages.dev) proxies /api/pair/* here, so the app and the
// browser both talk to one canonical endpoint. Security: sid + pin over
// HTTPS; creds are wiped from the DO the moment they are claimed.
import { PairDO } from './pair-do.js'

export { PairDO }

const CORS = {
  'access-control-allow-origin': '*',
  'access-control-allow-methods': 'GET,POST,DELETE,OPTIONS',
  'access-control-allow-headers': 'content-type,authorization',
}

function json(data, status = 200) {
  return new Response(JSON.stringify(data), { status, headers: { 'content-type': 'application/json', 'cache-control': 'no-store', ...CORS } })
}

const SID_RE = /^[0-9a-f]{8,32}$/

function pairDO(env, sid) {
  return env.PAIR_DO.get(env.PAIR_DO.idFromName(`pair:${sid}`))
}

export default {
  async fetch(req, env, ctx) {
    const url = new URL(req.url)
    const path = url.pathname

    if (req.method === 'OPTIONS') return new Response(null, { status: 204, headers: CORS })

    if (path === '/' || path === '/health') {
      return json({ ok: true, service: 'exwa-relay', time: new Date().toISOString() })
    }

    if (path === '/pair/start' && req.method === 'POST') {
      const body = await req.json().catch(() => ({}))
      const phone = String(body.phone || '').replace(/[^0-9]/g, '')
      if (phone.length < 7 || phone.length > 15) {
        return json({ ok: false, error: 'phone must be 7-15 international digits, e.g. 2348012345678' }, 400)
      }
      const sid = crypto.randomUUID().replace(/-/g, '').slice(0, 16)
      const pin = String(Math.floor(100000 + Math.random() * 900000))
      try {
        const r = await pairDO(env, sid).fetch('https://do/start', {
          method: 'POST',
          body: JSON.stringify({ phone, pin }),
        })
        const data = await r.json()
        // v0.2.5.1 — keep optional fields as strings: Android's org.json
        // optString() renders JSON null as the literal text "null", which the
        // pairing UI showed as the code. Never emit null here.
        return json({ ok: data.ok !== false, sid, pin, phone, phase: data.phase || 'issuing', code: data.code || '', error: data.error || '' }, r.status)
      } catch (e) {
        return json({ ok: false, error: e && e.message }, 500)
      }
    }

    const m = path.match(/^\/pair\/(state|claim|cancel)\/?$/)
    if (m) {
      const body = req.method === 'POST' ? await req.json().catch(() => ({})) : {}
      const sid = String(body.sid || url.searchParams.get('sid') || '').replace(/[^0-9a-f]/g, '')
      if (!SID_RE.test(sid)) return json({ ok: false, error: 'bad sid' }, 400)
      try {
        const action = m[1]
        const init = { method: action === 'state' ? 'GET' : 'POST' }
        if (action === 'claim') init.body = JSON.stringify({ pin: String(body.pin || '') })
        const r = await pairDO(env, sid).fetch(`https://do/${action}`, init)
        const data = await r.json().catch(() => ({ ok: false, error: 'bad relay response' }))
        return json(data, r.status)
      } catch (e) {
        return json({ ok: false, error: e && e.message }, 500)
      }
    }

    return json({ ok: false, error: 'not_found', hint: '/health, /pair/start, /pair/state, /pair/claim, /pair/cancel' }, 404)
  },
}
