// Short retry window for a transfer whose HTTP response might be lost.
// The client derives a fresh secret per handoff. No secret or PIN goes into
// storage, the public state endpoint, or a URL.
const CHUNK = 96 * 1024
const TTL = 300_000
const encoder = new TextEncoder()
const stamp = deadline => encoder.encode('exwa-resume-v1/' + deadline)
export const validSecret = secret => typeof secret === 'string' && /^[a-f0-9]{64}$/.test(secret)

async function keyFor(secret, pin) {
  const data = encoder.encode('exwa-v1/' + secret + '/' + pin)
  const raw = await crypto.subtle.digest('SHA-256', data)
  return crypto.subtle.importKey('raw', raw, 'AES-GCM', false, ['encrypt','decrypt'])
}

export async function seal(payload, secret, pin) {
  if (!validSecret(secret)) throw Error('Invalid resume secret')
  const deadline = Date.now() + TTL
  const iv = crypto.getRandomValues(new Uint8Array(12))
  const key = await keyFor(secret, pin)
  const options = {name:'AES-GCM', iv, additionalData:stamp(deadline)}
  const data = new Uint8Array(await crypto.subtle.encrypt(options, key, encoder.encode(JSON.stringify(payload))))
  const count = Math.ceil(data.byteLength / CHUNK)
  if (count > 160) throw Error('Transfer exceeds limit')
  // A separate random nonce authenticates completion without opening the
  // entire message history. Never reuse an AES-GCM nonce with this key.
  const nonce = crypto.getRandomValues(new Uint8Array(12))
  const check = await crypto.subtle.encrypt({...options,iv:nonce}, key, new Uint8Array())
  return {data, header:{deadline, iv, nonce, check, count}}
}

export async function saveTransfer(storage, sealed) {
  const {data,header} = sealed
  await storage.setAlarm(header.deadline)
  for (let i=0;i<header.count;i+=8) {
    await Promise.all(Array.from({length:Math.min(8,header.count-i)},(_,j)=>{
      const at=(i+j)*CHUNK
      return storage.put('retry:'+(i+j),data.slice(at,at+CHUNK))
    }))
  }
  await storage.put('retry',header)
}

export async function resume(pair, secret, pin, finish) {
  const {storage}=pair
  const gone = () => pair.json({ok:false,error:'handoff unavailable'},410)
  if(!validSecret(secret) || !/^[0-9]{6}$/.test(pin) || pair.phase!=='claimed')return gone()
  const h=await storage.get('retry')
  if(!h || !Number.isInteger(h.count) || h.count<1 || h.count>160 || !Number.isSafeInteger(h.deadline))return gone()
  if(Date.now()>=h.deadline){await pair.wipe();return gone()}
  const key=await keyFor(secret,pin)
  const options={name:'AES-GCM',additionalData:stamp(h.deadline)}
  try {
    await crypto.subtle.decrypt({...options,iv:h.nonce},key,h.check)
  } catch {return gone()}
  if(finish){
    pair.phase='complete'
    await pair.wipe()
    return pair.json({ok:true})
  }
  if(pair.resuming)return pair.json({ok:false},409)
  pair.resuming=true
  try {
    const data=new Uint8Array(h.count*CHUNK)
    let size=0
    for(let i=0;i<h.count;i++){
      const part=await storage.get('retry:'+i)
      if(!(part instanceof Uint8Array) || part.byteLength>CHUNK)return gone()
      data.set(part,size)
      size+=part.byteLength
    }
    const plain=await crypto.subtle.decrypt({...options,iv:h.iv},key,data.subarray(0,size))
    if(pair.phase!=='claimed' || Date.now()>=h.deadline || !(await storage.get('retry')))return gone()
    return new Response(plain,{headers:{'content-type':'application/json','cache-control':'no-store'}})
  } catch {return gone()}
  finally {pair.resuming=false}
}
