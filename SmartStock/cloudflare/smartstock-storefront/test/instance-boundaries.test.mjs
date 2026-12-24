import test from 'node:test';
import assert from 'node:assert/strict';
import worker,{configuredOrigins,originHealth,StoreCoordinator} from '../src/index.js';
import {instanceId,originSecrets} from './origin-fixture.mjs';

const origins=[{storeId:1,instanceId:instanceId(1),url:'https://one.test'},{storeId:2,instanceId:instanceId(2),url:'https://two.test'}];
test('a missing or replaced managed store closes intake and account linking',async()=>{
  const env={ORIGINS_JSON:JSON.stringify([origins[0]]),ORIGIN_KEYS_JSON:originSecrets,
    CUSTOMER_ACCOUNTS:'true',DOCUMENT_UPLOADS:'true',MANAGED_STOREFRONT_ENROLLMENT:'true',
    MANAGED_ORIGINS_JSON:JSON.stringify([{storeId:2,instanceId:instanceId(2)}])};
  for(const entries of [[],[{storeId:2,instanceId:instanceId(3),edgeKey:'b'.repeat(64)}]]){
    env.STOREFRONT_DIRECTORY={listStorefrontOrigins:async()=>entries};
    for(const path of ['https://upload.deckers.gy/','https://www.deckers.gy/shop/api/v1/auth/activate',
      'https://www.deckers.gy/shop/internal/documents','https://www.deckers.gy/shop/internal/customer-auth']){
      assert.equal((await worker.fetch(new Request(path,{method:'POST'}),env)).status,503);
    }
  }
});
test('origin configuration rejects ambiguous stores, reused identities and unsafe URLs',()=>{
  for(const list of [[origins[0],origins[0]],[origins[0],{...origins[1],instanceId:instanceId(1)}],[{...origins[0],instanceId:undefined}],[{...origins[0],url:'https://user:password@one.test'}]])
    assert.throws(()=>configuredOrigins({ORIGINS_JSON:JSON.stringify(list)}));
  assert.deepEqual(configuredOrigins({ORIGINS_JSON:JSON.stringify(origins)}),origins);
});
test('customer and Studio origins can switch independently while keeping their registered identities',()=>{
  const env={ORIGINS_JSON:JSON.stringify(origins),MANAGED_STOREFRONT_ORIGINS:'true'};
  const [first,second]=configuredOrigins(env);
  assert.deepEqual(first,{...origins[0],url:'https://store-1-shop.deckers.gy',studioUrl:'https://one.test'});
  assert.equal(second.instanceId,origins[1].instanceId);
  assert.equal(second.url,'https://store-2-shop.deckers.gy');
  const [studioOnly]=configuredOrigins({...env,MANAGED_STOREFRONT_ORIGINS:'false',MANAGED_STUDIO_ORIGINS:'true'});
  assert.deepEqual(studioOnly,{...origins[0],studioUrl:'https://store-1-support.deckers.gy'});
});
test('a healthy server with the wrong registered identity is ineligible',()=>{
  const response={ok:true,version:1,locationId:1,instanceId:instanceId(2)};
  assert.equal(originHealth(origins[0],1,response,1).ok,false);
  assert.equal(originHealth(origins[0],1,{...response,instanceId:instanceId(1)},1).ok,true);
});
test('sync cannot impersonate another origin using its own secret or a retired identity',async()=>{
  let calls=0;const keys=JSON.parse(originSecrets);
  const env={ORIGINS_JSON:JSON.stringify(origins),ORIGIN_KEYS_JSON:originSecrets,STORES:{idFromName:x=>x,get:()=>({fetch:async()=>{calls++;return Response.json({orders:[],enrollments:[]});}})}};
  const request=(instance,key)=>new Request('https://shop.test/shop/internal/sync?storeId=1',{method:'POST',headers:{'X-Storefront-Instance':instance,'X-Storefront-Key':key},body:JSON.stringify({snapshot:{locationId:1},events:[],enrollments:[]})});
  for(const [id,key] of [[instanceId(2),keys[instanceId(2)]],[instanceId(1),keys[instanceId(2)]],[instanceId(3),keys[instanceId(1)]]]){
    assert.equal((await worker.fetch(request(id,key),env)).status,403);assert.equal(calls,0);
  }
  assert.equal((await worker.fetch(request(instanceId(1),keys[instanceId(1)]),env)).status,200);assert.ok(calls>0);
});
test('first-time stores can synchronize through the private directory without manual origin keys',async()=>{
  const key='a'.repeat(64),otherKey='b'.repeat(64); let calls=0;
  const enrolled=[{storeId:1,instanceId:instanceId(1),edgeKey:key},{storeId:2,instanceId:instanceId(2),edgeKey:otherKey}];
  const env={ORIGINS_JSON:'[]',MANAGED_STOREFRONT_ENROLLMENT:'true',
    STOREFRONT_DIRECTORY:{async listStorefrontOrigins(){return enrolled;}},
    STORES:{idFromName:x=>x,get:()=>({fetch:async(request)=>{
      if(request instanceof Request)return new StoreCoordinator({storage:{}},env).fetch(request);
      calls++;return Response.json({});
    }})}};
  const sync=(id,instance,secret)=>worker.fetch(new Request('https://shop.test/shop/internal/sync?storeId='+id,{
    method:'POST',headers:{'X-Storefront-Instance':instance,'X-Storefront-Key':secret},
    body:JSON.stringify({snapshot:{locationId:id},events:[],enrollments:[]})}),env);
  assert.equal((await sync(1,instanceId(1),otherKey)).status,403);
  assert.equal(calls,0);
  assert.equal((await sync(1,instanceId(1),key)).status,200);
  assert.equal((await sync(2,instanceId(2),otherKey)).status,200);
  const previous=globalThis.fetch;
  globalThis.fetch=async(url,init)=>{
    const endpoint=new URL(url);
    const storeId=Number(endpoint.hostname.split('-')[1]);
    const expected=enrolled.find(store=>store.storeId===storeId);
    assert.equal(endpoint.hostname,`store-${storeId}-shop.deckers.gy`);
    const headers=new Headers(init.headers);
    assert.equal(headers.get('X-Storefront-Key'),expected.edgeKey);
    assert.equal(headers.get('X-Storefront-Instance'),expected.instanceId);
    if(endpoint.pathname==='/shop/health'){
      return Response.json({ok:true,version:1,instanceId:expected.instanceId,locationId:storeId});
    }
    assert.equal(storeId,2);
    return new Response('Rosehall storefront');
  };
  try{
    const publicPage=await worker.fetch(new Request('https://shop.test/shop/?storeId=2'),env);
    assert.equal(await publicPage.text(),'Rosehall storefront');
    assert.equal(publicPage.headers.get('X-Storefront-Key'),null);
  }finally{globalThis.fetch=previous;}
  enrolled[0]={storeId:1,instanceId:instanceId(3),edgeKey:'c'.repeat(64)};
  assert.equal((await sync(1,instanceId(1),key)).status,403);
});
test('browse-only pilot sync keeps new stores off public and existing-store routes',async()=>{
  const key='b'.repeat(64),legacyKey=JSON.parse(originSecrets)[instanceId(1)];
  const saved=new Map();
  let directoryReads=0;
  const env={BROWSE_ONLY:'true',MANAGED_STOREFRONT_SYNC:'true',MANAGED_STOREFRONT_ENROLLMENT:'false',
    ORIGINS_JSON:JSON.stringify([origins[0]]),ORIGIN_KEYS_JSON:originSecrets,
    STOREFRONT_DIRECTORY:{async listStorefrontOrigins(){directoryReads++;return [{storeId:2,instanceId:instanceId(2),edgeKey:key}];}},
    STORES:{idFromName:id=>id,get:id=>({fetch:async(request,init)=>{
      if(request instanceof Request)return new StoreCoordinator({storage:{}},env).fetch(request);
      if(new URL(request).pathname==='/snapshot'){
        saved.set(id,JSON.parse(init.body));
        return Response.json({ok:true});
      }
      const snapshot=saved.get(id);
      return Response.json({snapshot,store:snapshot?.store});
    }})}};
  const sync=(id,secret,events=[])=>worker.fetch(new Request('https://shop.test/shop/internal/sync?storeId='+id,{
    method:'POST',headers:{'X-Storefront-Instance':instanceId(id),'X-Storefront-Key':secret},
    body:JSON.stringify({snapshot:{locationId:id,store:{id},products:[]},events,enrollments:[]})}),env);
  assert.equal((await sync(2,legacyKey)).status,403);
  assert.equal((await sync(2,key,[{}])).status,409);
  const pilot=await sync(2,key);
  assert.equal(pilot.status,200);
  assert.deepEqual((await pilot.json()).snapshots.map(row=>row.locationId),[2]);
  const readsAfterPilot=directoryReads;
  const legacy=await sync(1,legacyKey);
  assert.equal(legacy.status,200);
  assert.deepEqual((await legacy.json()).snapshots.map(row=>row.locationId),[1]);
  const list=await worker.fetch(new Request('https://shop.test/shop/api/v1/stores'),env);
  assert.deepEqual((await list.json()).stores,[{id:1}]);
  const catalog=await worker.fetch(new Request('https://shop.test/shop/api/v1/catalog?storeId=2'),env);
  assert.equal(catalog.status,400);
  assert.equal(directoryReads,readsAfterPilot);
  env.BROWSE_ONLY='false';
  assert.equal((await sync(2,key)).status,403);
});
test('browse-only sync rejects customer data and returns public snapshots only',async()=>{
  const key=JSON.parse(originSecrets)[instanceId(1)];let calls=0,stored;
  const env={BROWSE_ONLY:'true',ORIGINS_JSON:JSON.stringify([origins[0]]),ORIGIN_KEYS_JSON:originSecrets,
    STORES:{idFromName:x=>x,get:()=>({fetch:async (request,init)=>{
      if(request instanceof Request&&new URL(request.url).pathname==='/shop/internal/sync')return new StoreCoordinator({storage:{}},env).fetch(request);
      calls++;
      if(new URL(request).pathname==='/snapshot'){stored=JSON.parse(init.body);return Response.json({ok:true});}
      return Response.json({snapshot:{locationId:1,settings:{enabled:true},store:{id:1},customers:[{email:'private@example.test'}],receipts:[{id:5}]},orders:[{id:6}],enrollments:[{id:7}]});
    }})}};
  const sync=body=>worker.fetch(new Request('https://shop.test/shop/internal/sync?storeId=1',{
    method:'POST',headers:{'X-Storefront-Instance':instanceId(1),'X-Storefront-Key':key},body:JSON.stringify(body)}),env);
  const snapshot={locationId:1,settings:{enabled:true},store:{id:1},products:[],projects:[]};
  assert.equal((await sync({snapshot:{...snapshot,customers:[]},events:[],enrollments:[]})).status,409);
  assert.equal((await sync({snapshot,events:[{payload:{location_id:1}}],enrollments:[]})).status,409);
  assert.equal(calls,0);
  const response=await sync({snapshot,events:[],enrollments:[]});
  assert.equal(response.status,200,await response.clone().text());
  assert.deepEqual(stored,{...snapshot,settings:{enabled:false}});
  const result=await response.json();
  assert.deepEqual(result.orders,[]);assert.deepEqual(result.enrollments,[]);
  assert.deepEqual(result.snapshots,[{locationId:1,settings:{enabled:false},store:{id:1}}]);
});
test('a replacement cannot declare an old instance checkout unaccepted',async()=>{
  const job={body:{orderId:'interrupted',storeId:1},attempted:[{storeId:1,instanceId:instanceId(3)}]};
  let alarm=0,calls=0;const data=new Map([['job:interrupted',job]]);
  const storage={get:async k=>data.get(k),put:async(k,v)=>data.set(k,v),list:async({prefix})=>new Map([...data].filter(([k])=>k.startsWith(prefix))),setAlarm:async t=>{alarm=t;}};
  const coordinator=new StoreCoordinator({storage},{BROWSE_ONLY:'false',ORIGINS_JSON:JSON.stringify(origins),ORIGIN_KEYS_JSON:originSecrets});
  const original=globalThis.fetch;globalThis.fetch=async()=>{calls++;return Response.json({rejected:true});};
  try{await coordinator.alarm();assert.equal(calls,0);assert.equal(job.failure,undefined);assert.ok(alarm>Date.now());}
  finally{globalThis.fetch=original;}
});

