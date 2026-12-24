import {employeeOriginHost} from '../../employee-origin.mjs';

const HOST='deckersapps.deckers.gy';
const HOME='/employees/mobile-management/';
const NETWORK_SCRIPT=HOME+'store-network.js';
const NETWORK_DIRECTORY=HOME+'store-networks';
const COMPANY_APPROVAL_HEADER='X-Deckers-Company-Device';
const COMPANY_SESSION_HEADER='X-Deckers-Company-Session';
const STORE_ROUTE=/^\/employees\/stores\/([1-9][0-9]{0,8})(\/employees\/(?:api\/v1\/auth\/(?:session|login|verify|logout)|mobile-management\/(?:state|screen|screen-api|network-challenge)))$/;

async function storeNetworks(env){
  const stores=new Map((env.STORE_NETWORKS??[]).map(store=>[store.id,store]));
  if(env.MANAGED_STORE_DIRECTORY==='true'&&env.NETWORK_PROVISIONER){
    try{
      const response=await env.NETWORK_PROVISIONER.fetch('https://networking.deckers.gy/v1/store-directory',{
        signal:AbortSignal.timeout(2500)});
      if(response.ok){
        for(const store of await response.json()){
          if(Number.isInteger(store.id)&&store.id>0&&typeof store.name==='string'&&store.name.length<=100)
            stores.set(store.id,{id:store.id,name:store.name});
        }
      }
    }catch{/* Retain known stores if the directory is temporarily unavailable. */}
  }
  return [...stores.values()];
}

// These workspace reads check company approval before doing any session work.
// Never replay a login, screen API operation, or an ambiguous transport failure.
async function forwardStoreRequest(request,storeId,path,headers){
  const url='https://store-'+storeId+'-web.deckers.gy'+path;
  const send=body=>fetch(new Request(url,{
    method:'POST',headers,body,redirect:'manual',duplex:'half'
  }),{cf:{cacheTtl:0,cacheEverything:false}});
  if(!['/employees/api/v1/auth/session',HOME+'state',HOME+'screen'].includes(path))
    return send(request.body);

  // Bound buffering to the store's workspace request limit, including chunked bodies.
  const chunks=[];
  let size=0;
  if(request.body)for await(const chunk of request.body){
    size+=chunk.byteLength;
    if(size>8192)return new Response('Request too large',{status:413});
    chunks.push(chunk);
  }
  const body=new Blob(chunks);
  // Leave time for the store's own two 5s approval checks within the 25s browser timeout.
  const deadline=Date.now()+14000;
  let response=await send(body);
  for(const delay of [1000,3000,7000]){
    if(response.status!==503||Date.now()+delay>deadline)break;
    const failure=await response.clone().json().catch(()=>null);
    if(failure?.error?.code!=='DEVICE_APPROVAL_UNAVAILABLE')break;
    await new Promise(resolve=>setTimeout(resolve,delay));
    if(request.signal.aborted)return response;
    response=await send(body);
  }
  return response;
}

async function storeRequest(request,env,storeId,path){
  if(env.COMPANY_DEVICE_APPROVAL!=='true'||!(await storeNetworks(env)).some(store=>String(store.id)===storeId))
    return Response.json({ok:false,error:{code:'STORE_UNAVAILABLE',message:'This store is unavailable in the Deckers workspace.'}},{status:404});
  if(request.method!=='POST')return new Response('Method not allowed',{status:405});
  if(request.headers.get('Origin')!=='https://'+HOST)return new Response('This web origin is not allowed.',{status:403});

  const headers=new Headers({Origin:'https://'+HOST,'X-Deckers-Workspace-Store':storeId,[COMPANY_APPROVAL_HEADER]:'1'});
  for(const name of ['Content-Type','X-CSRF-Token','Idempotency-Key']){
    const value=request.headers.get(name);
    if(value!==null)headers.set(name,value);
  }
  const sessionName='__Secure-ss_employee_store_'+storeId;
  const cookies=(request.headers.get('Cookie')||'').split(';').map(part=>part.trim());
  const device=cookies.find(part=>part.startsWith('ss_mobile_device='));
  const session=cookies.find(part=>part.startsWith(sessionName+'='));
  const homeSession=cookies.find(part=>part.startsWith('ss_employee='))?.slice('ss_employee='.length);
  if(!homeSession||! /^[A-Za-z0-9_-]{32,128}$/.test(homeSession)){
    return Response.json({ok:false,error:{code:'COMPANY_SESSION_REQUIRED',message:'Sign in to Deckers Apps again.'}},
      {status:401,headers:{'Cache-Control':'no-store'}});
  }
  const homeHash=await crypto.subtle.digest('SHA-256',new TextEncoder().encode(homeSession));
  headers.set(COMPANY_SESSION_HEADER,Array.from(new Uint8Array(homeHash),byte=>byte.toString(16).padStart(2,'0')).join(''));
  if(device||session)headers.set('Cookie',[device,session&&'ss_employee'+session.slice(sessionName.length)].filter(Boolean).join('; '));
  const upstream=await forwardStoreRequest(request,storeId,path,headers);
  if(upstream.status>=300&&upstream.status<400)throw new Error('Unexpected store redirect');
  const result=new Headers(upstream.headers);
  result.delete('Set-Cookie');
  const setCookies=upstream.headers.getAll?.('Set-Cookie')??upstream.headers.getSetCookie();
  for(const cookie of setCookies){
    const match=/^ss_employee=([A-Za-z0-9_-]*);.*$/i.exec(cookie);
    if(!match)continue;
    const age=/;\s*Max-Age=(0|34560000)(?:;|$)/i.exec(cookie);
    result.append('Set-Cookie',`${sessionName}=${match[1]}; Path=/employees/stores/${storeId}/; Secure; HttpOnly; SameSite=Strict${age?'; Max-Age='+age[1]:''}`);
  }
  result.set('Cache-Control','no-store');
  return new Response(upstream.body,{status:upstream.status,headers:result});
}

