import {test} from 'node:test';
import assert from 'node:assert/strict';
import {mkdtempSync,readFileSync,rmSync} from 'node:fs';
import {tmpdir} from 'node:os';
import {join,resolve,sep} from 'node:path';
import {execFileSync} from 'node:child_process';
import {createHmac,sign,randomUUID,X509Certificate} from 'node:crypto';
import worker,{StoreNetwork,activeServer,authenticate,canonical,hash,listStorefrontOrigins,names,privateAddress} from '../src/index.mjs';

const dir=mkdtempSync(join(tmpdir(),'smartstock-network-test-'));
function generateIdentity(name){
  const openssl=process.env.OPENSSL_BINARY||(process.platform==='win32'?'C:/Program Files/Git/usr/bin/openssl.exe':'openssl');
  const keyFile=join(dir,name+'-key.pem'),certFile=join(dir,name+'-cert.pem');
  execFileSync(openssl,['req','-x509','-newkey','rsa:2048','-nodes','-keyout',keyFile,'-out',certFile,
    '-days','1','-subj','/CN=test-server','-addext','subjectAltName=DNS:test-server'],{stdio:'ignore'});
  return {key:readFileSync(keyFile),certificate:new X509Certificate(readFileSync(certFile))};
}
let firstIdentity,secondIdentity;
try {
  firstIdentity=generateIdentity('first');
  secondIdentity=generateIdentity('second');
} finally {
  if(!resolve(dir).startsWith(resolve(tmpdir())+sep))throw new Error('Unexpected test directory.');
  rmSync(dir,{recursive:true,force:true});
}
const instance=randomUUID(),fingerprint=hash(firstIdentity.certificate.raw);
const server={serverInstanceId:instance,locationId:7,generation:3,role:'PRIMARY',certificateFingerprint:fingerprint};
const env={PROVISION_LAN:'true',BASE_DOMAIN:'deckers.gy',CF_ZONE_ID:'zone',CF_ACCOUNT_ID:'account',SUPABASE_URL:'https://registry.example',SUPABASE_SERVER_KEY:'fixture'};
test('private directory checks each registration, expires lookups and rejects stale proof',async t=>{
  const id=7,requested=[id],entry={storeId:id,instanceId:instance,edgeKey:'b'.repeat(64)};
  let revision=randomUUID(),now=Date.now(),registryReads=0,objectReads=0,live=server;
  const directory={...env,PROVISION_STOREFRONT:'true',PROVISION_STOREFRONT_ENROLLMENT:'true',STOREFRONT_STORE_IDS:'[7]',
    ENROLLMENT_REVISIONS:{withSession:()=>({prepare:()=>({bind:()=>({first:async()=>revision})})})},
    STORES:{idFromName:String,get:()=>({fetch:async()=>{
      objectReads++;
      return live===server?Response.json({...entry,revision}):new Response(null,{status:404});
    }})}};
  t.mock.method(Date,'now',()=>now);
  t.mock.method(globalThis,'fetch',async()=>{
    registryReads++;
    if(!live)throw Error('unavailable');
    return Response.json({servers:[live]});
  });
  for(let i=0;i<10;i++)assert.deepEqual(await listStorefrontOrigins(directory,requested),[entry]);
  assert.equal(registryReads,10);assert.equal(objectReads,1);
  now+=120001;
  assert.deepEqual(await listStorefrontOrigins(directory,requested),[entry]);
  assert.equal(objectReads,2);
  revision=randomUUID();
  assert.deepEqual(await listStorefrontOrigins(directory,requested),[entry]);
  assert.equal(objectReads,3);
  for(live of [null,{...server,generation:99},{...server,certificateFingerprint:'0'.repeat(64)},
    {...server,serverInstanceId:randomUUID()},{...server,role:'STANDBY'}])
    assert.deepEqual(await listStorefrontOrigins(directory,requested),[]);
});
test('registry timeout covers the body and is released after success and failure',async t=>{
  const pending=new Set();
  t.mock.method(globalThis,'setTimeout',(callback,delay)=>{
    assert.equal(delay,10000);
    pending.add(callback);
    return callback;
  });
  t.mock.method(globalThis,'clearTimeout',timer=>pending.delete(timer));
  let fail=false;
  t.mock.method(globalThis,'fetch',async()=>({ok:true,json:async()=>{
    await Promise.resolve();
    assert.equal(pending.size,1);
    if(fail)throw Error('invalid body');
    return {servers:[server]};
  }}));
  assert.equal(await activeServer(env,server,fingerprint),server);
  assert.equal(pending.size,0);
  fail=true;
  await assert.rejects(activeServer(env,server,fingerprint),/invalid body/);
  assert.equal(pending.size,0);
});
function signed(path,payload,time=Date.now(),nonce=randomUUID(),{key,certificate}=firstIdentity){
  const body=JSON.stringify(payload),stamp=String(time);
  return new Request('https://networking.deckers.gy'+path,{method:'POST',body,headers:{
    'X-SmartStock-Time':stamp,'X-SmartStock-Nonce':nonce,'X-SmartStock-Certificate':certificate.raw.toString('base64'),
    'X-SmartStock-Signature':sign('sha256',Buffer.from(canonical(path,stamp,nonce,body)),key).toString('base64')}});
}
function object(record){
  const values=new Map(record?[['network',structuredClone(record)]]:[]);
  const state={storage:{async get(k){return structuredClone(values.get(k));},async put(k,v){values.set(k,structuredClone(v));},
    async list({prefix}){return new Map([...values].filter(([key])=>key.startsWith(prefix)));}}};
  return {object:new StoreNetwork(state,env),values};
}
async function call(obj,path,fields,nonce=randomUUID()){
  return obj.fetch(new Request('https://internal'+path,{method:'POST',body:JSON.stringify({payload:{locationId:7,serverInstanceId:instance,...fields},proof:{fingerprint,nonce,time:Date.now()}})}));
}
async function registry(record,run){
  const original=globalThis.fetch;
  globalThis.fetch=async(url,options)=>{
    assert.equal(new URL(url).hostname,'registry.example');
    assert.equal(JSON.parse(options.body).p_action,'LIST');
    return Response.json({servers:record?[record]:[]});
  };
  try {await run();} finally {globalThis.fetch=original;}
}
test('server proof binds body and operation to a valid existing certificate',async()=>{
  const payload={locationId:7,serverInstanceId:instance,lanAddress:'192.168.5.10',upstreamTlsName:'test-server'};
  const request=signed('/v1/provision',payload),body=await request.clone().text();
  assert.equal(authenticate(request,body).fingerprint,fingerprint);
  assert.throws(()=>authenticate(request,body+' '));
  assert.throws(()=>authenticate(signed('/v1/provision',payload,Date.now()-180000),body));
  const other=signed('/v1/dns/present',payload);
  assert.throws(()=>authenticate(new Request('https://networking.deckers.gy/v1/provision',{method:'POST',body,headers:other.headers}),body));
  const bad=signed('/v1/provision',{...payload,upstreamTlsName:'another-server'});
  assert.throws(()=>authenticate(bad,JSON.stringify({...payload,upstreamTlsName:'another-server'})));
});
test('hostnames are deterministic and every private IPv4 range is supported',()=>{
  assert.equal(names(7).lanHost,'store-7-lan.deckers.gy');
  for(const address of ['10.1.1.3','172.16.4.5','172.31.255.10','192.168.5.10'])assert.ok(privateAddress(address));
  for(const address of ['127.0.0.1','8.8.8.8','172.32.0.2','10.1.1.300','010.1.1.3','::1'])assert.equal(privateAddress(address),false);
  assert.throws(()=>names(-1));assert.throws(()=>names(7,'attacker.example'));
});
test('unregistered, replaced, and fingerprint-mismatched servers cannot mutate DNS',async()=>{
  for(const invalid of [null,{...server,role:'STANDBY'},{...server,role:'FENCED'},{...server,certificateFingerprint:'wrong'}]){
    await registry(invalid,async()=>{
      const {object:obj}=object();obj.api=()=>assert.fail('Unauthorized provider mutation');
      assert.equal((await call(obj,'/v1/provision',{lanAddress:'10.1.1.3'})).status,403);
    });
  }
});
test('replayed requests are rejected and repeat provisioning does not overwrite foreign DNS',async()=>{
  await registry(server,async()=>{
    const {object:obj}=object();let writes=0;const records=[];
    obj.api=async(path,method,body)=>{
      if(!method||method==='GET')return records;
      writes++;records.push({id:'record',...body});return records[0];
    };
    const nonce=randomUUID();
    assert.equal((await call(obj,'/v1/provision',{lanAddress:'10.1.1.3'},nonce)).status,200);
    assert.equal((await call(obj,'/v1/provision',{lanAddress:'10.1.1.3'},nonce)).status,409);
    assert.equal((await call(obj,'/v1/provision',{lanAddress:'10.1.1.3'})).status,200);
    assert.equal(writes,1);
    records[0].content='10.9.9.9';
    assert.equal((await call(obj,'/v1/provision',{lanAddress:'10.1.1.4'})).status,409);
    assert.equal(writes,1);
  });
});
test('a primary moving to a different private subnet keeps the same LAN hostname',async()=>{
  await registry(server,async()=>{
    const {object:obj,values}=object({instanceId:instance,generation:3,lanAddress:'10.1.1.3'});
    const writes=[];
    obj.api=async(path,method,body)=>{
      if(!method)return [{id:'dns',type:'A',content:'10.1.1.3',proxied:false}];
      writes.push({path,method,body});
      return body;
    };
    const response=await call(obj,'/v1/provision',{lanAddress:'192.168.12.7'});
    assert.equal(response.status,200);
    assert.equal((await response.json()).lanHost,'store-7-lan.deckers.gy');
    assert.deepEqual(writes,[{path:'/zones/zone/dns_records/dns',method:'PUT',
      body:{name:'store-7-lan.deckers.gy',type:'A',content:'192.168.12.7',proxied:false,ttl:60}}]);
    assert.equal(values.get('network').lanAddress,'192.168.12.7');
  });
});
test('two registered stores reconcile separate staff and storefront connectors with no live requests',async()=>{
  const skeldon={...server,locationId:1};
  const rosehall={...server,locationId:2,serverInstanceId:randomUUID(),certificateFingerprint:hash(secondIdentity.certificate.raw)};
  const registered=new Map([[1,skeldon],[2,rosehall]]),dns=new Map(),tunnels=new Map(),configs=new Map();
  const objects=new Map([['1',object().object],['2',object().object],['directory',object().object]]);
  let loseCreateResponse=true;
  const provider=async(path,method,body)=>{
    if(path.endsWith('/access/policies/policy'))return {decision:'allow',include:[{email:{email:'fixture@example.test'}}],
      require:[{auth_method:{auth_method:'mfa'}}]};
    if(path.includes('/access/apps?'))return [];
    if(path.endsWith('/access/apps'))return {...body,id:randomUUID(),aud:randomUUID()};
    if(path.includes('/cfd_tunnel?')){
      const name=new URL('https://mock.test'+path).searchParams.get('name');
      return tunnels.has(name)?[tunnels.get(name)]:[];
    }
    if(path.endsWith('/cfd_tunnel')){
      const created={...body,id:randomUUID()};tunnels.set(body.name,created);
      if(body.name.startsWith('smartstock-storefront-')&&loseCreateResponse){loseCreateResponse=false;throw Error('lost create response');}
      return created;
    }
    if(path.endsWith('/configurations')){configs.set(path.split('/').at(-2),body.config.ingress);return {};}
    if(path.endsWith('/token'))return 'test-token';
    if(path.includes('/dns_records?')){
      const name=new URL('https://mock.test'+path).searchParams.get('name');
      return dns.has(name)?[dns.get(name)]:[];
    }
    if(path.includes('/dns_records')){const saved={id:randomUUID(),...body};dns.set(body.name,saved);return saved;}
    assert.fail(`Unexpected provider operation: ${path}`);
  };
  const broker={...env,PROVISION_REMOTE_ACCESS:'true',PROVISION_STORE_KEYS:'true',PROVISION_STORE_PEERS:'true',PROVISION_STOREFRONT:'true',PROVISION_STORE_DIRECTORY:'true',
    PROVISION_STOREFRONT_ENROLLMENT:'true',STOREFRONT_SESSION_KEY:Buffer.alloc(32,17).toString('base64'),
    STOREFRONT_STORE_IDS:'[1,2]',SMARTSTOCK_AUXILIARY_ROUTES:'{"1":{"scheduler":true}}',PUBLIC_STAFF_STORE_ID:'1',
    ADMIN_ACCESS_POLICY_ID:'policy',ADMIN_ACCESS_TEAM:'deckers',STORES:{idFromName:String,get:id=>({fetch:(request,init)=>objects.get(id).fetch(new Request(request,init))})}};
  for(const obj of objects.values()){obj.env=broker;obj.api=provider;}
  const original=globalThis.fetch,forwarded=[];
  globalThis.fetch=async(url,options)=>{
    const endpoint=new URL(url);
    if(endpoint.pathname==='/employees/health')return Response.json({ok:true,locationId:Number(endpoint.hostname.split('-')[1])});
    if(endpoint.hostname!=='registry.example'){
      forwarded.push({endpoint,options});
      return Response.json({ok:true,data:{received:true}});
    }
    return Response.json({servers:[registered.get(JSON.parse(options.body).p_payload.location_id)]});
  };
  const enroll=async(store,address,extra={})=>{
    const response=await worker.fetch(signed('/v1/provision',{locationId:store.locationId,serverInstanceId:store.serverInstanceId,
      lanAddress:address,caPath:'C:/private/register.pem',upstreamTlsName:'test-server',managedRouting:true,
      independentRoutes:true,storeKeyRouting:true,storePeerRouting:true,enrollStorefront:true,
      storeName:store.locationId===1?'Skeldon':'Rosehall',...extra},
      undefined,undefined,store.locationId===1?firstIdentity:secondIdentity),broker);
    assert.equal(response.status,200);
    return response.json();
  };
  try{
    broker.STOREFRONT_STORE_IDS='[1]';
    assert.equal((await enroll(rosehall,'192.168.42.4')).storefrontSettings,undefined);
    broker.STOREFRONT_STORE_IDS='[1,2]';
    const shared=broker.STOREFRONT_SESSION_KEY;
    broker.STOREFRONT_SESSION_KEY='invalid';
    const incomplete=await enroll(rosehall,'192.168.42.4');
    assert.match(incomplete.storefrontError,/session key/);
    assert.equal(incomplete.storefrontSettings,undefined);
    broker.STOREFRONT_SESSION_KEY=shared;
    const first=await enroll(skeldon,'192.168.12.4');
    assert.equal(first.remoteReady,true);assert.equal(first.storefrontTunnelId,undefined);assert.ok(first.storefrontError);
    const second=await enroll(rosehall,'192.168.42.4');
    const retry=await enroll(skeldon,'192.168.15.9');
    assert.equal(tunnels.size,4);
    assert.equal(retry.tunnelId,first.tunnelId);
    assert.equal(retry.storefrontHost,'store-1-shop.deckers.gy');
    assert.notEqual(second.storefrontTunnelId,retry.storefrontTunnelId);
    assert.equal(retry.storefrontSettings.sessionKey,second.storefrontSettings.sessionKey);
    assert.notEqual(retry.storefrontSettings.edgeKey,second.storefrontSettings.edgeKey);
    assert.equal(retry.storefrontSettings.instanceId,skeldon.serverInstanceId);
    assert.equal((await enroll(skeldon,'192.168.15.9')).storefrontSettings.edgeKey,retry.storefrontSettings.edgeKey);
    assert.equal((await worker.fetch(new Request('https://networking.deckers.gy/storefront-entry'),broker)).status,404);
    assert.deepEqual(await listStorefrontOrigins(broker),[
      {storeId:1,instanceId:skeldon.serverInstanceId,edgeKey:retry.storefrontSettings.edgeKey},
      {storeId:2,instanceId:rosehall.serverInstanceId,edgeKey:second.storefrontSettings.edgeKey}
    ]);
    assert.deepEqual(await listStorefrontOrigins(broker,[2,2,99]),[
      {storeId:2,instanceId:rosehall.serverInstanceId,edgeKey:second.storefrontSettings.edgeKey}
    ]);
    assert.deepEqual(await listStorefrontOrigins(broker,[]),[]);
    const savedPrimary=registered.get(2);
    for(const changed of [{role:'STANDBY'},{generation:savedPrimary.generation+1},
      {certificateFingerprint:'f'.repeat(64)},{serverInstanceId:randomUUID()}]){
      registered.set(2,{...savedPrimary,...changed});
      assert.deepEqual(await listStorefrontOrigins(broker,[2]),[]);
    }
    registered.set(2,savedPrimary);
    const untrustedRequest=new Request('https://networking.deckers.gy/storefront-entry',{
      headers:{'X-Verified-Registration':JSON.stringify(savedPrimary)}});
    assert.equal((await worker.fetch(untrustedRequest,broker)).status,404);
    assert.equal(dns.get('store-1-lan.deckers.gy').content,'192.168.15.9');
    assert.equal(dns.get('store-2-lan.deckers.gy').content,'192.168.42.4');
    assert.equal(dns.get('store-2-keys.deckers.gy').content,second.tunnelId+'.cfargotunnel.com');
    assert.equal(dns.get('store-1-support.deckers.gy').content,retry.tunnelId+'.cfargotunnel.com');
    const directory=await worker.fetch(new Request('https://networking.deckers.gy/v1/store-directory'),broker);
    assert.deepEqual(await directory.json(),[{id:1,name:'Skeldon'},{id:2,name:'Rosehall'}]);
    assert.ok(configs.get(retry.tunnelId).some(rule=>rule.service==='https://127.0.0.1:8446'));
    assert.ok(!configs.get(second.tunnelId).some(rule=>rule.service==='https://127.0.0.1:8446'));
    for(const [host,port,paths] of [['scheduler.deckers.gy',8446,['/','/scheduler','/scheduler/health']],
      ['careers.deckers.gy',8448,['/register','/register/hooks/send-email']]]){
      const route=configs.get(retry.tunnelId).find(rule=>rule.hostname===host);
      assert.equal(route.service,'https://127.0.0.1:'+port);
      assert.deepEqual(route.originRequest,{originServerName:'test-server',caPool:'C:/private/register.pem'});
      for(const path of paths)assert.match(path,new RegExp(route.path));
      assert.doesNotMatch('/employees/',new RegExp(route.path));
      assert.ok(!configs.get(second.tunnelId).some(rule=>rule.hostname===host));
      assert.equal(dns.get(host).content,retry.tunnelId+'.cfargotunnel.com');
      assert.equal(dns.get(host).proxied,true);
    }
    assert.ok(!JSON.stringify([...configs.values()]).includes(':8443'));
    const invoke=async(store,route,target,request)=>worker.fetch(signed(`/v1/${route}/relay`,{
      locationId:store.locationId,serverInstanceId:store.serverInstanceId,targetLocationId:target,request:JSON.stringify(request)
    },undefined,undefined,store.locationId===1?firstIdentity:secondIdentity),broker);
    assert.equal((await invoke(skeldon,'overseas',2,{target:2,workflow:{locationId:2}})).status,200);
    assert.equal((await invoke(rosehall,'loyalty',1,{authorityLocationId:1,action:'SETTINGS',body:{}})).status,200);
    assert.equal((await invoke(rosehall,'loyalty',1,{authorityLocationId:2,action:'SETTINGS',body:{}})).status,400);
    const orders=await invoke(skeldon,'custom-orders',2,{target:2,action:'LIST',payload:{}});
    assert.equal(orders.status,200);
    assert.deepEqual(await orders.json(),{ok:true,data:{received:true}});
    assert.equal((await invoke(skeldon,'custom-orders',2,{target:1,action:'LIST',payload:{}})).status,400);
    assert.equal((await invoke(skeldon,'custom-orders',2,{target:2,action:'UNKNOWN',payload:{}})).status,400);
    assert.equal(forwarded.length,3);
    for(const [idx,signature,time,key] of [[0,'X-SmartStock-Overseas-Signature','X-SmartStock-Overseas-Time',second.storePeerKeys.overseas],
      [1,'X-Loyalty-Signature','X-Loyalty-Time',retry.storePeerKeys.loyalty]]){
      const {endpoint,options}=forwarded[idx];
      assert.equal(endpoint.host,idx===0?'store-2-web.deckers.gy':'store-1-keys.deckers.gy');
      const canonical=(idx===0?endpoint.pathname+'\n1':'2')+'\n'+options.headers[time]+'\n'+options.body;
      assert.equal(options.headers[signature],createHmac('sha256',key).update(canonical).digest('hex'));
      assert.equal(options.redirect,'manual');
    }
    const {endpoint,options}=forwarded[2];
    assert.equal(endpoint.href,'https://store-2-web.deckers.gy/employees/api/v1/custom-orders-peer');
    assert.equal(options.headers['X-SmartStock-Order-Store'],'1');
    const orderProof=[endpoint.pathname,1,options.headers['X-SmartStock-Order-Time'],options.body].join('\n');
    assert.equal(options.headers['X-SmartStock-Order-Signature'],
      createHmac('sha256',second.storePeerKeys['custom-orders']).update(orderProof).digest('hex'));
    const revisions=new Map();
    let unavailable=false,reads=0;
    broker.ENROLLMENT_REVISIONS={
      withSession(mode){assert.equal(mode,'first-primary');return this;},
      prepare(sql){return {bind:(id,value)=>({
        async first(column){
          if(unavailable)throw Error('D1 unavailable');
          assert.equal(column,'revision');
          return revisions.get(id)||null;
        },
        async run(){
          if(sql.startsWith('DELETE'))revisions.delete(id);
          else {assert.match(value,/^[a-f0-9]{48}$/);revisions.set(id,value);}
        }
      })};}
    };
    const get=broker.STORES.get;
    broker.STORES.get=id=>{reads++;return get(id);};
    const initial=await listStorefrontOrigins(broker);
    assert.equal(initial.length,2);
    assert.equal(reads,2);
    assert.deepEqual(await listStorefrontOrigins(broker),initial);
    assert.equal(reads,2);
    assert.equal(initial[0].revision,undefined);
    unavailable=true;
    assert.deepEqual(await listStorefrontOrigins(broker),initial);
    assert.equal(reads,4);
    unavailable=false;
    await enroll(rosehall,null,{enrollStorefront:false,storefrontRouting:true});
    assert.equal(revisions.has(2),false);
    assert.deepEqual(await listStorefrontOrigins(broker,[2]),[]);
    await enroll(rosehall,null);
    const renewed=await listStorefrontOrigins(broker,[2]);
    assert.equal(renewed.length,1);
    assert.notEqual(renewed[0].edgeKey,initial[1].edgeKey);
    assert.deepEqual(await listStorefrontOrigins(broker,[2]),renewed);
    const replacement={...skeldon,serverInstanceId:randomUUID(),generation:skeldon.generation+1};
    registered.set(1,replacement);
    assert.deepEqual((await listStorefrontOrigins(broker)).map(store=>store.storeId),[2]);
    const promoted=await enroll(replacement,'192.168.15.10');
    assert.notEqual(promoted.tunnelId,retry.tunnelId);
    for(const host of ['scheduler.deckers.gy','careers.deckers.gy'])
      assert.equal(dns.get(host).content,promoted.tunnelId+'.cfargotunnel.com');
    assert.notEqual(promoted.storefrontSettings.edgeKey,retry.storefrontSettings.edgeKey);
    assert.equal(promoted.storefrontSettings.sessionKey,shared);
    for(const id of [retry.tunnelId,retry.storefrontTunnelId])assert.deepEqual(configs.get(id),[{service:'http_status:404'}]);
    assert.equal((await enroll(rosehall,null)).tunnelId,second.tunnelId);
  }finally{globalThis.fetch=original;}
});
test('DNS challenge scope is exact and cleanup preserves other concurrent values',async()=>{
  await registry(server,async()=>{
    const {object:obj}=object(),deleted=[];
    obj.api=async(path,method)=>{
      if(method==='DELETE'){deleted.push(path);return {};}
      return [{id:'mine',type:'TXT',content:'x'.repeat(43)},{id:'other',type:'TXT',content:'y'.repeat(43)}];
    };
    assert.equal((await call(obj,'/v1/dns/present',{recordName:'_acme-challenge.store-8-lan.deckers.gy',value:'x'.repeat(43)})).status,403);
    assert.equal((await call(obj,'/v1/dns/cleanup',{recordName:'_acme-challenge.store-7-lan.deckers.gy',value:'x'.repeat(43)})).status,200);
    assert.deepEqual(deleted,['/zones/zone/dns_records/mine']);
  });
});
test('remote configuration requires a pre-approved MFA policy and never tunnels LAN/API ports',async()=>{
  const {object:obj}=object();
  await assert.rejects(()=>obj.remote({},names(7),server));
  obj.env={...env,ADMIN_ACCESS_POLICY_ID:'policy',ADMIN_ACCESS_TEAM:'deckers'};
  let configuration;
  obj.api=async(path,method,body)=>{
    if(path.endsWith('/access/policies/policy'))return {decision:'allow',include:[{group:{id:'admins'}}],require:[{auth_method:{auth_method:'mfa'}}]};
    if(path.endsWith('/configurations')){configuration=body;return {};}
    if(path.includes('/dns_records'))return method?{}:[];
    if(path.endsWith('/token'))return 'fixture-connector-token';
    assert.fail('Unexpected provider operation: '+path);
  };
  await obj.remote({tunnelId:'tunnel',accessApp:'app',accessAud:'aud',caPath:'C:/private/register.pem',upstreamTlsName:'test-server'},names(7),server);
  assert.equal(configuration.config.ingress[0].service,'https://127.0.0.1:8450');
  assert.equal(configuration.config.ingress[0].originRequest.noTLSVerify,undefined);
  assert.equal(configuration.config.ingress[1].originRequest.access.required,true);
  assert.deepEqual(configuration.config.ingress.at(-1),{service:'http_status:404'});
  assert.ok(!JSON.stringify(configuration).includes('8444'));
  assert.ok(!JSON.stringify(configuration).includes('8443'));
  assert.ok(!JSON.stringify(configuration).includes('network-probe'));
});
test('independent MFA requires an explicit administrator, every login and no application opt-out',async()=>{
  const {object:obj}=object();
  obj.env={...env,ADMIN_ACCESS_POLICY_ID:'policy',ADMIN_ACCESS_TEAM:'deckers'};
  const hosts=names(7), record={tunnelId:'tunnel',accessApp:'app',accessAud:'aud'};
  const policy={decision:'allow',include:[{email:{email:'admin@example.test'}}],require:[]};
  const app={domain:hosts.adminHost,aud:'aud',policies:[{id:'policy'}]};
  const config={mfa_disabled:false,allowed_authenticators:['totp','security_key'],session_duration:'0m'};
  obj.api=async path=>{
    if(path.endsWith('/access/policies/policy'))return policy;
    if(path.endsWith('/access/apps/app'))return app;
    if(path.endsWith('/configurations'))return {};
    if(path.includes('/dns_records'))return [];
    if(path.endsWith('/token'))return 'fixture-connector-token';
    assert.fail('Unexpected provider operation: '+path);
  };
  for(const change of [{mfa_disabled:true},{allowed_authenticators:[]},{allowed_authenticators:['sms']},{session_duration:'24h'}]){
    policy.mfa_config={...config,...change};
    await assert.rejects(()=>obj.remote(record,hosts,server),/Administrator policy/);
  }
  policy.mfa_config=config;
  app.mfa_config={mfa_disabled:true};
  await assert.rejects(()=>obj.remote(record,hosts,server),/application policy/);
  app.mfa_config=null;
  await obj.remote(record,hosts,server);
  policy.include=[{everyone:{}}];
  await assert.rejects(()=>obj.remote(record,hosts,server),/Administrator policy/);
});
test('the worker is disabled until centrally enabled and rejects unsigned requests',async()=>{
  assert.equal((await worker.fetch(new Request('https://networking.deckers.gy/v1/provision',{method:'POST',body:'{}'}),{})).status,503);
  assert.equal((await worker.fetch(new Request('https://networking.deckers.gy/v1/provision',{method:'POST',body:'{}'}),env)).status,401);
});
test('old installed servers cannot publish remote routes before the application update',async()=>{
  await registry(server,async()=>{
    const {object:obj}=object({instanceId:instance,generation:3,caPath:'C:/private/register.pem'});
    obj.env={...env,PROVISION_REMOTE_ACCESS:'true'};
    obj.api=async()=>[];obj.remote=()=>assert.fail('Old application exposed remote routes');
    const response=await call(obj,'/v1/provision',{lanAddress:'10.1.1.3',managedRouting:false});
    assert.equal(response.status,200);
    const body=await response.json();assert.equal(body.remoteReady,false);assert.equal(body.serverUpdateRequired,true);
  });
});
test('handover fences the previous connector before changing its LAN address',async()=>{
  await registry({...server,generation:4},async()=>{
    const {object:obj,values}=object({instanceId:randomUUID(),generation:3,tunnelId:'old-tunnel',lanAddress:'10.1.1.3',sshHostKeys:['ssh-ed25519 '+'x'.repeat(44)]});
    const operations=[];
    obj.api=async(path,method,body)=>{
      operations.push({path,method,body});
      if(!method)return [{id:'dns',type:'A',content:'10.1.1.3',proxied:false}];
      return {};
    };
    assert.equal((await call(obj,'/v1/provision',{lanAddress:'10.1.1.4'})).status,200);
    assert.equal(operations[0].path,'/accounts/account/cfd_tunnel/old-tunnel/configurations');
    assert.deepEqual(operations[0].body,{config:{ingress:[{service:'http_status:404'}]}});
    assert.equal(values.get('network').instanceId,instance);
    assert.equal(values.get('network').generation,4);
    assert.deepEqual(values.get('network').sshHostKeys,[]);
  });
});
test('public SSH host-key lookup rechecks ownership and never serves fenced keys',async()=>{
  const publicKey='ssh-ed25519 '+'x'.repeat(44);
  const saved={instanceId:instance,locationId:7,generation:3,fingerprint,sshHostKeys:[publicKey]};
  await registry(server,async()=>{
    const {object:obj}=object(saved);
    const result=await obj.fetch(new Request('https://internal/host-keys'));
    assert.equal(result.status,200);assert.deepEqual(await result.json(),{locationId:7,host:'store-7-admin.deckers.gy',hostKeys:[publicKey]});
  });
  await registry({...server,role:'FENCED'},async()=>{
    const {object:obj}=object(saved);
    assert.equal((await obj.fetch(new Request('https://internal/host-keys'))).status,403);
  });
});
test('an administrator policy without MFA cannot create or modify a connector',async()=>{
  const {object:obj}=object();obj.env={...env,ADMIN_ACCESS_POLICY_ID:'policy',ADMIN_ACCESS_TEAM:'deckers'};
  obj.api=async(path,method)=>{assert.equal(method,undefined);return {decision:'allow',include:[{email:{email:'fixture@example.test'}}],require:[]};};
  await assert.rejects(()=>obj.remote({},names(7),server));
});

