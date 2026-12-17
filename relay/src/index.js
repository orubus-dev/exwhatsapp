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
//
// v0.2.6 — the SessionRegistry sits in front of /pair/start and owns the
// phone→channel map: ONE live WhatsApp channel per number, no matter how
// many times start is called (re-taps, retries, app + website racing). That
// is what actually stops the account rate-limiting; the PairDO-side retry
// throttles only cover what one channel does with its own attempts.
import { PairDO } from './pair-do.js'
import { SessionRegistry } from './registry-do.js'

export { PairDO, SessionRegistry }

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

function registryDO(env) {
  return env.REGISTRY.get(env.REGISTRY.idFromName('pair:registry'))
}

export default {
  async fetch(req, env, ctx) {
    const url = new URL(req.url)
    const v2 = url.pathname.startsWith('/pair/v2/')
    const path = v2 ? url.pathname.replace('/pair/v2/', '/pair/') : url.pathname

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
      try {
        // the registry reuses the live channel for this phone or creates the
        // one and only new one — sid, pin and code all come back from it
        const r = await registryDO(env).fetch('https://do/begin', {
          method: 'POST',
          body: JSON.stringify({ phone }),
        })
        const data = await r.json().catch(() => null)
        if (!data) return json({ ok: false, error: 'registry did not answer' }, 500)
        // every optional field stays a STRING — Android's org.json optString()
        // renders JSON null as the literal text "null", which the pairing UI
        // once showed as the code. Never emit null here.
        return json({
          ok: data.ok !== false,
          sid: String(data.sid || ''),
          pin: String(data.pin || ''),
          phone,
          phase: String(data.phase || 'issuing'),
          code: String(data.code || ''),
          error: String(data.error || ''),
          reused: data.reused === true,
        }, data.phase === 'busy' ? 409 : r.status)
      } catch (e) {
        return json({ ok: false, error: e && e.message }, 500)
      }
    }

    const m = path.match(/^\/pair\/(state|claim|cancel)\/?$/)
    if (m) {
      if (req.method !== (!v2 && m[1] === 'state' ? 'GET' : 'POST')) return json({ ok: false }, 405)
      const body = req.method === 'POST' ? await req.json().catch(() => ({})) : {}
      const sid = String(body.sid || (!v2 && url.searchParams.get('sid')) || '')
      if (!SID_RE.test(sid) || (v2 && sid.length !== 32)) return json({ ok: false, error: 'bad sid' }, 400)
      try {
        const action = m[1]
        const init = { method: action === 'state' ? 'GET' : 'POST' }
        if (action === 'claim') init.body = JSON.stringify({ pin: String(body.pin || '') })
        const r = await pairDO(env, sid).fetch(`https://do/${action}`, init)
        const data = await r.json().catch(() => ({ ok: false, error: 'bad relay response' }))
        // a finished or abandoned session frees its registry slot so the next
        // link for this phone starts clean instead of inheriting a dead sid
        if (action === 'claim' && data && data.ok) {
          ctx.waitUntil(registryDO(env).fetch('https://do/release', {
            method: 'POST',
            body: JSON.stringify({ sid }),
          }).catch(() => {}))
        }
        if (action === 'cancel' && data.ok) {
          ctx.waitUntil(registryDO(env).fetch('https://do/release', {
            method: 'POST',
            body: JSON.stringify({ sid }),
          }).catch(() => {}))
        }
        return json(data, r.status)
      } catch (e) {
        return json({ ok: false, error: e && e.message }, 500)
      }
    }

    return json({ ok: false, error: 'not_found', hint: '/health, /pair/start, /pair/state, /pair/claim, /pair/cancel' }, 404)
  },
}
