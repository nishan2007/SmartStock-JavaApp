import {test} from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {createHash} from 'node:crypto';
import worker from '../src/index.mjs';
const origin='https://deckersapps.deckers.gy',env={EMPLOYEE_TUNNEL_HOST:'store.example'};
test('automatically discovered stores augment the directory and the managed home uses the selected primary',async()=>{
  const options={...env,MANAGED_EMPLOYEE_STORE_ID:'1',MANAGED_STORE_DIRECTORY:'true',STORE_NETWORKS:[{id:1,name:'Skeldon'}],
    NETWORK_PROVISIONER:{async fetch(url){
      assert.equal(url,'https://networking.deckers.gy/v1/store-directory');
      return Response.json([{id:2,name:'Rosehall',generation:5},{id:-1,name:'Invalid'}]);
    }}};
  const directory=await worker.fetch(new Request(origin+'/employees/mobile-management/store-networks'),options);
  assert.deepEqual(await directory.json(),[{id:1,name:'Skeldon'},{id:2,name:'Rosehall'}]);
  const previous=globalThis.fetch;
  globalThis.fetch=async request=>{
    assert.equal(request.url,'https://store-1-web.deckers.gy/employees/api/v1/auth/session');
    return Response.json({ok:true,locationId:1});
  };
  try{
    const home=await worker.fetch(new Request(origin+'/employees/api/v1/auth/session',{method:'POST',headers:{Origin:origin},body:'{}'}),options);
    assert.equal((await home.json()).locationId,1);
  }finally{globalThis.fetch=previous;}
});
test('company store requests forward one approval and isolate employee cookies by destination',async()=>{
  const previous=globalThis.fetch;
  const companyEnv={...env,COMPANY_DEVICE_APPROVAL:'true',STORE_NETWORKS:[{id:2,name:'Rosehall'}]};
  const route=origin+'/employees/stores/2/employees/api/v1/auth/session';
  const homeSession='home-session-with-production-token-format';
  const headers={Origin:origin,Cookie:`ss_mobile_device=approval; ss_employee=${homeSession}; __Secure-ss_employee_store_1=one; __Secure-ss_employee_store_2=two`,
    Authorization:'Bearer unrelated','X-Deckers-Workspace-Store':'1','X-Deckers-Company-Device':'untrusted'};
  const request=(url,originHeader=origin)=>new Request(url,{method:'POST',headers:{...headers,Origin:originHeader},body:'{}'});
  let forwarded=0;
  globalThis.fetch=async request=>{
    forwarded++;
    assert.equal(request.url,'https://store-2-web.deckers.gy/employees/api/v1/auth/session');
    assert.equal(request.headers.get('Cookie'),'ss_mobile_device=approval; ss_employee=two');
    assert.equal(request.headers.get('Authorization'),null);
    assert.equal(request.headers.get('X-Deckers-Workspace-Store'),'2');
    assert.equal(request.headers.get('X-Deckers-Company-Device'),'1');
    assert.equal(request.headers.get('X-Deckers-Company-Session'),createHash('sha256').update(homeSession).digest('hex'));
    const upstream=Response.json({ok:true});
    upstream.headers.append('Set-Cookie','ss_employee=renewed; Path=/employees; Secure; HttpOnly; SameSite=Strict; Max-Age=34560000');
    upstream.headers.append('Set-Cookie','ss_mobile_device=must-not-replace-approval; Path=/');
    return upstream;
  };
  try {
    assert.equal((await worker.fetch(request(route),env)).status,404);
    assert.equal((await worker.fetch(request(route.replace('/stores/2/','/stores/1/')),companyEnv)).status,404);
    assert.equal((await worker.fetch(request(route.replace('/api/v1/auth/session','/mobile-management/company-device')),companyEnv)).status,404);
    assert.equal((await worker.fetch(request(route,'https://evil.example'),companyEnv)).status,403);
    const noHome=await worker.fetch(new Request(route,{method:'POST',headers:{Origin:origin,Cookie:'ss_mobile_device=approval'}}),companyEnv);
    assert.equal((await noHome.json()).error.code,'COMPANY_SESSION_REQUIRED');
    const response=await worker.fetch(request(route),companyEnv);
    assert.equal(forwarded,1);
    assert.equal(response.status,200);
    assert.deepEqual(response.headers.getSetCookie(),['__Secure-ss_employee_store_2=renewed; Path=/employees/stores/2/; Secure; HttpOnly; SameSite=Strict; Max-Age=34560000']);
  } finally {globalThis.fetch=previous;}
});
test('the public network check serves only configured store labels and an uncredentialed asset',async()=>{
  const storeNetworks=[{id:2,name:'Rosehall'}];
  const networkEnv={...env,STORE_NETWORKS:storeNetworks,WORKSPACE_ASSETS:{fetch(request){
    assert.equal(new URL(request.url).pathname,'/store-network.js');
    assert.equal(request.headers.get('Cookie'),null);
    return new Response('network script',{headers:{'Content-Type':'application/javascript'}});
  }}};
  const dir=origin+'/employees/mobile-management/store-networks';
  const request=await worker.fetch(new Request(dir),networkEnv);
  assert.deepEqual(await request.json(),storeNetworks);
  assert.equal(request.headers.get('Cache-Control'),'no-store');
  assert.equal((await worker.fetch(new Request(dir,{method:'POST'}),networkEnv)).status,405);
  const asset=await worker.fetch(new Request(origin+'/employees/mobile-management/store-network.js',{
    headers:{Cookie:'ss_employee=fixture'}
  }),networkEnv);
  assert.equal(asset.headers.get('X-Content-Type-Options'),'nosniff');
  assert.equal(await asset.text(),'network script');
});
test('the scheduler logo is served from static assets without forwarding credentials',async()=>{
  const logo=readFileSync(new URL('../../../src/shared-mobile/schedule-logo.png',import.meta.url));
  const canonicalLogo=readFileSync(new URL('../../../src/Images/Deckers.png',import.meta.url));
  assert.deepEqual(logo,canonicalLogo);
  const logoEnv={WORKSPACE_ASSETS:{fetch(request){
    assert.equal(new URL(request.url).pathname,'/schedule-logo.png');
    assert.equal(request.headers.get('Cookie'),null);
    return new Response(request.method==='HEAD'?null:logo,{headers:{'Content-Type':'image/png'}});
  }}};
  const url=origin+'/scheduler/logo.png';
  const response=await worker.fetch(new Request(url,{headers:{Cookie:'ss_employee=fixture'}}),logoEnv);
  assert.equal(response.status,200);
  assert.equal(response.headers.get('Content-Type'),'image/png');
  assert.deepEqual(Buffer.from(await response.arrayBuffer()),logo);
  assert.equal(await (await worker.fetch(new Request(url,{method:'HEAD'}),logoEnv)).text(),'');
  assert.equal((await worker.fetch(new Request(url,{method:'POST'}),logoEnv)).status,405);
  assert.equal((await worker.fetch(new Request(origin+'/scheduler/'),logoEnv)).status,404);
});
test('the dedicated entry opens the shared Deckers shell and blocks unrelated paths',async()=>{
  const root=await worker.fetch(new Request(origin+'/'),env);
  assert.equal(root.status,302);assert.equal(root.headers.get('Location'),origin+'/employees/mobile-management/');
  assert.equal((await worker.fetch(new Request(origin+'/mobile-management/network-probe',{method:'POST'}),env)).status,404);
  assert.equal((await worker.fetch(new Request(origin+'/mobile-management/network-location'),env)).status,404);
  assert.equal((await worker.fetch(new Request('https://other.example/employees/'),env)).status,404);
  assert.equal((await worker.fetch(new Request(origin+'/employees/api/v1/auth/login',{method:'POST',headers:{Origin:'https://evil.example'}}),env)).status,403);
});
test('the launcher comes from the same store server as the page without forwarding credentials',async()=>{
  const original=globalThis.fetch;
  globalThis.fetch=async(request,options)=>{
    assert.equal(request.url,'https://'+env.EMPLOYEE_TUNNEL_HOST+'/employees/mobile-management/app.js');
    assert.equal(request.method,'GET');
    assert.equal(request.headers.get('Cookie'),null);
    assert.equal(request.headers.get('Authorization'),null);
    assert.equal(options.cf.cacheEverything,false);
    return new Response('current launcher',{headers:{'Content-Type':'application/javascript'}});
  };
  try{
    const url=origin+'/employees/mobile-management/app.js';
    const headers={Cookie:'ss_employee=fixture',Authorization:'Bearer fixture'};
    const script=await worker.fetch(new Request(url,{headers}),env);
    assert.equal(await script.text(),'current launcher');
    assert.equal(script.headers.get('Cache-Control'),'no-store');
    const head=await worker.fetch(new Request(url,{method:'HEAD',headers}),env);
    assert.equal(head.status,200);
    assert.equal(await head.text(),'');
  }finally{globalThis.fetch=original;}
});
test('screens and employee authentication retain the dedicated browser origin and server policy',async()=>{
  const original=globalThis.fetch;let forwarded;
  globalThis.fetch=async request=>{forwarded=request;return new Response('{"ok":true}',{headers:{'Content-Type':'application/json','Content-Security-Policy':"script-src 'self'",'Set-Cookie':'ss_employee=fixture; Path=/employees; Secure; HttpOnly; SameSite=Lax'}});};
  try {
    const response=await worker.fetch(new Request(origin+'/employees/mobile-management/screen-api',{method:'POST',headers:{Origin:origin,Cookie:'ss_employee=fixture','Content-Type':'application/json','X-CSRF-Token':'fixture',Forwarded:'for=evil','X-Forwarded-For':'127.0.0.1'},body:'{}'}),env);
    assert.equal(response.status,200);assert.equal(new URL(forwarded.url).hostname,'store.example');
    assert.equal(forwarded.headers.get('Origin'),origin);assert.equal(forwarded.headers.get('X-CSRF-Token'),'fixture');
    assert.equal(forwarded.headers.get('Forwarded'),null);assert.equal(forwarded.headers.get('X-Forwarded-For'),null);
    assert.equal(response.headers.get('Content-Security-Policy'),"script-src 'self'");assert.match(response.headers.get('Set-Cookie'),/HttpOnly/);
    assert.equal(response.headers.get('Cache-Control'),'no-store');
  }finally{globalThis.fetch=original;}
});
test('an older server receives a clear update-required message without bypassing its origin check',async()=>{
  const original=globalThis.fetch;
  globalThis.fetch=async()=>Response.json({ok:false,error:{code:'ORIGIN_DENIED'}},{status:403});
  try {
    const response=await worker.fetch(new Request(origin+'/employees/api/v1/auth/session',{method:'POST',headers:{Origin:origin},body:'{}'}),env);
    assert.equal(response.status,503);assert.equal((await response.json()).error.code,'SERVER_UPDATE_REQUIRED');
  }finally{globalThis.fetch=original;}
});

