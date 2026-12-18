// PairDO — one linking session per Durable Object.
//
// This is the fix for "wrong code / unable to connect": the WhatsApp
// companion connection lives HERE, on the relay, not inside the app. The
// user opens the login page, the server connects to WhatsApp's edge and
// requests the pairing code for their number; the user leaves the app (or
// the browser), types the code into WhatsApp → Linked devices, and the
// handshake completes against this socket — which never slept, never got
// frozen by Doze, never lost its data connection.
//
// When the link is accepted, the DO exports the finished session in exwa's
// native Creds format (noise/identity/prekey hex — the exact shape the Rust
// core persists) for one device. Opt-in retries retain only sealed bytes. After
// the export the socket is closed so the app takes the device slot without
// a conflict.
import { seal, saveTransfer, resume, validSecret } from './resume.js'
import makeWASocket, {
  initAuthCreds,
  makeCacheableSignalKeyStore,
  Browsers,
  DisconnectReason,
  proto,
} from 'baileys'

// v0.2.5.4 — phases a spent channel may never be re-armed from. Before this
// set existed, a bad-request failure left phase='failed' and BOTH the 3s
// ensureSocket timer and the close-path reconnect kept calling
// issuePairingCode(), firing pairing IQ after pairing IQ into a closed door
// until WhatsApp answered rate-overlimit — the relay was the hammer.
// A pairing socket handles account identifiers, credentials and plaintext.
// Keep third-party request, event and error logging off on every runtime.
const silentLogger = {
  level: 'silent', child() { return this },
  trace() {}, debug() {}, info() {}, warn() {}, error() {}, fatal() {},
}
const TERMINAL_PHASES = ['failed', 'expired', 'canceled', 'complete', 'claimed', 'claiming', 'linked', 'syncing']
// the pairing IQ is only legal once the server has engaged the device — the
// QR (pair-device IQ) stage is that signal. `open` NEVER fires for an
// unregistered socket (the passive IQ it waits on gets no reply), and an IQ
// sent 0ms after the QR stage gets bad-request — the edge needs ~2s to
// provision the companion. This is the botexcalibur recipe verbatim.
const QR_STAGE_SETTLE_MS = 2000
const QR_STAGE_WAIT_MS = 20000
// hard ceiling of real requestPairingCode calls per channel — re-arming the
// same credentials over and over is exactly what earns a rate limit
const MAX_PAIR_IQS = 4

const LINK_TTL_MS = 10 * 60 * 1000    // pairing window — codes and retries live this long
const CLAIM_TTL_MS = 30 * 60 * 1000   // a linked-but-unclaimed session dies after this
// v0.2.6 — the reuse window matches WhatsApp's real code lifetime (~90s), not
// a guess. A short window made every re-tap past 45s burn a fresh pairing IQ
// for the SAME number — the exact behavior that earns rate limits.
const CODE_GRACE_MS = 90 * 1000       // reuse an existing code instead of re-requesting
const HISTORY_SYNC_MAX_MS = 5 * 60 * 1000 // bounded ceiling if WhatsApp stalls history

export class PairDO {
  constructor(state, env) {
    this.storage = state.storage
    this.diagnostic = typeof env?.onStage === 'function' ? env.onStage : () => {}
    this.accepted = false
    // An evicted object has no live socket or claim authority. Never leave
    // orphaned material in storage, or revive a channel from a phone number.
    state.blockConcurrencyWhile(async () => {
      const retry=await this.storage.get('retry')
      if(retry && retry.deadline>Date.now()) {
        this.phase='claimed'
        await this.storage.setAlarm(retry.deadline)
      } else if (retry || await this.storage.get('active')) {
        await this.storage.deleteAll()
        this.phase = 'expired'
      }
    })
    this.sock = null
    this.creds = null
    this.phone = null
    this.pin = null
    this.code = null
    this.codeAt = 0
    this.pairing = false
    this.pairError = null
    this.phase = 'new' // new → issuing → waiting → linked → claimed | failed | expired | canceled
    this.conn = 'disconnected'
    this.jid = null
    this.lid = null
    this.name = null
    this.startedAt = null
    this.linkedAt = null
    this.error = null
    this.starting = false
    this.disconnecting = false
    this.closeAttempts = 0
    this.issueRounds = 0
    this.events = []
    this.historyStartedAt = null
    this.lastHistoryAt = null
    this.syncRestarts = 0
    this.historyTimer = null
    this.historyWrite = Promise.resolve()
    this.historyProgress = 0
    this.historyError = false
    this.historyPartial = false
    this.historyBytes = 0
    this.historyCount = 0
    this.finishing = false
    this.pairIqs = 0
    this.lastIqAt = 0
    this.qrStageAt = 0
  }

  // ---------- helpers ----------

  log(type, note) {
    this.events.push({ ts: Date.now(), type, note: String(note || '').slice(0, 160) })
    while (this.events.length > 40) this.events.shift()
  }

