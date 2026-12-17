// Development only. Run in a clean copy installed with npm ci --ignore-scripts
// --omit=dev so Baileys uses native Node WebSockets instead of the Worker shim.
import https from 'node:https'
import { randomBytes, timingSafeEqual } from 'node:crypto'
import { execFileSync } from 'node:child_process'
import { mkdtempSync, readFileSync, writeFileSync, unlinkSync, rmdirSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import worker, { PairDO, SessionRegistry } from '../src/index.js'

const port = 43861
const serial = process.env.ANDROID_SERIAL
if (!serial) throw Error('Select the test device with ANDROID_SERIAL')
const adb = (...args) => execFileSync('adb', ['-s', serial, ...args], { encoding:'utf8' })
const pkg = 'app.orubus.exwa.debug'
const dir = mkdtempSync(join(tmpdir(), 'moonrise-'))
const pem = join(dir,'relay.pem')
const config = join(dir,'tls.cnf')
let key, cert
try {
  writeFileSync(config, '[req]\ndistinguished_name=dn\nx509_extensions=ext\nprompt=no\n[dn]\nCN=localhost\n[ext]\nsubjectAltName=IP:127.0.0.1\nbasicConstraints=critical,CA:FALSE\nextendedKeyUsage=serverAuth\n')
  cert = execFileSync('openssl', ['req','-newkey','rsa:2048','-nodes','-x509','-days','1','-config',config,'-keyout',pem], {encoding:'utf8',stdio:['ignore','pipe','ignore']})
  key = readFileSync(pem)
} finally {
  for (const path of [pem,config]) { try { unlinkSync(path) } catch {} }
  rmdirSync(dir)
}

const ticket = randomBytes(32).toString('hex')
const expected = Buffer.from('Bearer '+ticket)
const channels = new Map()
class MemoryStore extends Map {
  async put(k,v) { this.set(k, structuredClone(v)) }
  async list({prefix}) { return new Map([...this].filter(([k])=>k.startsWith(prefix)).sort(([a],[b])=>a.localeCompare(b))) }
  async deleteAll() { this.clear(); clearTimeout(this.timer) }
  async setAlarm(at) {
    clearTimeout(this.timer)
    this.timer=setTimeout(()=>this.owner.alarm().catch(()=>this.owner.wipe()),Math.max(0,at-Date.now()))
  }
}

function namespace(Type) {
  return {idFromName: name=>name, get(name) {
    if (!channels.has(name)) {
      const storage=new MemoryStore()
      const state={storage,blockConcurrencyWhile:fn=>fn()}
      const instance=new Type(state,env)
      storage.owner=instance
      channels.set(name,instance)
    }
    const target=channels.get(name)
    return {fetch:(url,init)=>target.fetch(new Request(url,init))}
  }}
}
const stages = new Set(['code-issued','phone-confirmation-received','registration-acknowledged',
  'accepted','connected','socket-closed','acceptance-failed','notification-failed',
  'code-request-failed','handoff-started'])
function onStage(stage, status) {
  if (!stages.has(stage)) return
  const category = Number.isInteger(status) && status >= 400 && status <= 599 ? ' ('+status+')' : ''
  process.stdout.write('Pairing: '+stage+category+'\n')
}
const env={PAIR_DO:namespace(PairDO), REGISTRY:namespace(SessionRegistry), onStage}
const ctx={waitUntil:task=>task.catch(()=>{})}
let shuttingDown=false, ready=false
async function shutdown() {
  if (shuttingDown) return
  shuttingDown=true
  server.close()
  for (const target of channels.values()) if (target instanceof PairDO) await target.wipe().catch(()=>{})
  channels.clear()
  try { adb('reverse','--remove','tcp:'+port) } catch {}
  process.exit(0)
}
const server=https.createServer({cert,key,minVersion:'TLSv1.2'},async(req,res)=>{
  const reply=(code,body='')=>{res.writeHead(code,{'cache-control':'no-store','content-type':'application/json'}); res.end(body)}
  try {
    const auth=Buffer.from(req.headers.authorization||'')
    if (auth.length!==expected.length || !timingSafeEqual(auth,expected)) return reply(403)
    if (req.url==='/pair/v2/ready' && req.method==='GET') {
      if (!ready) process.stdout.write('Samsung verified the private TLS connection.\n')
      ready=true
      return reply(204)
    }
    if (req.method!=='POST' || !/^\/pair\/v2\/(start|claim|state|cancel)$/.test(req.url)) return reply(404)
    let body=''
    for await(const chunk of req) {
      body+=chunk
      if (body.length>1024) return reply(413)
    }
    const response=await worker.fetch(new Request('https://localhost'+req.url,{method:'POST',body}),env,ctx)
    reply(response.status,Buffer.from(await response.arrayBuffer()))
    if (req.url.endsWith('/claim') && response.ok) {
      process.stdout.write('Single transfer finished. Closing test relay.\n')
      setTimeout(shutdown,15000)
    }
  } catch { reply(503,'{"ok":false,"error":"Temporary local relay failure"}') }
})
server.on('error',()=>{process.stderr.write('Local relay could not start.\n');process.exit(1)})
server.listen(port,'127.0.0.1',()=>{
  try {
    adb('reverse','--no-rebind','tcp:'+port,'tcp:'+port)
    // Write only the public certificate and this run's client ticket.
    // Never read app storage, messages or WhatsApp keys through adb.
    execFileSync('adb',['-s',serial,'shell','-T',
      'run-as '+pkg+' sh -c "umask 077; mkdir -p no_backup; cat > no_backup/moonrise.json"'],
      {input:JSON.stringify({certificate:cert,ticket}),stdio:['pipe','ignore','ignore']})
    adb('shell','am','force-stop',pkg)
    adb('shell','am','start','-n',pkg+'/app.orubus.exwa.MainActivity')
    process.stdout.write('Local test relay listening for up to two hours.\n')
  } catch {
    process.stderr.write('Could not provision the debug device. Check adb and the local port.\n')
    server.close()
    process.exit(1)
  }
})
process.on('SIGTERM',shutdown)
process.on('SIGINT',shutdown)
setTimeout(shutdown,2*60*60*1000)
