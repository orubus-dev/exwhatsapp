// SessionRegistry — ONE durable object that owns the phone→channel map.
//
// THE hammer fix. Before this class existed, every POST /pair/start minted a
// fresh sid, a fresh PairDO, a fresh Baileys socket with fresh credentials —
// and a fresh requestPairingCode IQ into WhatsApp. Any burst of taps (a
// spinner the user did not trust, a flaky moment on the relay, a retry after
// an error, the website and the app racing each other) opened several
// parallel pairing channels for the SAME number — exactly the behavior
// WhatsApp rate-limits accounts for.
//
// Now the registry is the single arbiter: one live channel per phone, period.
//   · a /begin for a phone with a live session returns THAT session — same
//     sid, same pin, same code — no matter how many times it is called, from
//     the app or the website, in parallel or in sequence;
//   · the session creation happens INSIDE the serialized begin(), so two
//     racing starts cannot both allocate;
//   · a rate-limited number is held in a cooldown instead of being re-opened
//     into the limit;
//   · /release (cancel + claim) frees the slot so the next link starts clean.
//
// Concurrency note: Durable Object input gates make the get→decide→put
// sequence atomic (no other request is delivered while storage ops are in
// flight and no non-storage await happens in between). The only non-storage
// await — the PairDO /start subrequest — runs AFTER the entry is saved, and
// by then every other /begin for this phone sees the entry and reuses it.

const LINK_TTL_MS = 10 * 60 * 1000        // matches PairDO's pairing window
const RATE_COOLDOWN_MS = 90 * 1000        // hold after a WhatsApp rate limit
const REFUSED_COOLDOWN_MS = 45 * 1000     // v0.2.5.4 — hold after a bad-request / not-registered
const START_INFLIGHT_MS = 45 * 1000       // a /start still in flight is trusted this long
const LIVE_PHASES = ['issuing', 'waiting', 'syncing', 'linked']

export class SessionRegistry {
  constructor(state, env) {
    this.state = state
    this.env = env
  }

  json(data, status = 200) {
    return new Response(JSON.stringify(data), {
      status,
      headers: { 'content-type': 'application/json', 'access-control-allow-origin': '*' },
    })
  }

  nz(v) { return v == null ? '' : String(v) }

  pairDO(sid) {
    return this.env.PAIR_DO.get(this.env.PAIR_DO.idFromName(`pair:${sid}`))
  }

  async fetch(req) {
    const url = new URL(req.url)
    const path = url.pathname
    if (req.method === 'OPTIONS') return this.json({ ok: true })

    if (path === '/begin' && req.method === 'POST') {
      const body = await req.json().catch(() => ({}))
      const phone = String(body.phone || '').replace(/[^0-9]/g, '')
      if (phone.length < 7 || phone.length > 15) return this.json({ ok: false, error: 'bad phone' }, 400)
      return this.json(await this.begin(phone))
    }

    if (path === '/release' && req.method === 'POST') {
      const body = await req.json().catch(() => ({}))
      const sid = String(body.sid || '').replace(/[^0-9a-f]/g, '')
      if (sid) await this.release(sid)
      return this.json({ ok: true })
    }

    return this.json({ ok: false, error: 'not_found' }, 404)
  }

  async release(sid) {
    const phone = await this.state.storage.get(`sid:${sid}`)
    if (!phone) return
    const entry = await this.state.storage.get(`phone:${phone}`)
    // only drop it if it still points at the session being released —
    // a newer session for the same phone must survive
    if (entry && entry.sid === sid) await this.state.storage.delete(`phone:${phone}`)
    await this.state.storage.delete(`sid:${sid}`)
  }

