// Run production code against an ordered Map like Durable Object storage.
// Stub only the external socket and protobuf boundary. No account or network.
import assert from 'node:assert/strict'
import test from 'node:test'
import { registerHooks } from 'node:module'
import { SessionRegistry } from '../src/registry-do.js'

const mock = `
export default function socket() { throw Error('Unexpected network') }
export const initAuthCreds = null, makeCacheableSignalKeyStore = null, Browsers = {}
export const DisconnectReason = { loggedOut: 401, restartRequired: 515 }
export const proto = { ADVSignedDeviceIdentity: { encode: a => ({ finish: () => a.deviceSignature }) }, WebMessageInfo: { encode: m => ({ finish: () => Buffer.from(m) }) } }
`
registerHooks({ resolve(spec, context, next) {
  if (spec === 'baileys') return { url: 'data:text/javascript,' + encodeURIComponent(mock), shortCircuit: true }
  return next(spec, context)
} })
const { PairDO } = await import('../src/pair-do.js')
class Store extends Map {
  async put(k,v) { this.set(k,v) }
  async list({prefix}) { return new Map([...this].filter(([k]) => k.startsWith(prefix)).sort(([a],[b]) => a.localeCompare(b))) }
  async deleteAll() { this.clear() }
  async setAlarm(t) { this.deadline = t }
}
function fresh() {
  return new PairDO({storage: new Store(), blockConcurrencyWhile: fn => fn()}, {})
}
const claim = (pair, pin='123456') => pair.fetch(new Request('https://do/claim', {
  method: 'POST', body: JSON.stringify({ pin })
}))
test('actual storage iterator supports multiple shapes and ignores removed entries',async () => {
  const pair = fresh()
  const bytes = new Uint8Array(32).fill(7)
  const values = [{privateKey: bytes}, {private: bytes}, Buffer.from(bytes).toString('base64'),
    {type:'Buffer',data:[...bytes]}, null, 'bad']
  values.forEach((v,i) => pair.storage.set('key:pre-key:'+(i+1), v))
  assert.deepEqual((await pair.exportPreKeys()).map(p=>p.id),[1,2,3,4])
  assert.equal(await pair.nextPreKeyId(),7)
})
test('history round trip preserves ordering and contacts across storage batches',async () => {
  const p=fresh()
  const messages = Array.from({length:31},(_,i)=>String(i).padEnd(12000,'z'))
  await p.storeHistoryBatch({ chats:[{id:'chat',conversationTimestamp:{low:50}}],messages })
  await p.storeHistoryBatch({ contacts:[{id:'a',name:'A'}],messages:['last'] })
  const history = await p.exportHistory()
  assert.ok(history.batches >= 3)
  assert.equal(history.chats[0].ts,50000)
  assert.equal(history.contacts[0].name,'A')
  assert.deepEqual(history.messages.map(m=>Buffer.from(m,'base64').toString()),[...messages,'last'])
  assert.equal(history.partial,false)
})
test('overlarge record is reported and following records still import',async () => {
  const p=fresh()
  await p.storeHistoryBatch({messages:['z'.repeat(300000),'ok']})
  const h=await p.exportHistory()
  assert.equal(h.partial,true)
  assert.equal(h.messages.length,1)
})
test('failed read preserves history, concurrent claim has only one winner',async () => {
  const p=fresh()
  p.phase='linked'
  p.pin='123456'
  p.exportCreds=async()=>({fixture:true})
  await p.storeHistoryBatch({messages:['one']})
  assert.equal((await claim(p,'999999')).status,403)
  const key='history:batch:00000000'
  const saved = p.storage.get(key)
  p.storage.delete(key)
  assert.equal((await claim(p)).status,503)
  assert.equal(p.phase,'linked')
  p.storage.set(key,saved)
  const responses=await Promise.all([claim(p),claim(p)])
  assert.deepEqual(responses.map(r=>r.status).sort(),[200,409])
  assert.equal((await responses.find(r=>r.ok).json()).history.messages.length,1)
  assert.equal(p.storage.size,0)
  assert.equal((await claim(p)).status,410)
})
test('alarm leaves a healthy pairing socket intact and expiry clears storage',async () => {
  const p=fresh()
  p.phase='waiting'
  p.startedAt=Date.now()
  p.sock={end(){}}
  p.ensureSocket=()=>assert.fail('alarm replaced the pairing socket')
  await p.alarm()
  p.startedAt-=610000
  await p.alarm()
  assert.equal(p.phase,'expired')
  assert.equal(p.sock,null)
})
test('cancel during a pending write cannot reopen a channel',async () => {
  const p=fresh()
  p.phase='syncing'
  let done
  p.historyWrite=new Promise(resolve=>{done=resolve})
  const finish=p.finishHistorySync('test')
  const cancel=p.fetch(new Request('https://do/cancel',{method:'POST'}))
  done()
  await Promise.all([finish,cancel])
  assert.equal(p.phase,'canceled')
  assert.equal(p.storage.size,0)
})
test('a second caller cannot obtain another device’s pending or linked handoff',async () => {
  const storage=new Store()
  const registry=new SessionRegistry({storage},{})
  registry.pairDO=()=>({fetch:async()=>Response.json({phase:'linked',code:'dummy'})})
  for (const started of [false,true]) {
    storage.set('phone:fixture',{sid:'secret',pin:'123456',createdAt:Date.now(),started})
    const result=await registry.begin('fixture')
    assert.equal(result.ok,false)
    for (const name of ['sid','pin','code']) assert.ok(!(name in result))
  }
})
test('a linked channel stays open and drains pending writes before transfer',async () => {
  const p=fresh()
  p.phase='syncing'
  p.pin='123456'
  let ended=false
  p.sock={end:async()=>{ended=true}}
  p.exportCreds=async()=>({fixture:true})
  await p.storeHistoryBatch({messages:['first']})
  await p.finishHistorySync('quiet')
  assert.equal(p.phase,'linked')
  assert.equal(ended,false)
  p.historyWrite=Promise.resolve().then(()=>p.storeHistoryBatch({messages:['second']}))
  const response=await claim(p)
  assert.equal(ended,true)
  assert.equal((await response.json()).history.messages.length,2)
})
test('an expired claim fails even if the alarm is late',async () => {
  const p=fresh()
  p.phase='linked'
  p.pin='123456'
  p.linkedAt=Date.now()-31*60_000
  await p.storeHistoryBatch({messages:['one']})
  assert.equal((await claim(p)).status,410)
  assert.equal(p.storage.size,0)
})
test('a failed write cannot produce a successful empty transfer',async () => {
  const p=fresh()
  p.phase='syncing'
  p.historyError=true
  await p.finishHistorySync('quiet')
  assert.equal(p.phase,'failed')
  assert.equal(p.storage.size,0)
})
test('v2 polling uses POST, rejects malformed ids, and does not cache responses',async () => {
  const worker=(await import('../src/index.js')).default
  const env={PAIR_DO:{idFromName:key=>key,get:key=>({fetch:async()=>Response.json({ok:true,phase:'syncing'})})}}
  const url='https://worker/pair/v2/state'
  assert.equal((await worker.fetch(new Request(url),env,{})).status,405)
  const req=sid=>new Request(url,{method:'POST',body:JSON.stringify({sid})})
  assert.equal((await worker.fetch(req('0'.repeat(16)),env,{})).status,400)
  const r=await worker.fetch(req('1'.repeat(32)),env,{})
  assert.equal(r.headers.get('cache-control'),'no-store')
  assert.equal((await r.json()).phase,'syncing')
})
test('a reconnect gap is distinct from an expired code', () => {
  const p=fresh()
  p.phase='waiting'
  p.codeAt=Date.now()-120000
  assert.equal(p.snapshot().codeExpired,false)
  p.code='TESTONLY'
  assert.equal(p.snapshot().codeExpired,true)
  assert.equal(p.snapshot().code,'')
})
test('repeated bad handoff pins close the socket and remove stored records', async () => {
  const p=fresh()
  p.phase='linked'
  p.pin='123456'
  p.phone='test'
  let closed=false
  p.sock={end:async()=>{closed=true}}
  await p.storeHistoryBatch({messages:['example']})
  for(let i=0;i<5;i++) assert.equal((await claim(p,'000000')).status,403)
  assert.equal(p.phase,'failed')
  assert.equal(closed,true)
  assert.equal(p.storage.size,0)
  assert.equal(p.pin,null)
  assert.equal(p.snapshot().phone,'')
})
test('an interrupted batch cannot become a silent empty import', async () => {
  const p=fresh()
  await p.storeHistoryBatch({messages:['first']})
  await p.storeHistoryBatch({messages:['second']})
  p.storage.delete('history:batch:00000000')
  await assert.rejects(p.exportHistory(), /Incomplete history/)
})
test('a dropped pre-acceptance socket retires its displayed code',async()=>{
  const p=fresh()
  p.phase='waiting'
  p.qrStageAt=Date.now()
  p.code='TESTONLY'
  p.sock={}
  await p.onConnectionUpdate({connection:'close',lastDisconnect:{error:{output:{statusCode:408}}}})
  assert.equal(p.snapshot().code,'')
  assert.equal(p.qrStageAt,0)
  assert.equal(p.phase,'expired')
  assert.equal(p.sock,null)
})
test('acceptance invalidates the code before the expected reconnect',async()=>{
  const p=fresh()
  p.phase='waiting'
  p.code='TESTONLY'
  await p.onConnectionUpdate({isNewLogin:true})
  assert.equal(p.snapshot().code,'')
  assert.equal(p.accepted,true)
  p.sock={requestPairingCode:()=>assert.fail('duplicate request')}
  p.phone='fixture'
  await p.issuePairingCode()
  assert.equal(p.pairIqs,0)
})
test('unknown channel after local restart is expired rather than auto-reopened',async()=>{
  const r=await fresh().fetch(new Request('https://do/state'))
  assert.equal((await r.json()).phase,'expired')
})
test('a delayed reconnect never replaces an existing live socket', async()=>{
  const p=fresh()
  p.phase='waiting'
  const socket={end:()=>assert.fail('unexpected close')}
  p.sock=socket
  await p.ensureSocket()
  assert.equal(p.sock,socket)
})
test('accepted login survives a 515 restart without another pairing request',async()=>{
  const p=fresh()
  const identity={account:{},registered:true}
  p.creds=identity
  p.phase='waiting'
  p.code='TESTONLY'
  p.sock={}
  let reconnects=0
  p.ensureSocket=async()=>{reconnects++;p.sock={}}
  await p.onConnectionUpdate({isNewLogin:true})
  await p.onConnectionUpdate({connection:'close',lastDisconnect:{error:{output:{statusCode:515}}}})
  await new Promise(resolve=>setTimeout(resolve,650))
  assert.equal(reconnects,1)
  assert.equal(p.creds,identity)
  assert.equal(p.pairIqs,0)
  assert.equal(p.code,null)
  await p.onConnectionUpdate({connection:'open'})
  assert.equal(p.phase,'syncing')
  await p.wipe()
})

