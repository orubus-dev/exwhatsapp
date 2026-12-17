// ws-compatible WebSocket shim for Cloudflare Workers (workerd).
// Outbound WS via fetch-upgrade — keeps Origin/UA headers WhatsApp expects.
// Used via wrangler `alias` so `import WebSocket from 'ws'` resolves here.
import { EventEmitter } from 'node:events'
import { Buffer } from 'node:buffer'

const CONNECTING = 0, OPEN = 1, CLOSING = 2, CLOSED = 3

class WebSocketClient extends EventEmitter {
  constructor(url, opts) {
    super()
    this.url = url
    this.opts = opts || {}
    this.readyState = CONNECTING
    this._native = null
    this._connect()
  }

  async _connect() {
    try {
      const headers = { Upgrade: 'websocket' }
      if (this.opts.origin) headers['Origin'] = this.opts.origin
      if (this.opts.headers) {
        for (const [k, v] of Object.entries(this.opts.headers)) {
          const low = k.toLowerCase()
          if (low === 'upgrade' || low === 'connection' || low === 'sec-websocket-key' || low === 'sec-websocket-version') continue
          headers[k] = v
        }
      }
      if (!headers['User-Agent'] && !headers['user-agent']) {
        headers['User-Agent'] = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36'
      }
      const httpUrl = String(this.url).replace(/^ws:\/\//, 'http://').replace(/^wss:\/\//, 'https://')
      const resp = await fetch(httpUrl, { headers })
      if (!resp.webSocket) {
        throw new Error('websocket upgrade failed: HTTP ' + resp.status)
      }
      const ws = resp.webSocket
      ws.accept()
      ws.binaryType = 'arraybuffer'
      this._native = ws
      // fetch-upgrade sockets are already established when fetch() resolves;
      // workerd does NOT emit an 'open' event for them — emit it ourselves
      if (this.readyState !== CLOSED) {
        this.readyState = OPEN
        this.emit('open')
      }
      ws.addEventListener('message', (ev) => {
        const d = ev && ev.data != null ? ev.data : null
        let data
        if (typeof d === 'string') data = Buffer.from(d, 'utf8')
        else if (d instanceof ArrayBuffer) data = Buffer.from(d)
        else if (ArrayBuffer.isView(d)) data = Buffer.from(d.buffer, d.byteOffset, d.byteLength)
        else data = Buffer.alloc(0)
        this.emit('message', data, false)
      })
      ws.addEventListener('error', (ev) => {
        this.emit('error', (ev && ev.error) || new Error('websocket error'))
      })
      ws.addEventListener('close', (ev) => {
        this.readyState = CLOSED
        this.emit('close', (ev && ev.code) || 1006, (ev && ev.reason) || '')
      })
    } catch (err) {
      this.readyState = CLOSED
      this.emit('error', err instanceof Error ? err : new Error(String(err)))
      this.emit('close', 1006, 'handshake-failed')
    }
  }

  setMaxListeners() { return this }
  get OPEN() { return OPEN }
  get CLOSED() { return CLOSED }
  get CLOSING() { return CLOSING }
  get CONNECTING() { return CONNECTING }

  send(data, cb) {
    if (this.readyState !== OPEN || !this._native) {
      const err = new Error('WebSocket is not open: readyState ' + this.readyState)
      if (typeof cb === 'function') cb(err)
      else this.emit('error', err)
      return
    }
    try {
      if (typeof data === 'string') this._native.send(data)
      else this._native.send(new Uint8Array(data.buffer, data.byteOffset, data.byteLength))
      if (typeof cb === 'function') cb(null)
    } catch (e) {
      if (typeof cb === 'function') cb(e)
      else this.emit('error', e)
    }
  }

  close(code, reason) {
    if (this._native && this.readyState === OPEN) {
      this.readyState = CLOSING
      try { this._native.close(code || 1000, reason || '') } catch (e) { /* noop */ }
    } else if (this.readyState !== CLOSED) {
      this.readyState = CLOSED
      this.emit('close', code || 1000, reason || '')
    }
  }

  terminate() { this.close(1006, 'terminated') }
  ping() { /* app-level keepalive only */ }
  pong() {}
}

WebSocketClient.CONNECTING = CONNECTING
WebSocketClient.OPEN = OPEN
WebSocketClient.CLOSING = CLOSING
WebSocketClient.CLOSED = CLOSED

export default WebSocketClient
export { WebSocketClient as WebSocket, CONNECTING, OPEN, CLOSING, CLOSED }