test('Store Keys enrollment publishes only the peer path and retains the credential across reconciliations',async()=>{
  await registry(server,async()=>{
    const {object:obj,values}=object({instanceId:instance,generation:3,accessApp:'app',accessAud:'aud',tunnelId:'existing'});
    obj.env={...env,PROVISION_REMOTE_ACCESS:'true',PROVISION_STORE_KEYS:'true',ADMIN_ACCESS_POLICY_ID:'policy',ADMIN_ACCESS_TEAM:'deckers'};
    const operations=[];
    obj.api=async(path,method,body)=>{
      operations.push({path,method,body});
      if(path.endsWith('/access/policies/policy'))return {
        decision:'allow',include:[{email:{email:'fixture@example.test'}}],require:[{auth_method:{auth_method:'mfa'}}]};
      if(path.includes('/dns_records?'))return [];
      if(path.endsWith('/token'))return 'test-connector';
      return {};
    };
    const options={lanAddress:'10.1.1.3',caPath:'C:/private/register.pem',upstreamTlsName:'test-server',
      managedRouting:true,storeKeyRouting:true};
    const first=await (await call(obj,'/v1/provision',options)).json();
    assert.match(first.storeKeyRelayKey,/^[a-f0-9]{64}$/);
    assert.equal(first.storeKeyRelayKey,(await (await call(obj,'/v1/provision',options)).json()).storeKeyRelayKey);
    assert.equal(values.get('network').keyRelayReady,true);
    const [configuration]=operations.filter(op=>op.path.endsWith('/configurations'));
    assert.deepEqual(configuration.body.config.ingress.filter(rule=>rule.hostname==='store-7-keys.deckers.gy'),[
      {hostname:'store-7-keys.deckers.gy',path:'^/v1/store-keys/peer$',service:'https://127.0.0.1:8451',
        originRequest:{originServerName:'test-server',caPool:'C:/private/register.pem',httpHostHeader:'test-server'}}]);
    assert.ok(!configuration.body.config.ingress.some(rule=>rule.service?.includes(':8443')));
    assert.equal((await (await call(obj,'/v1/provision',{...options,storeKeyRouting:false})).json()).storeKeyRelayKey,undefined);
    assert.equal(values.get('network').keyRelayReady,false);
  });
});