  makeAuth() {
    const self = this
    const store = {
      async get(type, ids) {
        const out = {}
        for (const id of ids) {
          const v = await self.storage.get(`key:${type}:${id}`)
          if (v !== undefined) out[id] = v
        }
        return out
      },
      async set(data) {
        if (self.disconnecting) return
        const ops = []
        for (const type of Object.keys(data)) {
          for (const [id, value] of Object.entries(data[type])) {
            ops.push(self.storage.put(`key:${type}:${id}`, value))
          }
        }
        if (ops.length) await Promise.all(ops)
      },
    }
    const keys = makeCacheableSignalKeyStore(store, silentLogger)
    return { creds: this.creds, keys }
  }

  json(data, status = 200) {
    return new Response(JSON.stringify(data), { status, headers: { 'content-type': 'application/json', 'access-control-allow-origin': '*' } })
  }

  // v0.2.5.1 — every field Android's org.json reads with optString() must be
  // a STRING, never JSON null: optString() turns null into the literal text
  // "null", which the app then displayed as the pairing code. All optional
  // fields leave this class as '' instead of null.
  nz(v) { return v == null ? '' : String(v) }

  snapshot() {
    const now = Date.now()
    let expiresAt = null
    if (this.phase === 'linked' && this.linkedAt) expiresAt = this.linkedAt + CLAIM_TTL_MS
    else if (this.phase === 'syncing' && this.historyStartedAt) expiresAt = this.historyStartedAt + HISTORY_SYNC_MAX_MS
    else if ((this.phase === 'waiting' || this.phase === 'issuing') && this.startedAt) expiresAt = this.startedAt + LINK_TTL_MS
    return {
      ok: true,
      phase: this.phase,
      code: this.phase === 'waiting' && now - this.codeAt < CODE_GRACE_MS ? this.nz(this.code) : '',
      codeExpired: !!this.code && this.phase === 'waiting' && now - this.codeAt >= CODE_GRACE_MS,
      error: this.nz(this.error),
      pairError: this.pairError ? 'Pairing could not complete' : '',
      phone: this.nz(this.phone),
      jid: this.nz(this.jid),
      name: this.nz(this.name),
      conn: this.nz(this.conn),
      ts: now,
      expiresAt: this.code && this.phase === 'waiting' ? this.codeAt + CODE_GRACE_MS : expiresAt,
      historyMessages: this.historyCount,
      historyProgress: this.historyProgress || 0,
    }
  }

  /**
   * poll until the registration (QR / pair-device) stage is live — the one
   * server-driven readiness signal an unregistered companion ever emits.
   */
  async waitUntilQrStage(ms) {
    const deadline = Date.now() + ms
    while (Date.now() < deadline) {
      if (TERMINAL_PHASES.includes(this.phase)) return false
      if (this.qrStageAt) return true
      if (!this.sock && !this.starting) await this.ensureSocket()
      await new Promise((r) => setTimeout(r, 500))
    }
    return !!this.qrStageAt
  }