export default {
  async fetch(request,env) {
    const url=new URL(request.url);
    if(url.hostname!==HOST)return new Response('Not found',{status:404});
    if(url.pathname.startsWith('/employees/stores/')){
      const route=STORE_ROUTE.exec(url.pathname);
      if(!route||url.search)return new Response('Not found',{status:404});
      try{return await storeRequest(request,env,route[1],route[2]);}
      catch{return Response.json({ok:false,error:{code:'STORE_UNAVAILABLE',message:'The selected store is unavailable.'}},{status:503,headers:{'Cache-Control':'no-store'}});}
    }
    if(url.pathname==='/')return Response.redirect('https://'+HOST+HOME+url.search+url.hash,302);
    if(url.pathname===NETWORK_DIRECTORY||url.pathname===NETWORK_SCRIPT){
      if(!['GET','HEAD'].includes(request.method))return new Response('Method not allowed',{status:405});
      if(url.pathname===NETWORK_DIRECTORY){
        return new Response(request.method==='HEAD'?null:JSON.stringify(await storeNetworks(env)),{
          headers:{'Content-Type':'application/json','Cache-Control':'no-store','X-Content-Type-Options':'nosniff'}
        });
      }
      const asset=await env.WORKSPACE_ASSETS.fetch(new Request(new URL('/store-network.js',url),{method:request.method}));
      const response=new Response(asset.body,asset);
      response.headers.set('Cache-Control','no-store');
      response.headers.set('X-Content-Type-Options','nosniff');
      return response;
    }
    if(url.pathname==='/scheduler/logo.png'){
      if(!['GET','HEAD'].includes(request.method))return new Response('Method not allowed',{status:405});
      const asset=await env.WORKSPACE_ASSETS.fetch(new Request(new URL('/schedule-logo.png',url),{method:request.method}));
      const response=new Response(asset.body,asset);
      response.headers.set('X-Content-Type-Options','nosniff');
      return response;
    }
    if(url.pathname!=='/employees'&&!url.pathname.startsWith('/employees/'))return new Response('Not found',{status:404});
    if(!['GET','HEAD','POST'].includes(request.method))return new Response('Method not allowed',{status:405});
    if(request.method==='POST'&&request.headers.get('Origin')!=='https://'+HOST)return new Response('This web origin is not allowed.',{status:403});
    const headers=new Headers(request.headers);
    for(const name of ['Forwarded','X-Forwarded-Host','X-Forwarded-For',COMPANY_APPROVAL_HEADER])headers.delete(name);
    if(url.pathname!==HOME+'company-device')headers.delete(COMPANY_SESSION_HEADER);
    const workspaceScript=url.pathname===HOME+'app.js'&&['GET','HEAD'].includes(request.method);
    if(workspaceScript){
      headers.delete('Cookie');
      headers.delete('Authorization');
    }
    url.hostname=employeeOriginHost(env);
    try {
      const upstream=await fetch(new Request(url,{method:workspaceScript?'GET':request.method,headers,body:request.method==='POST'?request.body:undefined,redirect:'manual',duplex:'half'}),{cf:{cacheTtl:0,cacheEverything:false}});
      if(request.method==='POST'&&upstream.status===403) {
        const body=await upstream.clone().json().catch(()=>null);
        if(['ORIGIN_DENIED','ORIGIN_INVALID'].includes(body?.error?.code))return Response.json({ok:false,error:{code:'SERVER_UPDATE_REQUIRED',message:'Install SmartStock 1.1.131 or later on the store server to enable this Deckers address.'}},{status:503,headers:{'Cache-Control':'no-store'}});
      }
      const response=new Response(request.method==='HEAD'?null:upstream.body,upstream);
      response.headers.set('Cache-Control','no-store');
      response.headers.set('X-Content-Type-Options','nosniff');
      response.headers.set('Referrer-Policy','no-referrer');
      if(url.pathname===HOME&&request.method==='GET'&&response.ok&&response.headers.get('Content-Type')?.startsWith('text/html')){
        return new HTMLRewriter().on('head',{element(head){
          if(env.COMPANY_DEVICE_APPROVAL==='true')head.append('<meta name="deckers-company-device-approval" content="enabled">',{html:true});
          head.append(`<script src="${NETWORK_SCRIPT}" defer></script>`,{html:true});
        }}).transform(response);
      }
      return response;
    }catch{return Response.json({ok:false,error:{code:'STORE_UNAVAILABLE',message:'The store server is unavailable. Please try again.'}},{status:503,headers:{'Cache-Control':'no-store'}});}
  }
};