test('selected store recovers only from explicit pre-operation approval outages',async()=>{
  const options={...env,COMPANY_DEVICE_APPROVAL:'true',STORE_NETWORKS:[{id:2,name:'Rosehall'}]};
  const original=globalThis.fetch,sleep=globalThis.setTimeout;
  const headers={Origin:origin,Cookie:'ss_employee='+'x'.repeat(40)+'; ss_mobile_device=fixture','Content-Type':'application/json'};
  const run=(path,body='{}')=>worker.fetch(new Request(origin+'/employees/stores/2/employees/'+path,{method:'POST',headers,body}),options);
  const unavailable=()=>Response.json({ok:false,error:{code:'DEVICE_APPROVAL_UNAVAILABLE'}},{status:503});
  let calls=0,delays=[];
  globalThis.setTimeout=(callback,delay)=>{delays.push(delay);callback();};
  try{
    for(const path of ['api/v1/auth/session','mobile-management/state','mobile-management/screen']){
      calls=0;delays=[];
      globalThis.fetch=async request=>{
        assert.equal(request.url,'https://store-2-web.deckers.gy/employees/'+path);
        assert.equal(request.headers.get('Cookie'),'ss_mobile_device=fixture');
        assert.equal(await request.text(),'{}');
        if(++calls===1)return unavailable();
        return Response.json({ok:true},{headers:{'Set-Cookie':'ss_employee=fresh; Secure; HttpOnly'}});
      };
      const reply=await run(path);
      assert.equal(reply.status,200);
      assert.match(reply.headers.get('Set-Cookie'),/^__Secure-ss_employee_store_2=fresh;/);
      assert.deepEqual(delays,[1000]);
    }
    delays=[];calls=0;
    globalThis.fetch=async()=>{calls++;return unavailable();};
    assert.equal((await run('mobile-management/state')).status,503);
    assert.equal(calls,4);
    assert.deepEqual(delays,[1000,3000,7000]);
    calls=0;
    assert.equal((await run('mobile-management/state','x'.repeat(8193))).status,413);
    assert.equal(calls,0);
    for(const path of ['api/v1/auth/login','api/v1/auth/verify','api/v1/auth/logout','mobile-management/screen-api','mobile-management/network-challenge']){
      calls=0;
      assert.equal((await run(path)).status,503);
      assert.equal(calls,1);
    }
    for(const status of [401,403,429,502,503]){
      calls=0;
      globalThis.fetch=async()=>{calls++;return Response.json({error:{code:'OTHER'}},{status});};
      assert.equal((await run('api/v1/auth/session')).status,status);
      assert.equal(calls,1);
    }
    calls=0;
    globalThis.fetch=async()=>{calls++;throw new TypeError('disconnected');};
    assert.equal((await run('api/v1/auth/session')).status,503);
    assert.equal(calls,1);
  }finally{globalThis.fetch=original;globalThis.setTimeout=sleep;}
});