  async issuePairingCode() {
    // v0.2.5.4 — the re-arm hole. Every entry point (qr hook, ensureSocket
    // timer, /start) funnels here; a spent or terminal channel must return
    // before ANY of them can fire another IQ.
    if (this.pairing || this.code || this.accepted) return
    if (!this.sock || this.creds?.registered || !this.phone) return
    if (TERMINAL_PHASES.includes(this.phase)) return
    if (this.pairIqs >= MAX_PAIR_IQS) {
      this.phase = 'failed'
      this.error = 'WhatsApp did not issue a pairing code — the channel spent its attempts, start a new link'
      this.log('failed', this.error)
      return
    }
    this.pairing = true
    this.phase = 'issuing'
    this.pairError = null
    try {
      // v0.2.5.4 — THE bad-request fix. The old code sent the very first
      // requestPairingCode ~300ms after the QR stage — 0ms of settle. The
      // edge answers an IQ from a not-yet-provisioned companion with
      // bad-request, which surfaced as "That number is not registered on
      // WhatsApp" for perfectly valid numbers. botexcalibur.pages.dev waits
      // 2s at this exact stage and never misses; we now (a) wait for the QR
      // stage itself — the one readiness signal an unregistered socket ever
      // emits, conn stays 'connecting' until registration completes — and
      // (b) settle 2s past it before the first IQ.
      const staged = await this.waitUntilQrStage(QR_STAGE_WAIT_MS)
      if (TERMINAL_PHASES.includes(this.phase) || this.accepted) return
      if (!staged) {
        if (this.issueRounds < 2 && this.pairIqs < MAX_PAIR_IQS) {
          this.issueRounds++
          this.log('pair_code_deferred', 'registration stage never arrived — scheduling another round')
          setTimeout(() => this.issuePairingCode().catch((e) => this.log('pair_code_error', e && e.message)), 8000)
        } else {
          this.phase = 'failed'
          this.error = 'The channel to WhatsApp never reached the registration stage — start a new link'
          this.log('failed', this.error)
        }
        return
      }
      const sinceQr = Date.now() - this.qrStageAt
      if (sinceQr < QR_STAGE_SETTLE_MS) {
        await new Promise((r) => setTimeout(r, QR_STAGE_SETTLE_MS - sinceQr))
      }
      if (TERMINAL_PHASES.includes(this.phase) || this.accepted) return
      this.log('pair_code_request', 'registration stage settled — requesting phone pairing code from WhatsApp')
      // v0.2.5.2 — every attempt waits its turn; a dead socket is
      // re-established between attempts instead of burning requests into a
      // closed wire. v0.2.5.4 — 3 real attempts per round, all counted in
      // pairIqs, spaced so a burst can never stack.
      for (let i = 0; i < 3 && !this.code; i++) {
        if (i > 0) {
          await new Promise((r) => setTimeout(r, 2500))
          if (!this.sock) {
            if (!this.starting) await this.ensureSocket()
            if (!this.sock) continue
          }
        }
        if (TERMINAL_PHASES.includes(this.phase)) return
        if (this.pairIqs >= MAX_PAIR_IQS) break
        const sinceLast = Date.now() - this.lastIqAt
        if (this.lastIqAt && sinceLast < 8000) {
          await new Promise((r) => setTimeout(r, 8000 - sinceLast))
        }
        if (TERMINAL_PHASES.includes(this.phase) || this.accepted || !this.sock || this.creds?.registered) return
        // A replacement socket needs its own registration challenge and settle time.
        if (!this.qrStageAt || Date.now() - this.qrStageAt < QR_STAGE_SETTLE_MS) continue
        this.pairIqs++
        this.lastIqAt = Date.now()
        try {
          const issuer = this.sock
          const code = await issuer.requestPairingCode(this.phone)
          if (this.sock !== issuer || this.accepted || TERMINAL_PHASES.includes(this.phase)) return
          if (code) {
            this.code = code
            this.codeAt = Date.now()
            this.phase = 'waiting'
            this.pairError = null
            this.diagnostic('code-issued')
            this.log('pair_code', 'pairing code issued by WhatsApp')
            break
          }
          this.pairError = 'WhatsApp did not issue a pairing code'
          this.log('pair_code_error', 'empty resolve')
        } catch (e) {
          if (TERMINAL_PHASES.includes(this.phase) || this.accepted) return
          this.diagnostic('code-request-failed', e?.output?.statusCode)
          this.pairError = e && e.message ? e.message : String(e)
          this.log('pair_code_error', this.pairError)
          // rate-overlimit / not-registered / bad-request are hard nos —
          // retrying only widens the cooldown. On a fully OPEN channel a
          // bad-request genuinely means the number is malformed or absent.
          if (/rate-overlimit|not-registered|conflict|too many|blocked|bad-request/i.test(this.pairError)) {
            this.phase = 'failed'
            this.error = /rate-overlimit|too many/i.test(this.pairError)
              ? 'WhatsApp is rate-limiting pairing requests for this number — wait a few minutes, then get a new code'
              : this.pairError.includes('not-registered') || this.pairError.includes('bad-request')
                ? 'That number is not registered on WhatsApp'
                : 'WhatsApp refused the pairing request'
            this.log('failed', this.error)
            return
          }
        }
      }
      if (!this.code && this.phase === 'issuing') {
        // the socket may have spent every attempt still mid-handshake — give
        // the issuing two bounded extra rounds before declaring failure
        if (this.issueRounds < 2 && this.pairIqs < MAX_PAIR_IQS) {
          this.issueRounds++
          this.log('pair_code_retry', `scheduling pairing round ${this.issueRounds + 1}`)
          setTimeout(() => this.issuePairingCode().catch((e) => this.log('pair_code_error', e && e.message)), 8000)
        } else {
          this.phase = 'failed'
          this.error = 'WhatsApp did not issue a pairing code'
          this.log('failed', this.error)
        }
      }
    } finally {
      this.pairing = false
    }
  }

  // ---------- socket lifecycle ----------