test('registered primary servers can relay Store Keys only to the owning active primary',async()=>{
  const relay='/v1/store-keys/relay', target=8, peer='/v1/store-keys/peer';
  const targetServer={...server,locationId:target,serverInstanceId:randomUUID(),generation:1};
  const keyRelayKey='a'.repeat(64);
  const store7=object().object;
  const store8=object({locationId:target,instanceId:targetServer.serverInstanceId,fingerprint,
    generation:1,keyRelayReady:true,keyRelayKey}).object;
  const peers=new Map([['7',store7],['8',store8]]);
  const relayEnv={...env,PROVISION_REMOTE_ACCESS:'true',PROVISION_STORE_KEYS:'true',
    STORES:{idFromName:name=>name,get:id=>peers.get(id)}};
  store7.env=relayEnv;store8.env=relayEnv;
  const content=JSON.stringify({targetLocationId:target,action:'list',body:{locationId:target}});
  const payload={locationId:7,serverInstanceId:instance,targetLocationId:target,request:content};
  let liveTarget=targetServer,liveSource=server,forwarded=0;
  const original=globalThis.fetch;
  globalThis.fetch=async(url,options)=>{
    if(new URL(url).hostname==='registry.example'){
      const location=JSON.parse(options.body).p_payload.location_id;
      return Response.json({servers:[location===target?liveTarget:liveSource]});
    }
    forwarded++;
    assert.equal(url,'https://store-8-keys.deckers.gy'+peer);
    assert.equal(options.redirect,'manual');
    assert.equal(options.body,content);
    const headers=options.headers;
    assert.equal(headers['X-Store-Key-Origin'],'7');
    assert.equal(headers['X-Store-Key-Signature'],createHmac('sha256',keyRelayKey)
      .update(`${peer}\n7\n${headers['X-Store-Key-Time']}\n${content}`).digest('hex'));
    return Response.json({data:{keys:[]}});
  };
  try{
    const nonce=randomUUID();
    const offline={...relayEnv,STORES:{...relayEnv.STORES,get:()=>({fetch:async()=>{throw Error('private provider detail');}})}};
    const outage=await worker.fetch(signed(relay,payload),offline);
    assert.equal(outage.status,503);
    const {error}=await outage.json();
    assert.equal(error.code,'KEY_ROUTING_UNAVAILABLE');
    assert.equal(error.retryable,true);
    assert.doesNotMatch(error.message,/private provider detail/);
    assert.equal(forwarded,0);
    const response=await worker.fetch(signed(relay,payload,Date.now(),nonce),relayEnv);
    assert.deepEqual(await response.json(),{data:{keys:[]}});
    assert.equal((await worker.fetch(signed('/store-keys-forward',payload),relayEnv)).status,404);
    assert.equal((await worker.fetch(signed(relay,payload),{...relayEnv,PROVISION_REMOTE_ACCESS:'false'})).status,503);
    assert.equal((await worker.fetch(signed(relay,payload,Date.now(),nonce),relayEnv)).status,409);
    assert.equal((await worker.fetch(signed(relay,{...payload,targetLocationId:9}),relayEnv)).status,400);
    assert.equal((await worker.fetch(signed(relay,{...payload,request:content.replace('"list"','"force-return"')}),relayEnv)).status,400);
    liveTarget={...targetServer,generation:2};
    assert.equal((await worker.fetch(signed(relay,payload),relayEnv)).status,503);
    liveSource={...server,role:'STANDBY'};
    assert.equal((await worker.fetch(signed(relay,payload),relayEnv)).status,403);
    assert.equal(forwarded,1);
  }finally{globalThis.fetch=original;}
});
