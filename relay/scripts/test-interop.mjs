import {fileURLToPath} from 'node:url'
import * as S from 'libsignal'
import {spawnSync} from 'node:child_process'
import assert from 'node:assert/strict'
const hex = b=>Buffer.from(b).toString('hex')
const a=S.generateIdentityKeyPair(),b=S.generateIdentityKeyPair()
const spk=S.generateSignedPreKey(b,1),ot=S.generatePreKey(42)
const state={sessions:{},identities:{}}
const store={getLocalIdentity:()=>({identityKeyPair:a,registrationId:1}),loadSession:k=>state.sessions[k],loadIdentity:k=>state.identities[k],commit:w=>{for(const k in state)Object.assign(state[k],w[k])}}
const address=S.createAddress('fixture',1)
await S.processPreKeyBundle(store,address,{registrationId:2,identityKey:b.public,signedPreKey:{keyId:1,publicKey:spk.keyPair.public,signature:spk.signature},preKey:{keyId:42,publicKey:ot.keyPair.public}})
const packet=await S.encrypt(store,address,Buffer.from('offline fixture\x01'))
const r=spawnSync(fileURLToPath(new URL('../../core/target/debug/examples/interop_fixture',import.meta.url)),{input:JSON.stringify({packet:hex(packet.ciphertext),identity:hex(b.private),signed:hex(spk.keyPair.private),ot:hex(ot.keyPair.private)}),encoding:'utf8'})
if(r.status!==0)throw Error('Fixture failed '+(r.stderr.match(/BadMac|NoSession|BadMessage|UnknownPreKey/)||['unknown'])[0])
const response=await S.decrypt(store,address,{type:'msg',ciphertext:Buffer.from(r.stdout.trim(),'hex')})
assert.equal(Buffer.from(response.subarray(0,-response.at(-1))).toString(),'offline reply')
console.log('Baileys → Rust → Baileys encrypted fixture passed')