  async ensureSocket() {
    if (this.starting || this.disconnecting || this.sock) return
    if (TERMINAL_PHASES.includes(this.phase) && this.phase !== 'syncing') return
    this.starting = true
    try {
      // A registration challenge belongs to exactly one transport.
      this.qrStageAt = 0
      if (!this.creds) this.creds = initAuthCreds()
      const sock = makeWASocket({
        auth: this.makeAuth(),
        logger: {
          ...silentLogger,
          error: (entry, label) => {
            if (label === "unexpected error in 'handling notification'") {
              this.diagnostic('notification-failed', entry?.err?.output?.statusCode)
            }
          },
          info: (entry, label) => {
            if (label === 'error in pairing') this.diagnostic('acceptance-failed')
          },
        },
        // v0.2.5.4 — the fingerprint of the proven reference implementation
        // (botexcalibur.pages.dev links reliably with this exact browser on
        // the same Workers runtime); macOS('Desktop') drew bad-requests.
        browser: Browsers.ubuntu('Chrome'),
        connectTimeoutMs: 60000,
        defaultQueryTimeoutMs: 60000,
        keepAliveIntervalMs: 25000,
        markOnlineOnConnect: true,
        syncFullHistory: true,
        emitOwnEvents: false,
        printQRInTerminal: false,
      })
      this.sock = sock
      this.disconnecting = false
      // The local runner reports only the stage, never the notification.
      sock.ws?.on?.('CB:notification,type:link_code_companion_reg', () => {
        if (this.sock === sock && !this.disconnecting) this.diagnostic('phone-confirmation-received')
      })
      sock.ev.on('connection.update', (u) => {
        if (this.sock !== sock || this.disconnecting) return
        this.onConnectionUpdate(u).catch(() => this.log('connection_error', 'update failed'))
      })
      // Pairing-code issuance is driven by the server socket lifecycle, not
      // by the presence of a QR update (which is not guaranteed in code mode).
      // v0.2.5.4 — only live pairing phases may re-arm; a failed channel
      // respawned from the alarm loop must NEVER issue another IQ.
      if (!TERMINAL_PHASES.includes(this.phase)) {
        setTimeout(() => this.issuePairingCode().catch((e) => this.log('pair_code_error', e && e.message)), 3000)
      }
      sock.ev.on('creds.update', (update) => {
        if (this.sock !== sock || this.disconnecting) return
        Object.assign(this.creds, update)
        if (update.registered) this.diagnostic('registration-acknowledged')
      })
      // Keep the same ordered write queue for history and messages that
      // arrive during the gap before the on-device socket takes ownership.
      const enqueue = (data) => {
        if (this.sock !== sock || !['syncing', 'linked'].includes(this.phase)) return
        this.lastHistoryAt = Date.now()
        this.historyWrite = this.historyWrite.then(() => this.storeHistoryBatch(data))
          .catch(() => { this.historyError = true })
        if (this.phase === 'syncing' && !this.finishing) this.scheduleHistoryFinish(22000)
      }
      sock.ev.on('messaging-history.set', enqueue)
      sock.ev.on('messages.upsert', ({ messages }) => {
        const visible = messages?.filter(m => m.message && !m.message.protocolMessage)
        if (visible?.length) enqueue({ messages: visible })
      })
    } catch (e) {
      this.error = 'Pairing connection closed. Try again shortly.'
      this.log('socket_error', e && e.message)
      this.phase = 'failed'
    } finally {
      this.starting = false
    }
    try { await this.storage.setAlarm(Date.now() + 30000) } catch (e) {}
  }


  numberValue(value) {
    if (typeof value === 'number') return value
    if (typeof value === 'string') return Number(value) || 0
    if (value && typeof value === 'object' && Number.isFinite(Number(value.low))) {
      return (Number(value.high || 0) * 4294967296) + (Number(value.low) >>> 0)
    }
    return 0
  }

  timestampMillis(value) {
    const n = this.numberValue(value)
    if (!n) return 0
    return n > 1000000000000 ? n : n * 1000
  }

  scheduleHistoryFinish(delayMs = 10000) {
    if (this.historyTimer) clearTimeout(this.historyTimer)
    this.historyTimer = setTimeout(() => {
      this.finishHistorySync('history stream settled').catch((e) => {
        this.log('history_finish_error', e && e.message)
      })
    }, delayMs)
  }

  async storeHistoryBatch(data) {
    const chats = (Array.isArray(data.chats) ? data.chats : [])
      .map((chat) => ({
        id: String(chat.id || ''),
        name: String(chat.displayName || chat.name || chat.subject || chat.notify || ''),
        ts: this.timestampMillis(chat.conversationTimestamp || chat.lastMessageRecvTimestamp),
        unread: Math.max(0, this.numberValue(chat.unreadCount)),
        muted: this.timestampMillis(chat.muteEndTime) > Date.now(),
        pinned: typeof chat.pinned === 'boolean'
          ? chat.pinned
          : this.numberValue(chat.pinned) !== 0,
        archived: Boolean(chat.archived),
        favorite: false,
      }))
      .filter((chat) => chat.id)

    const contacts = (Array.isArray(data.contacts) ? data.contacts : [])
      .map((contact) => ({
        id: String(contact.id || ''),
        name: String(contact.name || contact.notify || contact.verifiedName || contact.pushName || contact.username || ''),
      }))
      .filter((contact) => contact.id && contact.name)

    // Bound both storage values and the single Android WebSocket frame.
    // Report any omissions explicitly instead of claiming a complete import.
    const maxBytes = 10 * 1024 * 1024
    const maxBatch = 256 * 1024
    let next = Number(await this.storage.get('history:next') || 0)
    let batch = { chats: [], contacts: [], messages: [], aliases: [] }
    let size = 0
    const flush = async () => {
      if (!size) return
      const key = `history:batch:${String(next++).padStart(8, '0')}`
      await this.storage.put(key, batch)
      this.historyCount += batch.messages.length
      batch = { chats: [], contacts: [], messages: [], aliases: [] }
      size = 0
    }
    const append = async (field, value) => {
      const bytes = Buffer.byteLength(JSON.stringify(value)) + 1
      if (bytes > maxBatch || this.historyBytes + bytes > maxBytes) {
        this.historyPartial = true
        return
      }
      if (size + bytes > maxBatch) await flush()
      batch[field].push(value)
      size += bytes
      this.historyBytes += bytes
    }
    // Preserve only explicit identity pairs. Never turn a numeric LID into a phone number.
    const pairs = new Map()
    const remember = (lid, pn) => {
      if (typeof lid !== 'string' || typeof pn !== 'string') return
      if (/^\d{1,20}@lid$/.test(lid) && /^[1-9]\d{6,14}@s\.whatsapp\.net$/.test(pn)) {
        pairs.set(lid, pn)
      }
    }
    if (Array.isArray(data.lidPnMappings)) {
      for (const { lid, pn } of data.lidPnMappings) remember(lid, pn)
    }
    if (Array.isArray(data.chats)) {
      for (const c of data.chats) {
        remember(c.id, c.pnJid)
        remember(c.lidJid, c.id)
      }
    }
    if (Array.isArray(data.contacts)) {
      for (const c of data.contacts) {
        remember(c.id, c.phoneNumber)
        remember(c.lid, c.id)
      }
    }
    for (const pair of pairs) await append('aliases', pair)
    for (const chat of chats) await append('chats', chat)
    for (const contact of contacts) await append('contacts', contact)
    for (const message of data.messages || []) {
      let encoded
      try {
        encoded = Buffer.from(proto.WebMessageInfo.encode(message).finish()).toString('base64')
      } catch {
        this.historyPartial = true
        continue
      }
      await append('messages', encoded)
    }
    await flush()
    await this.storage.put('history:next', next)
    this.historyProgress = Math.max(this.historyProgress, Number(data.progress || 0))
  }

