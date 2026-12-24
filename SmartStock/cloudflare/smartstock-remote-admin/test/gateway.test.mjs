import test from 'node:test';
import assert from 'node:assert/strict';
import {generateKeyPairSync,sign} from 'node:crypto';
import {readFileSync} from 'node:fs';
import {createRequire} from 'node:module';
import {allowed,verified,RemoteAdmin} from '../src/worker.mjs';

const {Miniflare}=createRequire(new URL('../../smartstock-update-download/package.json',import.meta.url))('miniflare');
const {publicKey,privateKey}=generateKeyPairSync('rsa',{modulusLength:2048});
const spki=publicKey.export({format:'der',type:'spki'}).toString('base64');
const signature=nonce=>sign('sha256',Buffer.from('SmartStock Remote Admin v1\nremote.deckers.gy\n1\n'+nonce),privateKey).toString('base64');

test('proof is bound to a single challenge and approved store key',async()=>{
  const proof=signature('one');
  assert.equal(await verified(spki,'one',proof),true);
  assert.equal(await verified(spki,'two',proof),false);
  assert.equal(await verified('bad','one',proof),false);
});
test('edge and server allow the same named calls',()=>{
  const java=readFileSync(new URL('../../../src/services/LanApiServer.java',import.meta.url),'utf8');
  const routes=java.slice(java.indexOf('void remoteRequest('),java.indexOf('private void installRoutes('));
  const worker=readFileSync(new URL('../src/worker.mjs',import.meta.url),'utf8').split('].map')[0];
  assert.deepEqual([...routes.matchAll(/case "(\/v1\/[^"]+)"/g)].map(m=>m[1]).sort(),
    [...worker.matchAll(/'([a-z/-]+)'/g)].map(m=>'/v1/'+m[1]).sort());
  for(const path of ['devices/local-claim','studio/document-queue','cash/drawer/open','sessions/login/other','employees/admin/save'])
    assert.equal(allowed('POST','/v1/'+path),false);
});
test('unverified connections cannot receive calls, verified primary handles only named operations',
    {timeout:20000},async t=>{
  const mf=new Miniflare({modules:true,scriptPath:new URL('../src/worker.mjs',import.meta.url).pathname.replace(/^\/([A-Z]:)/,'$1'),
    compatibilityDate:'2026-01-01',bindings:{PRIMARY_SPKI:spki},durableObjects:{GATEWAY:'RemoteAdmin'}});
  t.after(()=>mf.dispose());
  const call=(path,options)=>mf.dispatchFetch('https://remote.deckers.gy'+path,options);
  const open=async()=>{
    const res=await call('/primary',{headers:{Upgrade:'websocket'}});
    assert.equal(res.status,101);
    const socket=res.webSocket;
    const nonce=new Promise(resolve=>socket.addEventListener('message',e=>resolve(JSON.parse(e.data).nonce),{once:true}));
    socket.accept();
    return {socket,nonce:await nonce};
  };
  assert.equal((await call('/v1/health')).status,503);
  const {socket,nonce}=await open();
  t.after(()=>socket.close());
  assert.equal((await call('/v1/health')).status,503);
  const ready=new Promise(resolve=>socket.addEventListener('message',e=>resolve(JSON.parse(e.data).ready),{once:true}));
  socket.send(JSON.stringify({signature:signature(nonce)}));
  assert.equal(await ready,true);
  const pong=new Promise(resolve=>socket.addEventListener('message',e=>resolve(JSON.parse(e.data)),{once:true}));
  socket.send('{"ping":true}');
  assert.deepEqual(await pong,{pong:true});
  socket.addEventListener('message',e=>{
    const {id,path,device,auth,body}=JSON.parse(e.data);
    socket.send(JSON.stringify({id,status:200,body:JSON.stringify({path,device,auth,body})}));
  });
  const impostor=await open();
  const rejected=new Promise(resolve=>impostor.socket.addEventListener('close',resolve));
  impostor.socket.send(JSON.stringify({signature:signature(nonce)}));
  await rejected;
  assert.equal((await call('/v1/health')).status,200);
  const post={method:'POST',headers:{'Content-Type':'application/json'},body:'{}'};
  assert.equal((await call('/v1/devices/local-claim',post)).status,404);
  assert.equal((await call('/v1/reports/load',post)).status,401);
  post.headers['X-SmartStock-Device']='fixture';
  post.headers.Authorization='Bearer example';
  const result=await call('/v1/sessions/stores',post);
  assert.equal(result.status,200);
  assert.equal(result.headers.get('Cache-Control'),'no-store');
  assert.deepEqual(await result.json(),{path:'/v1/sessions/stores',device:'fixture',auth:'Bearer example',body:'{}'});
});

test('after hibernation only a verified open socket resumes and pending calls fail on disconnect',async t=>{
  const original=globalThis.WebSocketRequestResponsePair;
  globalThis.WebSocketRequestResponsePair=class {constructor(request,response){this.request=request;this.response=response;}};
  t.after(()=>{if(original)globalThis.WebSocketRequestResponsePair=original;else delete globalThis.WebSocketRequestResponsePair;});
  const socket=verified=>({readyState:1,deserializeAttachment:()=>({verified}),
    serializeAttachment(){},close(){this.closed=true;},send(value){this.sent=JSON.parse(value);}});
  const ready=socket(true),unverified=socket(false);
  const state={getWebSockets:()=>[unverified,ready],setWebSocketAutoResponse(pair){
    assert.equal(pair.request,'{"ping":true}');assert.equal(pair.response,'{"pong":true}');
  }};
  const gateway=new RemoteAdmin(state,{PRIMARY_SPKI:spki});
  t.after(()=>clearTimeout(gateway.rateTimer));
  assert.equal(unverified.closed,true);
  const request=new Request('https://remote.deckers.gy/v1/health');
  const pending=gateway.fetch(request);
  assert.equal(ready.sent.path,'/v1/health');
  assert.equal(unverified.sent,undefined);
  gateway.webSocketClose(ready);
  assert.equal((await pending).status,503);
  assert.equal((await gateway.fetch(request)).status,503);
});