test('phone aliases require a valid pair and survive multiple batches', async () => {
  const p = fresh()
  const pn = '12025550100@s.whatsapp.net'
  await p.storeHistoryBatch({ lidPnMappings: [
    { lid: '11@lid', pn },
    { lid: '12@lid', pn: '123456789@lid' },
    { lid: '__proto__', pn },
    { lid: '14@g.us', pn }
  ] })
  await p.storeHistoryBatch({
    chats: [{ id: '15@lid', pnJid: pn, displayName: 'Example' }],
    contacts: [{ id: pn, lid: '16@lid' }, { id: '17@lid', phoneNumber: 'invalid' }]
  })
  const h = await p.exportHistory()
  assert.deepEqual(h.phoneAliases, { '11@lid': pn, '15@lid': pn, '16@lid': pn })
  assert.equal(h.chats[0].name, 'Example')
})

test('new handoffs include a signed public device identity and tolerate older sessions', async () => {
  const p = fresh()
  const privateKey = {private: Buffer.alloc(32,1)}
  p.creds = {
    noiseKey: privateKey, pairingEphemeralKeyPair: privateKey, signedIdentityKey: privateKey,
    signedPreKey: {keyPair: privateKey,signature: Buffer.alloc(64,2)},
    me: { id: '123@s.whatsapp.net' }
  }
  assert.equal((await p.exportCreds()).device_identity, '')
  p.creds.account = {deviceSignature: Buffer.alloc(64,3), accountSignatureKey: Buffer.alloc(32,4)}
  assert.equal((await p.exportCreds()).device_identity, '03'.repeat(64))
})

