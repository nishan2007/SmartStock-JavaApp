import test from 'node:test';
import assert from 'node:assert/strict';
import {fixture} from './document-fixture.mjs';
import worker from '../src/index.js';
import {CHUNK,DAY,hash,validateFiles} from '../src/document-inbox.js';
import {customerUpload} from '../src/document-routes.js';
import {dashboard} from '../src/customer-dashboard.js';

const draft=(storeId=1)=>({storeId,id:crypto.randomUUID(),notes:'Print two',name:'Visitor',files:[{name:'Photo.HEIC',size:3}]});
test('decimal 2 GB and 3 GB boundaries and dangerous filenames',()=>{
  const f=size=>({name:'a.pdf',size});
  assert.equal(validateFiles([f(2e9),f(1e9)]),undefined);
  for(const parts of [[f(2e9+1)],[f(2e9),f(1e9+1)],[f(0)],[],Array(101).fill(f(1))])assert.ok(validateFiles(parts));
  for(const name of ['a.exe','a.js.pdf','a.exe.JPG','../a.pdf','NUL.pdf','x.pdf:bad.jpg','x.docm'])assert.ok(validateFiles([{name,size:1}]));
});
test('dedicated host denies shop, internal paths, untrusted origin and anonymous transfers',async()=>{
  const {env,upload}=fixture();
  for(const path of ['/shop/','/shop/internal/documents','/shop/api/v1/account']){
    const result=await worker.fetch(new Request('https://upload.deckers.gy'+path),env);
    assert.equal(result.status,404);
  }
  assert.equal((await upload('begin',draft())).status,401);
  assert.equal((await worker.fetch(new Request('https://upload.deckers.gy/session',{method:'POST'}),env)).status,403);
  assert.equal((await worker.fetch(new Request('https://www.deckers.gy/shop/internal/documents?storeId=1',{method:'POST'}),env)).status,403);
  assert.equal((await worker.fetch(new Request('https://www.deckers.gy/shop/api/v1/checkout',{method:'POST'}),env)).status,503);
  assert.equal((await worker.fetch(new Request('https://upload.deckers.gy/'),{...env,DOCUMENT_UPLOADS:'false'})).status,404);
});
test('rotating guest QR is store-bound, expires, and isolates separate visitors',async()=>{
  const {env,qr,redeem,upload}=fixture(),pass=await qr(2);
  const one=await redeem(pass),two=await redeem(pass);
  assert.ok(one&&two&&one!==two);
  const session=await (await upload('session',{},one)).json();
  assert.deepEqual(session.stores.map(s=>s.name),['Rose Hall']);
  assert.equal((await upload('begin',draft(1),one)).status,403);
  assert.equal((await upload('begin',{...draft(2),name:''},one)).status,400);
  assert.equal((await upload('begin',{...draft(2),phone:'-------'},one)).status,400);
  const data=draft(2);
  assert.equal((await upload('begin',data,one)).status,200);
  assert.equal((await upload('resume',data,two)).status,403);
  const grant=env.DOCUMENTS.get('pass:'+await hash(pass)).obj.storage;
  grant.data.get('grant').until=Date.now()-1;
  assert.equal(await redeem(pass),undefined);
});
test('a full failed page cannot starve later submissions at that store',async()=>{
  const {env,internal}=fixture();
  const queue=env.DOCUMENTS.get('store:1').obj.storage;
  for(let i=100;i<201;i++)await queue.put('waiting:'+i,{id:i,expiresAt:Date.now()+DAY});
  assert.equal((await (await internal(1,{action:'pending'})).json()).jobs.length,100);
  assert.deepEqual((await (await internal(1,{action:'pending'})).json()).jobs,[200]);
  assert.equal((await (await internal(1,{action:'pending'})).json()).jobs[0],100);
});
test('shared capacity blocks excess writes before R2, resets daily counters and preserves pending bytes',async()=>{
  const {env,qr,redeem,upload}=fixture(),cookie=await redeem(await qr(2)),data=draft(2);
  const ledger=env.DOCUMENTS.get('shared-upload-budget').obj.storage;
  const bytes=new Uint8Array([1,2,3]),digest=await hash(bytes);
  const send=()=>upload('part?id='+data.id+'&index=0&part=0',bytes,cookie,digest);
  assert.equal((await upload('begin',data,cookie)).status,200);
  const state={day:Math.floor(Date.now()/DAY),reads:0,writes:0,held:{other:2_999_999_998}};
  await ledger.put('usage',state);
  assert.equal((await send()).status,429);
  state.held.other--;state.writes=8000;
  await ledger.put('usage',state);
  assert.equal((await send()).status,429);
  assert.equal(env.UPLOADS.uploads.size+env.UPLOADS.files.size,0);
  state.day--;
  await ledger.put('usage',state);
  assert.equal((await send()).status,200);
  assert.deepEqual((await ledger.get('usage')).held,{other:2_999_999_997,[data.id]:3});
});
test('concurrent stores cannot double-book capacity and failed cleanup keeps its reservation',async()=>{
  const {env,qr,redeem,upload}=fixture();
  const bytes=new Uint8Array([1,2,3]),digest=await hash(bytes);
  const jobs=[];
  for(const store of [1,2]){
    const cookie=await redeem(await qr(store)),data=draft(store);
    data.files.push({name:'video.mp4',size:1_500_000_000});
    assert.equal((await upload('begin',data,cookie)).status,200);
    jobs.push({obj:env.DOCUMENTS.get('job:'+data.id).obj,
      send:()=>upload('part?id='+data.id+'&index=0&part=0',bytes,cookie,digest)});
  }
  const statuses=await Promise.all(jobs.map(async job=>(await job.send()).status));
  assert.deepEqual([...statuses].sort(),[200,429]);
  const {obj}=jobs[statuses.indexOf(200)],waiting=jobs[statuses.indexOf(429)];
  const state=await obj.storage.get('job');
  await obj.storage.put('job',{...state,expiresAt:Date.now()-1});
  const remove=env.UPLOADS.delete;
  env.UPLOADS.delete=async()=>{throw Error('bucket offline');};
  await assert.rejects(obj.alarm(),/bucket offline/);
  assert.equal((await waiting.send()).status,429);
  env.UPLOADS.delete=remove;
  await obj.alarm();
  assert.equal((await waiting.send()).status,200);
});
test('multipart verification, idempotent retry, offline delivery, acknowledgement and cleanup',async()=>{
  const {env,qr,redeem,upload,internal}=fixture(),cookie=await redeem(await qr(1)),data=draft();
  data.files[0].size=CHUNK+3;
  const {id}=data,job=env.DOCUMENTS.get('job:'+id).obj;
  const bytes=new Uint8Array(CHUNK).fill(9),last=new Uint8Array([1,2,3]);
  const part=async(i,b,checksum)=>upload('part?id='+id+'&index=0&part='+i,b,cookie,checksum||await hash(b));
  assert.equal((await upload('begin',data,cookie)).status,200);
  assert.equal((await part(1,last)).status,409);
  assert.equal((await part(0,bytes,'f'.repeat(64))).status,422);
  assert.equal((await part(0,bytes)).status,200);
  assert.equal((await upload('submit',{id},cookie)).status,409);
  const resume=await (await upload('resume',{id},cookie)).json();
  assert.deepEqual(resume.files[0].digests,[await hash(bytes)]);
  assert.equal((await part(0,bytes)).status,200);
  assert.equal((await part(1,last)).status,200);
  const result=await (await upload('submit',{id},cookie)).json();
  assert.equal(result.receipt.expiresAt-result.receipt.submittedAt,14*DAY);
  assert.deepEqual(Object.keys(result),['receipt']);
  assert.deepEqual(await (await upload('submit',{id},cookie)).json(),result);
  assert.deepEqual((await (await internal(1,{action:'pending'})).json()).jobs,[id]);
  assert.deepEqual((await (await internal(2,{action:'pending'})).json()).jobs,[]);
  for(const action of ['manifest','download','received'])assert.equal((await internal(2,{action,id,index:0,part:1})).status,403);
  const manifest=await (await internal(1,{action:'manifest',id})).json();
  assert.equal(manifest.notes,'Print two');assert.equal(manifest.sender.name,'Visitor');
  assert.deepEqual(manifest.files[0].digests,[await hash(bytes),await hash(last)]);
  assert.deepEqual(new Uint8Array(await (await internal(1,{action:'download',id,index:0,part:1})).arrayBuffer()),last);
  assert.equal((await internal(1,{action:'received',id})).status,200);
  await job.alarm();
  const usage=await env.DOCUMENTS.get('shared-upload-budget').obj.storage.get('usage');
  assert.deepEqual(usage.held,{});
  assert.equal(usage.writes,2);
  assert.equal(usage.reads,1);
  assert.equal(env.UPLOADS.files.size,0);assert.ok(!JSON.stringify(await job.storage.get('job')).includes('Visitor'));
  assert.equal((await internal(1,{action:'download',id,index:0,part:1})).status,410);
  assert.deepEqual((await (await internal(1,{action:'pending'})).json()).jobs,[]);
});
test('unfinished parts are purged at 24h and expired completed files are inaccessible before the alarm',async()=>{
  const {env,qr,redeem,upload,internal}=fixture(),cookie=await redeem(await qr(1));
  for(const done of [false,true]){
    const data=draft(),{id}=data,bytes=new Uint8Array(done?3:CHUNK);
    if(!done)data.files[0].size=CHUNK+1;
    const result=await (await upload('begin',data,cookie)).json();
    assert.ok(result.expiresAt-Date.now()<=DAY);
    await upload('part?id='+id+'&index=0&part=0',bytes,cookie,await hash(bytes));
    if(done)await upload('submit',{id},cookie);
    const obj=env.DOCUMENTS.get('job:'+id).obj;
    obj.storage.data.get('job').expiresAt=Date.now()-1;
    assert.equal((await internal(1,{action:'manifest',id})).status,410);
    assert.equal((await upload('resume',{id},cookie)).status,410);
    await obj.alarm();assert.equal(env.UPLOADS.uploads.size+env.UPLOADS.files.size,0);
    assert.equal(obj.storage.data.size,0);
  }
});
test('customer handoff is single-use, receipts private, account changes revoke upload access',async()=>{
  const {env,redeem,upload}=fixture(),identityKey='a'.repeat(64);
  const session={id:crypto.randomUUID(),email:'member@example.test',name:'Customer',identityKey,identityRevision:3,expires:Date.now()/1000+3600};
  const registry=env.STORES.get('customer-identities').obj.state.storage;
  await registry.put('identity:'+identityKey,{revision:3});
  const {pass}=await (await customerUpload(env,session,false)).json(),cookie=await redeem(pass);
  assert.ok(cookie);assert.equal(await redeem(pass),undefined);
  const data=draft(),{id}=data,bytes=new Uint8Array(3);
  assert.equal((await upload('begin',data,cookie)).status,200);
  await upload('part?id='+id+'&index=0&part=0',bytes,cookie,await hash(bytes));
  const {receipt}=await (await upload('submit',{id},cookie)).json();
  assert.deepEqual((await (await customerUpload(env,session,true)).json()).receipts,[receipt]);
  assert.deepEqual((await (await customerUpload(env,{...session,id:crypto.randomUUID()},true)).json()).receipts,[]);
  await registry.put('identity:'+identityKey,{revision:4});
  assert.equal((await upload('session',{},cookie)).status,401);
});
test('dashboard combines two stores, reports outages and never sums rewards or ignores a rejected session',async()=>{
  const stores=[{storeId:1},{storeId:2},{storeId:3}];
  const read=async o=>o.storeId===3?Response.error():Response.json({dashboardVersion:1,stores:[{locationId:o.storeId}],rewards:{points:9},receipts:[{date:'2026-01-0'+o.storeId}]});
  const data=await (await dashboard(stores,1,read,Response.json.bind(Response))).json();
  assert.equal(data.rewards.points,9);assert.equal(data.receipts[0].date,'2026-01-02');assert.deepEqual(data.unavailableStores,[3]);
  const rejected=await dashboard(stores,1,o=>o.storeId===3?new Response('',{status:401}):read(o),(body,status)=>Response.json(body,{status}));
  assert.equal(rejected.status,401);
});
