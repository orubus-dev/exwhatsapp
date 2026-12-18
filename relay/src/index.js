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
// HTTPS. Device-bound retries use sealed storage for up to five minutes.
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

// Enforce the limit even when Transfer-Encoding is chunked.
async function readBody(req) {
  if (!req.body || Number(req.headers.get('content-length')) > 1024) return null
  const reader = req.body.getReader()
  const bytes = new Uint8Array(1024)
  let used = 0
  try {
    while (true) {
      const { value, done } = await reader.read()
      if (done) break
      if (used + value.length > bytes.length) {
        await reader.cancel()
        return null
      }
      bytes.set(value, used)
      used += value.length
    }
    const data = JSON.parse(new TextDecoder('utf-8', { fatal: true }).decode(bytes.subarray(0, used)))
    return data && typeof data === 'object' && !Array.isArray(data) ? data : null
  } catch {
    return null
  } finally {
    reader.releaseLock()
  }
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

    if (v2 && path === '/pair/ready' && req.method === 'GET') {
      if (!env.PAIR_DO || !env.REGISTRY) return json({ ok: false }, 503)
      return json({ ok: true, version: 2, resume: 1 })
    }
    if (v2 && url.search) return json({ ok: false, error: 'use request body' }, 400)
    if (path === '/pair/start' && req.method === 'POST') {
      const body = await readBody(req)
      const phone = typeof body?.phone === 'string' ? body.phone.replace(/^\+/, '') : ''
      if (!/^[1-9][0-9]{6,14}$/.test(phone)) {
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
        if (!data || r.status >= 500) return json({ ok: false, error: 'registry did not answer' }, 500)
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
        return json({ ok: false, error: 'relay unavailable' }, 503)
      }
    }

    const m = path.match(/^\/pair\/(state|claim|cancel|finish)\/?$/)
    if (m) {
      if (req.method !== (!v2 && m[1] === 'state' ? 'GET' : 'POST')) return json({ ok: false }, 405)
      const body = req.method === 'POST' ? await readBody(req) : {}
      const sid = typeof body?.sid === 'string' ? body.sid : (!v2 && url.searchParams.get('sid')) || ''
      if (m[1] === 'finish' && (!v2 || !body?.resumeKey))return json({ok:false},400)
      if (body?.resumeKey!==undefined && (!v2 || typeof body.resumeKey!=='string' || !/^[0-9a-f]{64}$/.test(body.resumeKey)))return json({ok:false},400)
      if ((m[1] === 'claim' || m[1] === 'finish') && (typeof body?.pin !== 'string' || !/^[0-9]{6}$/.test(body.pin))) {
        return json({ ok: false, error: 'bad handoff pin' }, 400)
      }
      if (!SID_RE.test(sid) || (v2 && sid.length !== 32)) return json({ ok: false, error: 'bad sid' }, 400)
      try {
        const action = m[1]
        const init = { method: action === 'state' ? 'GET' : 'POST' }
        if (action === 'claim' || action === 'finish') init.body = JSON.stringify({pin:body.pin, resumeKey:body.resumeKey})
        const r = await pairDO(env, sid).fetch(`https://do/${action}`, init)
        // Stream successful claims without making another full history copy
        // or decoding credentials in the outer worker.
        if(action==='claim' && r.status===200) {
          ctx.waitUntil(registryDO(env).fetch('https://do/release', {
            method:'POST',body:JSON.stringify({sid})
          }).catch(()=>{}))
          return new Response(r.body,{headers:{'content-type':'application/json','cache-control':'no-store',...CORS}})
        }
        const data = await r.json().catch(() => ({ ok: false, error: 'bad relay response' }))
        if (!data || r.status >= 500) return json({ ok: false, error: 'relay unavailable' }, 503)
        // a finished or abandoned session frees its registry slot so the next
        // link for this phone starts clean instead of inheriting a dead sid
        if (action === 'cancel' && data.ok) {
          ctx.waitUntil(registryDO(env).fetch('https://do/release', {
            method: 'POST',
            body: JSON.stringify({ sid }),
          }).catch(() => {}))
        }
        return json(data, r.status)
      } catch (e) {
        return json({ ok: false, error: 'relay unavailable' }, 503)
      }
    }

    return json({ ok: false, error: 'not_found', hint: '/health, /pair/start, /pair/state, /pair/claim, /pair/cancel' }, 404)
  },
}