test('managed sync reads only necessary registrations and returns the stored snapshot in one call',async()=>{
  const ids=[],calls=[],key='b'.repeat(64),data=new Map();
  const storage={get:k=>data.get(k),delete:k=>data.delete(k),put:(k,v)=>{
    if(typeof k==='string')data.set(k,v);else for(const [name,value] of Object.entries(k))data.set(name,value);
  }};
  const env={BROWSE_ONLY:'true',MANAGED_STOREFRONT_ENROLLMENT:'true',
    ORIGINS_JSON:JSON.stringify([origins[0]]),ORIGIN_KEYS_JSON:originSecrets,
    MANAGED_ORIGINS_JSON:JSON.stringify([{storeId:2,instanceId:instanceId(2)}]),
    STOREFRONT_DIRECTORY:{async listStorefrontOrigins(requested){
      ids.push(requested);return [{storeId:2,instanceId:instanceId(2),edgeKey:key}];
    }},
    STORES:{idFromName:x=>x,get:id=>({fetch:async(request,init)=>{
      const req=request instanceof Request?request:new Request(request,init);
      calls.push([id,new URL(req.url).pathname]);
      if(new URL(req.url).pathname==='/state')return Response.json({});
      return new StoreCoordinator({storage},env).fetch(req);
    }})}};
  const sync=(id,capturedAt)=>worker.fetch(new Request('https://shop.test/shop/internal/sync?storeId='+id,{
    method:'POST',headers:{'X-Storefront-Instance':instanceId(id),'X-Storefront-Key':id===1?JSON.parse(originSecrets)[instanceId(1)]:key},
    body:JSON.stringify({snapshot:{locationId:id,capturedAt,store:{id},settings:{enabled:true}}})}),env);
  const first=await sync(1,20);
  assert.equal(first.status,200);
  assert.deepEqual(ids,[[2]]);
  assert.deepEqual(calls.map(c=>c[1]),['/shop/internal/sync','/snapshot','/state']);
  const late=await (await sync(1,10)).json();
  assert.equal(late.snapshots[0].capturedAt,20);
  assert.equal(late.snapshots[0].settings.enabled,false);
  ids.length=0;
  assert.equal((await sync(2,30)).status,200);
  assert.deepEqual(ids,[[2],[2]]);
});