  async exportHistory() {
    const listed = await this.storage.list({ prefix: 'history:batch:' })
    const history = { chats: [], contacts: [], messages: [], phoneAliases: {}, batches: listed.size, partial: this.historyPartial }
    let index = 0
    for (const [key, batch] of listed) {
      if (key !== `history:batch:${String(index++).padStart(8, '0')}`) throw Error('Incomplete history')
      for (const [lid, pn] of batch.aliases || []) history.phoneAliases[lid] = pn
      history.chats.push(...batch.chats)
      history.contacts.push(...batch.contacts)
      history.messages.push(...batch.messages)
    }
    if (index !== (await this.storage.get('history:next') || 0) || history.messages.length !== this.historyCount)
      throw Error('Incomplete history')
    return history
  }

  async finishHistorySync(reason) {
    if (this.phase !== 'syncing' || this.finishing) return
    this.finishing = true
    clearTimeout(this.historyTimer)
    // Remain connected while waiting for the app. The exclusive claim
    // freezes the queue and closes the socket before Android takes over.
    await this.historyWrite
    if (this.phase !== 'syncing') return
    if (this.historyError) {
      this.phase = 'failed'
      this.error = 'History storage failed. Please retry linking.'
      await this.wipe()
      return
    }
    this.phase = 'linked'
    this.linkedAt = Date.now()
    this.log('history_ready', reason)
    await this.storage.setAlarm(this.linkedAt + CLAIM_TTL_MS)
  }