  async begin(phone) {
    const entry = await this.state.storage.get(`phone:${phone}`)

    // ---- a rate-limited number cools down: no socket, no IQ, no hammer ----
    if (entry && entry.rateLimitedUntil && Date.now() < entry.rateLimitedUntil) {
      const waitS = Math.max(1, Math.ceil((entry.rateLimitedUntil - Date.now()) / 1000))
      return {
        ok: false,
        reused: true,
        phase: 'failed',
        sid: entry.sid,
        code: '',
        error: `WhatsApp is rate-limiting pairing requests for this number — wait ${waitS}s, then get a new code`,
        rateLimited: true,
        retryAfter: waitS,
      }
    }

    if (entry && Date.now() - entry.createdAt < LINK_TTL_MS) {
      // ---- start still in flight: trust the entry, never probe the pair DO.
      // A /state probe can OUTRUN the in-flight /start (delivery order between
      // two DOs is not guaranteed), read phase 'new' on a channel that is
      // about to exist, and wrongly allocate a second one — the exact race
      // this flag closes.
      if (entry.started === false && Date.now() - entry.createdAt < START_INFLIGHT_MS) {
        return {
          ok: true,
          reused: true,
          pending: true,
          sid: entry.sid,
          pin: entry.pin,
          phase: 'issuing',
          code: '',
          error: '',
          phone,
        }
      }
      // ---- live session → reuse it, whatever called us and however often --
      let st = null
      try {
        const r = await this.pairDO(entry.sid).fetch('https://do/state', { method: 'GET' })
        st = await r.json().catch(() => null)
      } catch (e) { st = null }
      const phase = st ? String(st.phase || 'new') : 'new'
      if (LIVE_PHASES.includes(phase)) {
        return {
          ok: true,
          reused: true,
          sid: entry.sid,
          pin: entry.pin,
          phase,
          code: this.nz(st && st.code),
          error: '',
          phone,
        }
      }
      // ---- dead session: remember WHY it died before releasing the slot ---
      const errText = `${this.nz(st && st.error)} ${this.nz(st && st.pairError)}`.trim()
      await this.release(entry.sid)
      if (/rate|overlimit|too many/i.test(errText)) {
        await this.state.storage.put(`phone:${phone}`, {
          sid: entry.sid,
          pin: entry.pin,
          createdAt: entry.createdAt,
          rateLimitedUntil: Date.now() + RATE_COOLDOWN_MS,
        })
        return {
          ok: false,
          reused: true,
          phase: 'failed',
          code: '',
          error: 'WhatsApp is rate-limiting pairing requests for this number — wait ~90s, then get a new code',
          rateLimited: true,
          retryAfter: Math.ceil(RATE_COOLDOWN_MS / 1000),
        }
      }
      // v0.2.5.4 — a REFUSED number (bad-request / not-registered) cools down
      // too, just shorter. Before this branch every panicked re-tap minted a
      // fresh sid with FRESH credentials and fired another pairing IQ — the
      // credentials churn is what actually pushed the account into
      // rate-overlimit. 45s of held breath, same sid and error returned, no
      // new WhatsApp traffic.
      if (/bad-request|not-registered|not registered/i.test(errText)) {
        await this.state.storage.put(`phone:${phone}`, {
          sid: entry.sid,
          pin: entry.pin,
          createdAt: entry.createdAt,
          rateLimitedUntil: Date.now() + REFUSED_COOLDOWN_MS,
        })
        return {
          ok: false,
          reused: true,
          phase: 'failed',
          sid: entry.sid,
          code: '',
          error: 'That number is not registered on WhatsApp',
          refused: true,
          retryAfter: Math.ceil(REFUSED_COOLDOWN_MS / 1000),
        }
      }
    } else if (entry) {
      // stale entry (older than the pairing window itself)
      await this.release(entry.sid)
    }

    // ---- fresh session: allocate + create it while still serialized ------
    const sid = crypto.randomUUID().replace(/-/g, '').slice(0, 16)
    const pin = String(Math.floor(100000 + Math.random() * 900000))
    // started:false marks the window where this /start is still in flight —
    // concurrent begins for the same phone return THIS entry untouched
    await this.state.storage.put(`phone:${phone}`, { sid, pin, createdAt: Date.now(), started: false })
    await this.state.storage.put(`sid:${sid}`, phone)
    try {
      const r = await this.pairDO(sid).fetch('https://do/start', {
        method: 'POST',
        body: JSON.stringify({ phone, pin }),
      })
      const st = await r.json().catch(() => null)
      if (!st) throw new Error('pair channel did not answer')
      // the channel exists now — later begins probe its real state
      await this.state.storage.put(`phone:${phone}`, { sid, pin, createdAt: Date.now(), started: true })
      return {
        ok: st.ok !== false,
        reused: false,
        sid,
        pin,
        phase: this.nz(st.phase) || 'issuing',
        code: this.nz(st.code),
        error: this.nz(st.error),
        phone,
      }
    } catch (e) {
      // the channel never came up — free the slot so a retry allocates fresh
      await this.release(sid)
      return { ok: false, reused: false, sid: '', pin: '', phase: 'failed', code: '', error: (e && e.message) || 'channel start failed', phone }
    }
  }
}