const { default: worker } = await import('../src/index.js')
const call = (path, payload, env = { PAIR_DO: {}, REGISTRY: {} }) =>
  worker.fetch(new Request('https://relay.test/pair/v2/' + path,
    payload === undefined ? {} : {method: 'POST', body: JSON.stringify(payload)}), env, {})
test('v2 readiness requires bindings and does not allocate a session', async () => {
  const response = await call('ready')
  assert.equal(response.status, 200)
  assert.equal(response.headers.get('cache-control'), 'no-store')
  assert.deepEqual(await response.json(), {ok:true, version:2, resume:1})
  assert.equal((await call('ready', undefined, {})).status, 503)
})
test('invalid inputs stop before allocating a session or attempting a claim', async () => {
  for (const phone of [null, ['123456789'], 123456789, '0'.repeat(12), 'abc123456789', '1'.repeat(2048)]) {
    assert.equal((await call('start', {phone})).status, 400)
  }
  const sid = 'a'.repeat(32)
  assert.equal((await call('state?sid=' + sid, {})).status, 400)
  assert.equal((await call('state', {sid:'g'.repeat(32)})).status, 400)
  for (const pin of ['00000', '12345x', 123456, ['123456']]) {
    assert.equal((await call('claim', {sid, pin})).status, 400)
  }
})
test('worker does not expose internal exception text', async () => {
  const r = await call('start', {phone:'12025550123'}, {REGISTRY:{idFromName(){throw Error('private')}}})
  assert.equal(r.status, 503)
  assert.doesNotMatch(await r.text(), /private/)
})