  async onConnectionUpdate(u) {
    const { connection, lastDisconnect } = u
    if (u.isNewLogin) {
      this.accepted = true
      this.code = null
      this.diagnostic('accepted')
    }
    if (u.qr) {
      // the server pushed the pair-device IQ — the registration stage is
      // live; the settle clock for the pairing IQ starts here
      this.qrStageAt = Date.now()
    }
    if (u.qr && !this.creds.registered && this.phone && !this.code && !this.pairing) {
      this.log('qr_stage', 'WhatsApp QR stage observed; requesting phone pairing code')
      await this.issuePairingCode()
    }
    if (connection === 'connecting') this.conn = 'connecting'
    if (connection === 'open') {
      this.diagnostic('connected')
      this.conn = 'open'
      const me = this.sock?.user || {}
      this.jid = me.id || this.creds?.me?.id || null
      this.lid = me.lid || this.creds?.me?.lid || null
      this.name = me.name || me.vname || me.notify || this.creds?.me?.name || null
      this.linkedAt = Date.now()
      this.historyStartedAt ??= Date.now()
      this.lastHistoryAt = Date.now()
      this.code = null
      this.pairError = null
      // Hold the claim until the message history stream settles: the phone
      // keeps this server as its linked companion while WhatsApp streams the
      // full history (chats, contacts, messages). Only when the stream is
      // complete does the session become claimable, credentials AND history
      // travel together, and the app reconnects already fully synced.
      this.phase = 'syncing'
      this.error = null
      this.log('linked', `linked as ${this.jid || 'unknown'} — holding the channel for message history`)
      // Floor: an account with little or no history may never emit a batch —
      // finish anyway so the claim is never blocked longer than the floor.
      this.scheduleHistoryFinish(45000)
      try { await this.storage.setAlarm(Date.now() + 45000) } catch (e) {}
    }
    if (connection === 'close') {
      const statusCode = lastDisconnect?.error?.output?.statusCode
      const errMsg = lastDisconnect?.error?.message || lastDisconnect?.error?.output?.payload?.message
      this.conn = 'closed'
      this.sock = null
      this.qrStageAt = 0
      this.diagnostic('socket-closed', statusCode)
      this.log('conn_close', `code=${statusCode} msg=${errMsg}`)
      if (this.disconnecting) return
      if (statusCode === DisconnectReason.loggedOut) {
        this.phase = 'failed'
        this.error = 'device logged out during pairing'
        await this.wipe()
        return
      }
      if (this.phase === 'linked') {
        this.historyPartial = true
        return
      }
      // A drop mid-history-sync resumes the SAME sync on reconnect — the
      // captured batches stay in storage and the counter just keeps going.
      if (this.phase === 'syncing') {
        clearTimeout(this.historyTimer)
        if (this.syncRestarts < 4) {
          this.syncRestarts++
          this.log('reconnect', `channel dropped during history sync (code ${statusCode ?? '?'}), resuming`)
          setTimeout(() => { if (this.phase === 'syncing' && !this.finishing) this.ensureSocket().catch(() => {}) }, 3000)
        } else {
          this.historyPartial = true
          await this.finishHistorySync('history sync restarts exhausted')
        }
        return
      }
      // The code is bound to the socket that requested it. Never silently
      // replace it while a user is pasting it in the primary app. The normal
      // post-acceptance restart keeps the same identity and requests no code.
      if (this.phase === 'waiting' && !this.accepted && !this.creds?.account &&
          !this.creds?.registered && statusCode !== DisconnectReason.restartRequired) {
        this.phase = 'expired'
        this.error = 'Pairing connection closed. Request a fresh code.'
        await this.wipe()
        return
      }
      if (this.creds?.account || this.creds?.registered) this.accepted = true
      if (this.closeAttempts < 6) {
        this.closeAttempts++
        this.code = null
        this.log('reconnect', `channel dropped (code ${statusCode ?? '?'}), re-establishing`)
        setTimeout(() => {
          if (!this.disconnecting && !this.sock && !TERMINAL_PHASES.includes(this.phase)) {
            this.ensureSocket().catch(() => {})
          }
        }, this.accepted ? 500 : 3000)
      } else {
        this.phase = 'failed'
        this.error = `connection dropped ${this.closeAttempts} times — start a new link`
        this.log('failed', this.error)
      }
    }
  }

  async wipe() {
    this.disconnecting = true
    this.conn = 'disconnected'
    this.code = null
    try { if (this.sock) await this.sock.end(undefined) } catch (e) {}
    this.sock = null
    clearTimeout(this.historyTimer)
    this.creds = this.pin = this.phone = this.jid = this.lid = this.name = null
    this.events = []
    await this.historyWrite
    await this.storage.deleteAll()
  }

  async alarm() {
    const now = Date.now()
    if (this.phase === 'new') { await this.wipe(); return }
    if (this.phase === 'linked' && this.linkedAt && now - this.linkedAt >= CLAIM_TTL_MS) {
      this.phase = 'expired'
      this.error = 'linked session expired unclaimed'
      await this.wipe()
      return
    }
    if (this.phase === 'syncing' && this.historyStartedAt) {
      if (now - this.historyStartedAt > HISTORY_SYNC_MAX_MS) {
        await this.finishHistorySync('history sync time limit')
        return
      }
      // Durable fallback for the in-memory settle timer: if no batch has
      // arrived for 75s the stream is done (or the device is stuck).
      if (now - (this.lastHistoryAt || this.historyStartedAt) > 75000) {
        await this.finishHistorySync('history stream quiet')
        return
      }
    }
    if ((this.phase === 'waiting' || this.phase === 'issuing') && this.startedAt && now - this.startedAt > LINK_TTL_MS) {
      this.phase = 'expired'
      this.error = 'pairing window expired — start a new link'
      await this.wipe()
      return
    }
    if (this.phase === 'claiming') {
      await this.storage.setAlarm(now+30000)
      return
    }
    if (this.phase === 'claimed') {
      const h=await this.storage.get('retry')
      if(h && now<h.deadline){await this.storage.setAlarm(h.deadline);return}
    }
    if (this.phase === 'claimed' || this.phase === 'complete' || this.phase === 'canceled') {
      await this.wipe()
      return
    }
    if (this.phase === 'failed' || this.phase === 'expired') {
      await this.wipe()
      return
    }
    // keep reviving the channel while a link is in flight
    if ((this.phase === 'waiting' || this.phase === 'issuing') && !this.sock && !this.starting) {
      await this.ensureSocket()
    }
    try { await this.storage.setAlarm(Date.now() + 30000) } catch (e) {}
  }

  // ---------- session export (exwa native Creds format) ----------

  hexOf(v) {
    if (v == null) return ''
    if (typeof v === 'string') {
      if (/^[0-9a-fA-F]{64}$/.test(v)) return v.toLowerCase()
      try { return Buffer.from(v, 'base64').toString('hex') } catch (e) { return '' }
    }
    if (v instanceof Uint8Array) return Buffer.from(v.buffer, v.byteOffset, v.byteLength).toString('hex')
    if (v && v.type === 'Buffer' && Array.isArray(v.data)) return Buffer.from(v.data).toString('hex')
    if (typeof v === 'object' && typeof v.length === 'number') {
      try { return Buffer.from(Object.values(v)).toString('hex') } catch (e) { return '' }
    }
    return ''
  }

  async nextPreKeyId() {
    let max = 0
    try {
      const list = await this.storage.list({ prefix: 'key:pre-key:' })
      for (const name of list.keys()) {
        const n = parseInt(name.slice('key:pre-key:'.length), 10)
        if (Number.isFinite(n) && n > max) max = n
      }
    } catch { throw Error('Key storage unavailable') }
    return max + 1
  }

  /**
   * One-time prekeys the relay generated at registration.
   *
   * SYNC-CRITICAL: WhatsApp encrypts every inbound PreKeyMessage (first
   * message from a contact, server re-encrypts on retry, sender-key
   * distributions, history sync delivery) to ONE of the device's registered
   * one-time prekeys. Those private keys live in this DO's signal store —
   * if they are not handed to the app, every such message is undecryptable
   * there ("messages don't come"). The signed prekey rides the normal
   * export; these must be listed under `prekeys: [{id, private-hex}]`.
   * Values arrive from libsignal as {publicKey, privateKey} byte arrays
   * (older builds: base64 strings) — hexOf normalizes all shapes.
   */
  async exportPreKeys() {
    const out = []
    try {
      const list = await this.storage.list({ prefix: 'key:pre-key:' })
      for (const name of list.keys()) {
        const id = parseInt(name.slice('key:pre-key:'.length), 10)
        if (!Number.isFinite(id) || id <= 0) continue
        const v = await this.storage.get(name)
        if (v == null) continue
        // resolve the private key material: {publicKey, privateKey} pairs
        // (rust libsignal), {private: ...} (older), or the value itself is
        // the serialized key (Buffer-json / base64 / hex / plain array-ish)
        let raw
        if (v && typeof v === 'object' && !Array.isArray(v)) {
          if ('privateKey' in v) raw = v.privateKey
          else if ('private' in v) raw = v.private
          else raw = v
        } else {
          raw = v
        }
        const priv = this.hexOf(raw)
        if (priv && priv.length === 64) out.push({ id, private: priv })
      }
    } catch (e) {
      throw Error('Key storage unavailable')
    }
    out.sort((a, b) => a.id - b.id)
    return out
  }

  async exportCreds() {
    const c = this.creds
    if (!c) return { error: 'no creds' }
    const noiseKey = this.hexOf(c.noiseKey?.private)
    const eph = this.hexOf(c.pairingEphemeralKeyPair?.private)
    const identity = this.hexOf(c.signedIdentityKey?.private)
    const prePriv = this.hexOf(c.signedPreKey?.keyPair?.private)
    const preSig = this.hexOf(c.signedPreKey?.signature)
    for (const [label, v] of [['noise_key', noiseKey], ['pairing_ephemeral', eph], ['signed_identity', identity], ['signed_prekey.private', prePriv], ['signed_prekey.signature', preSig]]) {
      if (!v) return { error: `export failed: ${label} missing` }
    }
    const adv = typeof c.advSecretKey === 'string' ? c.advSecretKey : Buffer.from(c.advSecretKey || '').toString('base64')
    const me = {
      id: this.jid || c.me?.id || '',
      name: this.name || c.me?.name || '',
      lid: this.lid || c.me?.lid || '',
    }
    if (!me.id || !me.id.includes('@s.whatsapp.net')) return { error: 'export failed: no account jid — link never completed' }
    return {
      noise_key: noiseKey,
      pairing_ephemeral: eph,
      signed_identity: identity,
      device_identity: c.account?.deviceSignature?.length && c.account?.accountSignatureKey?.length
        ? Buffer.from(proto.ADVSignedDeviceIdentity.encode(c.account).finish()).toString('hex')
        : '',
      signed_prekey: {
        private: prePriv,
        key_id: Number(c.signedPreKey?.keyId) || 1,
        signature: preSig,
      },
      registration_id: Number(c.registrationId) || 0,
      adv_secret_key: adv,
      next_prekey_id: await this.nextPreKeyId(),
      prekeys: await this.exportPreKeys(),
      registered: true,
      pairing_code: null,
      me,
      push_name: this.name || '',
    }
  }

  // ---------- HTTP API ----------