const proof='a1'.repeat(32)
const resumePost=(p,action='claim',resumeKey=proof,pin='123456')=>p.fetch(new Request('https://do/'+action,{
  method:'POST',body:JSON.stringify({pin,resumeKey})
}))
async function prepared() {
  const p=fresh()
  p.phase='linked'
  p.pin='123456'
  p.exportCreds=async()=>({fixture:'fixture-should-be-sealed'})
  p.exportHistory=async()=>({rows:'x'.repeat(280000)})
  return p
}
test('resume requires the same installation proof and PIN across eviction, then import erases all bytes',async()=>{
  const p=await prepared()
  const first=await (await resumePost(p)).json()
  assert.equal(first.ok,true)
  const header=p.storage.get('retry')
  assert.equal(header.count,3)
  assert.ok(header.deadline<=Date.now()+300000)
  assert.doesNotMatch(JSON.stringify(p.snapshot()),/fixture-should-be-sealed|a1a1a1a1a1/)
  assert.equal(Buffer.from(p.storage.get('retry:0')).includes('fixture-should-be-sealed'),false)
  assert.equal((await claim(p)).status,410)
  assert.equal((await resumePost(p,'claim','ef'.repeat(32))).status,410)
  assert.equal((await resumePost(p,'finish','ef'.repeat(32))).status,410)
  assert.equal((await resumePost(p,'claim',proof,'999999')).status,410)
  await p.alarm()
  let ready
  const next=new PairDO({storage:p.storage,blockConcurrencyWhile:f=>{ready=f()}},{})
  await ready
  assert.equal(next.phase,'claimed')
  assert.deepEqual(await (await resumePost(next)).json(),first)
  assert.equal((await resumePost(next,'finish')).status,200)
  assert.equal(next.storage.size,0)
  assert.equal((await resumePost(next)).status,410)
})
test('tampered, truncated and expired transfers fail closed',async()=>{
  const p=await prepared()
  await resumePost(p)
  p.storage.get('retry:1')[0]^=1
  assert.equal((await resumePost(p)).status,410)
  p.storage.delete('retry:1')
  assert.equal((await resumePost(p)).status,410)
  p.storage.get('retry').deadline=Date.now()-1
  assert.equal((await resumePost(p)).status,410)
  assert.equal(p.storage.size,0)
  const next=await prepared()
  await resumePost(next)
  next.storage.get('retry').deadline=0
  await next.alarm()
  assert.equal(next.storage.size,0)
})
test('v2 forwards proofs only in request bodies and preserves legacy claim validation',async()=>{
  const p=await prepared()
  const sid='b'.repeat(32)
  for(const resumeKey of ['',123,'z'.repeat(64),'A'.repeat(64),['e'.repeat(64)]]){
    assert.equal((await call('claim',{sid,pin:'123456',resumeKey})).status,400)
  }
  const env={PAIR_DO:{idFromName:key=>key,get:()=>({fetch:(url,init)=>{
    assert.ok(!url.includes(proof))
    return p.fetch(new Request(url,init))
  }})},REGISTRY:{idFromName:key=>key,get:()=>({fetch:async()=>new Response()})}}
  for(const action of ['claim','claim','finish']){
    const r=await worker.fetch(new Request('https://relay.test/pair/v2/'+action,{method:'POST',
       body:JSON.stringify({sid,pin:'123456',resumeKey:proof})}),env,{waitUntil(){}})
    assert.equal(r.headers.get('cache-control'),'no-store')
    assert.equal(r.status,200)
    assert.equal((await r.json()).ok,true)
  }
  assert.equal(p.storage.size,0)
})