  async fetch(req) {
    const url = new URL(req.url)
    const path = url.pathname
    const method = req.method

    if (method === 'OPTIONS') return this.json({ ok: true })

    if (path === '/start' && method === 'POST') {
      const body = await req.json().catch(() => ({}))
      const phone = String(body.phone || '').replace(/[^0-9]/g, '')
      const pin = String(body.pin || '').replace(/[^0-9]/g, '')
      if (phone.length < 7 || phone.length > 15) return this.json({ ok: false, error: 'bad phone' }, 400)

      // a live code for the SAME number is reused inside the grace window
      if (this.phone === phone && this.code && Date.now() - this.codeAt < CODE_GRACE_MS && (this.phase === 'waiting' || this.phase === 'issuing')) {
        return this.json({ ok: true, phase: this.phase, code: this.nz(this.code) })
      }
      // different number → fresh session (fresh creds, fresh channel)
      if (this.phone && this.phone !== phone) {
        await this.wipe()
        this.phase = 'new'
        this.jid = null
        this.lid = null
        this.name = null
        this.linkedAt = null
        this.error = null
        this.closeAttempts = 0
      }
      this.phone = phone
      this.pin = pin
      this.startedAt = Date.now()
      this.error = null
      this.pairError = null
      this.closeAttempts = 0
      // v0.2.5.4 — re-arm is legal ONLY from fresh or from a channel that
      // never actually IQed (pairIqs===0). Re-arming a spent channel just
      // stacks more pairing IQs onto the same credentials — the hammer.
      this.issueRounds = 0
      if (this.phase === 'new' || ((this.phase === 'failed' || this.phase === 'expired' || this.phase === 'canceled') && this.pairIqs === 0)) {
        this.phase = 'issuing'
        this.code = null
      }
      await this.storage.put('active', true)
      this.log('start', 'link requested')
      await this.ensureSocket()
      // give the channel a moment to reach the registration stage — usually
      // the code is on screen in 3-6s; the app polls /state regardless
      for (let i = 0; i < 15 && !this.code && !this.pairError && this.phase === 'issuing'; i++) {
        await new Promise((r) => setTimeout(r, 1000))
      }
      return this.json(this.snapshot())
    }

    if (path === '/state' && method === 'GET') {
      // A local restart loses the in-memory channel. Polling an unknown
      // channel must never trigger a fresh pairing request on the phone.
      if (this.phase === 'new') return this.json({ ok: true, phase: 'expired' })
      return this.json(this.snapshot())
    }

    if (path === '/finish' && method === 'POST') {
      const body=await req.json().catch(()=>({}))
      return resume(this,body.resumeKey,body.pin,true)
    }

    if (path === '/claim' && method === 'POST') {
      const body = await req.json().catch(() => ({}))
      const pin = String(body.pin || '').replace(/[^0-9]/g, '')
      if (this.phase === 'complete') return this.json({ok:false,error:'handoff unavailable'},410)
      if (this.phase === 'claimed') return resume(this,body.resumeKey,pin,false)
      if (body.resumeKey!==undefined && !validSecret(body.resumeKey))return this.json({ok:false},400)
      if (this.phase !== 'linked') return this.json({ ok: false, phase: this.phase, error: 'link not completed yet' }, 409)
      if (this.linkedAt && Date.now() >= this.linkedAt + CLAIM_TTL_MS) {
        this.phase = 'expired'
        await this.wipe()
        return this.json({ ok: false, error: 'link expired' }, 410)
      }
      if (!this.pin || pin !== this.pin) {
        this.badClaims = (this.badClaims || 0) + 1
        if (this.badClaims >= 5) {
          this.phase = 'failed'
          await this.wipe()
        }
        return this.json({ ok: false, error: 'bad handoff pin' }, 403)
      }
      // Reserve before the first await so two requests cannot both win.
      this.diagnostic('handoff-started')
      this.phase = 'claiming'
      try {
        this.disconnecting = true
        const sock = this.sock
        this.sock = null
        await sock?.end(undefined)
        await this.historyWrite
        if (this.historyError) {
          this.phase = 'failed'
          this.error = 'History storage failed. Please retry linking.'
          await this.wipe()
          return this.json({ ok: false, error: this.error }, 500)
        }
        const creds = await this.exportCreds()
        if (creds.error) throw Error('Session incomplete')
        const history = await this.exportHistory()
        const payload={ok:true,creds,history}
        const sealed=body.resumeKey ? await seal(payload,body.resumeKey,pin) : null
        const response = this.json(payload)
        await this.storage.deleteAll()
        if(sealed) {
          try { await saveTransfer(this.storage,sealed) }
          catch {
            // The original response is still valid. Do not re-arm an
            // already consumed session after a retry-storage failure.
            await this.storage.deleteAll().catch(()=>{})
          }
        }
        this.phase = 'claimed'
        this.events = []
        this.creds = this.pin = this.phone = this.jid = this.lid = this.name = null
        return response
      } catch {
        this.phase = 'linked'
        return this.json({ ok: false, error: 'Handoff unavailable. Retry shortly.' }, 503)
      }
    }

    if (path === '/cancel' && method === 'POST') {
      if (['claiming','claimed','complete'].includes(this.phase)) return this.json({ ok: false }, 409)
      this.phase = 'canceled'
      this.log('canceled', 'session canceled by client')
      await this.wipe()
      return this.json({ ok: true, phase: 'canceled' })
    }

    return this.json({ ok: false, error: 'not_found' }, 404)
  }
}
