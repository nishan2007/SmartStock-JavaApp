import {X509Certificate,createHash,createHmac,randomBytes,verify} from 'node:crypto';

const keyRelay='/v1/store-keys/relay';
const keyForward='/store-keys-forward';
const keyPeer='/v1/store-keys/peer';
const peers={
  '/v1/overseas/relay':{name:'overseas',path:'/employees/api/v1/overseas-peer',limit:6*1024*1024,
    headers:['X-SmartStock-Overseas-Store','X-SmartStock-Overseas-Time','X-SmartStock-Overseas-Signature']},
  '/v1/custom-orders/relay':{name:'custom-orders',path:'/employees/api/v1/custom-orders-peer',limit:2*1024*1024,
    headers:['X-SmartStock-Order-Store','X-SmartStock-Order-Time','X-SmartStock-Order-Signature']},
  '/v1/loyalty/relay':{name:'loyalty',path:'/v1/loyalty/peer',limit:65536,
    headers:['X-Loyalty-Origin','X-Loyalty-Time','X-Loyalty-Signature']}
};
const paths=new Set(['/v1/provision','/v1/dns/present','/v1/dns/cleanup',keyRelay,...Object.keys(peers)]);
const json=(body,status=200)=>Response.json(body,{status,headers:{'Cache-Control':'no-store','X-Content-Type-Options':'nosniff'}});
class Denied extends Error { constructor(status,message){super(message);this.status=status;} }
const reject=(status,message)=>{throw new Denied(status,message);};
const keyError=(status,code,message,retryable=false)=>json({error:{code,message,retryable}},status);
const keyRelayEnabled=env=>env.PROVISION_REMOTE_ACCESS==='true'&&env.PROVISION_STORE_KEYS==='true';
export const hash=value=>createHash('sha256').update(value).digest('hex');
export const canonical=(path,time,nonce,body)=>`POST\n${path}\n${time}\n${nonce}\n${hash(body)}`;
export function privateAddress(value){
  if(typeof value!=='string'||!/^\d{1,3}(\.\d{1,3}){3}$/.test(value))return false;
  const b=value.split('.').map(Number);
  return b.every((n,i)=>n>=0&&n<=255&&String(n)===value.split('.')[i])&&
    (b[0]===10||(b[0]===172&&b[1]>=16&&b[1]<=31)||(b[0]===192&&b[1]===168));
}
export function names(locationId,domain='deckers.gy'){
  if(!Number.isSafeInteger(locationId)||locationId<=0||domain!=='deckers.gy')reject(400,'Invalid store identity.');
  return {lanHost:`store-${locationId}-lan.${domain}`,websiteHost:`store-${locationId}-web.${domain}`,adminHost:`store-${locationId}-admin.${domain}`};
}
function keyHost(locationId,domain){
  names(locationId,domain);
  return `store-${locationId}-keys.${domain}`;
}
function storefrontHost(locationId,domain){
  names(locationId,domain);
  return `store-${locationId}-shop.${domain}`;
}
function storefrontStores(env){
  if(env.PROVISION_STOREFRONT!=='true')return [];
  const stores=JSON.parse(env.STOREFRONT_STORE_IDS||'[]');
  if(!Array.isArray(stores)||stores.length>32||stores.some(id=>!Number.isSafeInteger(id)||id<1||id>999999999))
    throw new Error('Invalid storefront allowlist.');
  return [...new Set(stores)];
}
export async function listStorefrontOrigins(env){
  if(env.PROVISION_STOREFRONT_ENROLLMENT!=='true')return [];
  const stores=await Promise.all(storefrontStores(env).map(async id=>{
    try{
      const response=await env.STORES.get(env.STORES.idFromName(String(id))).fetch('https://store.internal/storefront-entry');
      return response.ok?await response.json():null;
    }catch{return null;}
  }));
  return stores.filter(Boolean);
}
export function hostKeys(values){
  if(!Array.isArray(values)||values.length>6||values.some(key=>typeof key!=='string'||
    ! /^(ssh-ed25519|ssh-rsa|ecdsa-sha2-nistp(?:256|384|521)) [A-Za-z0-9+/=]{40,8192}$/.test(key)))reject(400,'Invalid SSH host public keys.');
  return values;
}
export function authenticate(request,body,now=Date.now()){
  const time=request.headers.get('X-SmartStock-Time')||'',nonce=request.headers.get('X-SmartStock-Nonce')||'';
  if(!/^\d{13}$/.test(time)||Math.abs(now-Number(time))>120000||! /^[a-f0-9-]{36}$/.test(nonce))reject(401,'Expired or invalid server proof.');
  try {
    const encoded=request.headers.get('X-SmartStock-Certificate')||'';
    if(encoded.length>12000)reject(401,'Invalid server proof.');
    const cert=new X509Certificate(Buffer.from(encoded,'base64'));
    if(cert.publicKey.asymmetricKeyType!=='rsa'||cert.publicKey.asymmetricKeyDetails.modulusLength<2048)reject(401,'Invalid server key.');
    if(now<Date.parse(cert.validFrom)||now>Date.parse(cert.validTo))reject(401,'Expired server identity.');
    if(!verify('sha256',Buffer.from(canonical(new URL(request.url).pathname,time,nonce,body)),cert.publicKey,
      Buffer.from(request.headers.get('X-SmartStock-Signature')||'','base64')))reject(401,'Invalid server proof.');
    const payload=JSON.parse(body);
    if(payload.upstreamTlsName && !cert.checkHost(payload.upstreamTlsName))reject(401,'Upstream name does not match server identity.');
    return {fingerprint:hash(cert.raw),nonce,time:Number(time)};
  }catch(error){if(error instanceof Denied)throw error;reject(401,'Invalid server proof.');}
}
async function checked(response){
  if(!response.ok)throw new Error('Provisioning dependency unavailable.');
  return response.json();
}
export async function activeServer(env,payload,fingerprint){
  if(!/^[a-f0-9-]{36}$/.test(payload.serverInstanceId||''))reject(400,'Invalid server identity.');
  const origin=new URL(env.SUPABASE_URL);
  if(origin.protocol!=='https:'||origin.username||origin.password||origin.pathname!=='/')throw new Error('Invalid registry configuration.');
  const result=await checked(await fetch(new URL('/rest/v1/rpc/smartstock_server_registry',origin),{
    method:'POST',headers:{apikey:env.SUPABASE_SERVER_KEY,'Content-Type':'application/json',
      ...(env.SUPABASE_SERVER_KEY?.startsWith('eyJ')?{Authorization:`Bearer ${env.SUPABASE_SERVER_KEY}`}:{})},
    body:JSON.stringify({p_action:'LIST',p_payload:{location_id:payload.locationId}}),signal:AbortSignal.timeout(10000)}));
  const server=result.servers?.find(s=>s.serverInstanceId===payload.serverInstanceId);
  if(!server||server.locationId!==payload.locationId||server.role!=='PRIMARY'||
    server.certificateFingerprint?.toLowerCase()!==fingerprint||!Number.isSafeInteger(server.generation)||server.generation<=0)
    reject(403,'Only the registered active store server can provision network access.');
  return server;
}
export default {async fetch(request,env){
  try {
    const path=new URL(request.url).pathname;
    if(env.PROVISION_LAN!=='true')return json({error:'Automatic provisioning is not enabled.'},503);
    if(request.method==='GET'&&path==='/v1/store-directory'&&env.PROVISION_STORE_DIRECTORY==='true')
      return await env.STORES.get(env.STORES.idFromName('directory')).fetch('https://store.internal/directory');
    const directory=/^\/v1\/stores\/([1-9][0-9]{0,8})\/ssh-host-keys$/.exec(path);
    if(request.method==='GET'&&directory){
      const location=Number(directory[1]);names(location,env.BASE_DOMAIN);
      return await env.STORES.get(env.STORES.idFromName(String(location))).fetch(new Request('https://store.internal/host-keys'));
    }
    if(request.method!=='POST'||!paths.has(path))return json({error:'Not found.'},404);
    const peer=peers[path];
    const limit=peer?.limit??16384;
    if(Number(request.headers.get('Content-Length')||0)>limit)return json({error:'Request too large.'},413);
    const reader=request.body?.getReader();let body='',length=0;
    if(!reader)reject(400,'A signed request body is required.');
    const decoder=new TextDecoder();
    for(;;){const part=await reader.read();if(part.done)break;length+=part.value.byteLength;if(length>limit){await reader.cancel();reject(413,'Request too large.');}body+=decoder.decode(part.value,{stream:true});}
    body+=decoder.decode();
    const proof=authenticate(request,body),payload=JSON.parse(body);
    names(payload.locationId,env.BASE_DOMAIN);
    if(path===keyRelay){
      if(!keyRelayEnabled(env))
        return keyError(503,'KEY_ROUTE_NOT_READY','Automatic Store Keys routing is unavailable.',true);
      names(payload.targetLocationId,env.BASE_DOMAIN);
      if(payload.targetLocationId===payload.locationId||typeof payload.request!=='string'||
        Buffer.byteLength(payload.request)>8192)reject(400,'Invalid store key route.');
      const keyRequest=JSON.parse(payload.request);
      if(keyRequest?.targetLocationId!==payload.targetLocationId||
        keyRequest.body?.locationId!==payload.targetLocationId||
        !['list','history','resolve','count','label','pair','retire','checkout','return'].includes(keyRequest.action))
        reject(400,'Invalid store key route.');
    }
    if(peer){
      if(env.PROVISION_STORE_PEERS!=='true')reject(503,'Managed store peer routing is disabled.');
      names(payload.targetLocationId,env.BASE_DOMAIN);
      if(payload.targetLocationId===payload.locationId||typeof payload.request!=='string')reject(400,'Invalid store peer route.');
      const value=JSON.parse(payload.request);
      if(peer.name==='overseas'&&(value?.target!==payload.targetLocationId||value.workflow?.locationId!==payload.targetLocationId))
        reject(400,'Invalid Overseas Orders destination.');
      if(peer.name==='loyalty'&&(value?.authorityLocationId!==payload.targetLocationId||
        !['SETTINGS','BALANCE','RESERVE','APPLY','MERGE','RELEASE'].includes(value.action)))reject(400,'Invalid loyalty destination.');
      if(peer.name==='custom-orders'&&(value?.target!==payload.targetLocationId||
        !['CAPABILITIES','LIST','READ','FILE','DELIVER','PRODUCTION','TILL','TILL_ACK','STOCK','STOCK_ASSIGN','STOCK_OPTIONS','PRICING','AMENDMENT'].includes(value.action)))reject(400,'Invalid custom order destination.');
    }
    // Only the Worker binding can call this object. Never forward user-supplied
    // identity headers to the object; reconstruct its trusted envelope here.
    const authorized=await env.STORES.get(env.STORES.idFromName(String(payload.locationId))).fetch(new Request('https://store.internal'+path,{
      method:'POST',body:JSON.stringify({payload,proof})}));
    if(path==='/v1/provision'&&authorized.ok&&env.PROVISION_STORE_DIRECTORY==='true'){
      const result=await authorized.json();
      if(result.staffVerified&&typeof payload.storeName==='string'&&/^[^\p{C}]{1,100}$/u.test(payload.storeName.trim())){
        const entry={id:payload.locationId,name:payload.storeName.trim(),generation:result.generation};
        try{await env.STORES.get(env.STORES.idFromName('directory')).fetch('https://store.internal/directory',{
          method:'POST',body:JSON.stringify(entry)});}catch{/* Connector setup remains valid. Retry directory publishing on next enrollment. */}
      }
      return json(result);
    }
    if((path!==keyRelay&&!peer)||!authorized.ok) return authorized;
    // Release the source object's queue before addressing the destination.
    return await env.STORES.get(env.STORES.idFromName(String(payload.targetLocationId))).fetch(new Request('https://store.internal'+(peer?'/peer-forward':keyForward),{
      method:'POST',body:JSON.stringify({origin:payload.locationId,target:payload.targetLocationId,request:payload.request,relay:path})}));
  }catch(error){return json({error:error instanceof Denied?error.message:'Provisioning unavailable.'},error.status||503);}
}};

export class StoreNetwork {
  constructor(state,env){this.state=state;this.env=env;this.tail=Promise.resolve();}
  fetch(request){
    if(new URL(request.url).pathname===keyForward)return this.forwardKeys(request);
    if(new URL(request.url).pathname==='/peer-forward')return this.forwardPeer(request);
    const run=this.tail.then(()=>this.handle(request));this.tail=run.catch(()=>{});return run;
  }
  async forwardPeer(internal){
    try{
      const {origin,target,request,relay}=await internal.json(),peer=peers[relay];
      const saved=await this.state.storage.get('network');
      const credential=saved?.peerKeys?.[peer?.name];
      if(this.env.PROVISION_STORE_PEERS!=='true'||!peer||saved?.locationId!==target||!saved.peerReady||!credential)
        reject(503,'The selected store is still setting up its peer route.');
      const active=await activeServer(this.env,{locationId:target,serverInstanceId:saved.instanceId},saved.fingerprint);
      if(active.generation!==saved.generation)reject(503,'The selected store is renewing its peer route.');
      const host=peer.name==='loyalty'?keyHost(target,this.env.BASE_DOMAIN):names(target,this.env.BASE_DOMAIN).websiteHost;
      const stamp=String(Math.floor(Date.now()/1000));
      const data=(peer.name==='loyalty'?'':`${peer.path}\n`)+`${origin}\n${stamp}\n${request}`;
      const signature=createHmac('sha256',credential).update(data).digest('hex');
      const [originHeader,timeHeader,signatureHeader]=peer.headers;
      const response=await fetch('https://'+host+peer.path,{method:'POST',redirect:'manual',signal:AbortSignal.timeout(12500),body:request,
        headers:{'Content-Type':'application/json',[originHeader]:String(origin),[timeHeader]:stamp,[signatureHeader]:signature,'X-SmartStock-Managed-Peer':'1'}});
      if(response.status>=300&&response.status<400||!response.headers.get('Content-Type')?.startsWith('application/json'))
        reject(503,'The selected store peer is unreachable.');
      return new Response(response.body,{status:response.status,headers:{'Content-Type':'application/json','Cache-Control':'no-store'}});
    }catch(error){return json({error:error instanceof Denied?error.message:'The selected store peer is unreachable.'},error.status||503);}
  }
  async forwardKeys(internal){
    const {origin,target,request}=await internal.json();
    const saved=await this.state.storage.get('network');
    if(!keyRelayEnabled(this.env)||saved?.locationId!==target||!saved.keyRelayReady||!saved.keyRelayKey)
      return keyError(503,'KEY_ROUTE_NOT_READY','The selected store is still setting up its automatic Store Keys route.',true);
    try {
      const active=await activeServer(this.env,{locationId:target,serverInstanceId:saved.instanceId},saved.fingerprint);
      if(active.generation!==saved.generation)
        return keyError(503,'KEY_ROUTE_NOT_READY','The selected store is renewing its automatic Store Keys route.',true);
      const time=String(Math.floor(Date.now()/1000));
      const signature=createHmac('sha256',saved.keyRelayKey).update(`${keyPeer}\n${origin}\n${time}\n${request}`).digest('hex');
      const response=await fetch('https://'+keyHost(target,this.env.BASE_DOMAIN)+keyPeer,{
        method:'POST',redirect:'manual',signal:AbortSignal.timeout(8000),body:request,
        headers:{'Content-Type':'application/json','X-Store-Key-Origin':String(origin),
          'X-Store-Key-Time':time,'X-Store-Key-Signature':signature}});
      if(response.status>=300&&response.status<400||!response.headers.get('Content-Type')?.startsWith('application/json'))throw new Error('Store offline');
      return new Response(response.body,{status:response.status,headers:{'Content-Type':'application/json','Cache-Control':'no-store'}});
    } catch {
      return keyError(503,'KEY_STORE_UNREACHABLE','Could not reach the selected store over its automatic Store Keys route.',true);
    }
  }
  async api(path,method='GET',body){
    const response=await checked(await fetch('https://api.cloudflare.com/client/v4'+path,{method,
      headers:{Authorization:`Bearer ${this.env.CF_API_TOKEN}`,'Content-Type':'application/json'},
      ...(body===undefined?{}:{body:JSON.stringify(body)}),signal:AbortSignal.timeout(10000)}));
    if(!response.success)throw new Error('Network provider rejected the operation.');
    return response.result;
  }
  async dns(name,type,content,proxied=false,previous){
    const base=`/zones/${this.env.CF_ZONE_ID}/dns_records`;
    const records=await this.api(base+'?name='+encodeURIComponent(name));
    if(records.length>1)reject(409,'Conflicting hostname records require administrator review.');
    const existing=records[0];
    if(existing&&(existing.type!==type||existing.content!==content)&&
      (!previous||existing.type!==previous.type||existing.content!==previous.content))
      reject(409,'An existing hostname belongs to another configuration.');
    if(existing&&existing.type===type&&existing.content===content&&existing.proxied===proxied)return existing;
    return this.api(base+(existing?'/'+existing.id:''),existing?'PUT':'POST',{name,type,content,proxied,ttl:proxied?1:60});
  }
  async ensureTunnel(record,field,name){
    if(record[field])return record[field];
    const path=`/accounts/${this.env.CF_ACCOUNT_ID}/cfd_tunnel`;
    const list=await this.api(path+'?is_deleted=false&name='+encodeURIComponent(name));
    const matches=list.filter(t=>t.name===name);
    if(matches.length>1)reject(409,'Duplicate store tunnels need administrator review.');
    const tunnel=matches[0]||await this.api(path,'POST',{name,config_src:'cloudflare'});
    record[field]=tunnel.id;
    await this.state.storage.put('network',record);
    return tunnel.id;
  }
  async storefront(record,server){
    const path=`/accounts/${this.env.CF_ACCOUNT_ID}/cfd_tunnel`;
    const host=storefrontHost(server.locationId,this.env.BASE_DOMAIN);
    const id=await this.ensureTunnel(record,'storefrontTunnelId',`smartstock-storefront-${server.locationId}-${server.serverInstanceId}`);
    const configuration={config:{ingress:[
      {hostname:host,path:'^/shop/internal/(template-submit|studio-photo-queue)$',service:'http_status:404'},
      {hostname:host,path:'^/shop(/.*)?$',service:'https://127.0.0.1:8449',originRequest:{
        originServerName:record.upstreamTlsName,caPool:record.caPath}},
      {service:'http_status:404'}]}};
    const digest=hash(JSON.stringify(configuration));
    if(record.storefrontConfigurationHash!==digest){
      await this.api(`${path}/${id}/configurations`,'PUT',configuration);
      record.storefrontConfigurationHash=digest;
      await this.state.storage.put('network',record);
    }
    await this.dns(host,'CNAME',id+'.cfargotunnel.com',true,
      record.previousStorefrontTunnel?{type:'CNAME',content:record.previousStorefrontTunnel+'.cfargotunnel.com'}:undefined);
    return {storefrontHost:host,storefrontTunnelId:id,storefrontTunnelToken:await this.api(`${path}/${id}/token`)};
  }
  async remote(record,hosts,server,storeKeys=false,auxiliary={},storePeers=false){
    const account=`/accounts/${this.env.CF_ACCOUNT_ID}`;
    if(!this.env.ADMIN_ACCESS_POLICY_ID||!this.env.ADMIN_ACCESS_TEAM)reject(503,'Administrator access policy must be configured first.');
    const keys=JSON.parse(this.env.ADMIN_SSH_PUBLIC_KEYS_JSON||'[]');
    if(!Array.isArray(keys)||keys.length>4||keys.some(key=>typeof key!=='string'||! /^(ssh-ed25519|ssh-rsa) [A-Za-z0-9+/=]{40,8192}$/.test(key)))
      throw new Error('Invalid approved SSH public keys.');
    // Confirm the pre-approved reusable policy exists. Never create an Everyone,
    // Bypass or service-token policy on behalf of an enrolling store server.
    const policy=await this.api(account+'/access/policies/'+this.env.ADMIN_ACCESS_POLICY_ID);
    if(policy.decision!=='allow'||!policy.include?.length||!policy.include.every(r=>r.email?.email||r.group?.id)||
      !policy.require?.some(r=>r.auth_method?.auth_method==='mfa'))reject(503,'Administrator policy must require MFA and an explicit identity group.');
    if(!record.accessApp){
      const name='SmartStock store '+server.locationId+' administration';
      const apps=await this.api(account+'/access/apps?per_page=1000');
      const matches=apps.filter(app=>app.domain===hosts.adminHost);
      if(matches.length>1)reject(409,'Duplicate administrator applications need review.');
      const app=matches[0]||await this.api(account+'/access/apps','POST',{name,
        domain:hosts.adminHost,type:'self_hosted',session_duration:'1h',
        policies:[{id:this.env.ADMIN_ACCESS_POLICY_ID}],app_launcher_visible:false});
      if(app.name!==name||app.type!=='self_hosted'||app.domain!==hosts.adminHost||!app.aud||
        app.policies?.length!==1||app.policies[0].id!==this.env.ADMIN_ACCESS_POLICY_ID)
        reject(409,'Administrator application policy requires review.');
      record.accessApp=app.id;record.accessAud=app.aud;
      await this.state.storage.put('network',record);
    }
    await this.ensureTunnel(record,'tunnelId',`smartstock-store-${server.locationId}-${server.serverInstanceId}`);
    const keysHost=keyHost(server.locationId,this.env.BASE_DOMAIN);
    const tls={originServerName:record.upstreamTlsName,caPool:record.caPath};
    // Jetty validates the request Host against the certificate on the peer listener.
    const peerTls={...tls,httpHostHeader:record.upstreamTlsName};
    const supportHost=`store-${server.locationId}-support.${this.env.BASE_DOMAIN}`;
    const extra=[];
    if(auxiliary.studio)extra.push({hostname:supportHost,path:'^(/shop/internal/(template-submit|studio-photo-queue)|/v1/installer/authenticate)$',
      service:'https://127.0.0.1:8449',originRequest:tls});
    if(auxiliary.scheduler)extra.push({hostname:supportHost,path:'^/scheduler(/.*)?$',service:'https://127.0.0.1:8446',originRequest:tls});
    if(auxiliary.careers)extra.push({hostname:supportHost,path:'^/register(/.*)?$',service:'https://127.0.0.1:8448',originRequest:tls});
    if(auxiliary.wallet)extra.push({hostname:supportHost,path:'^/wallet/enroll/.*$',service:'http://127.0.0.1:8447'});
    const configuration={config:{ingress:[
      {hostname:hosts.websiteHost,path:'^/employees(/.*)?$',service:'https://127.0.0.1:8450',originRequest:{
        originServerName:record.upstreamTlsName,caPool:record.caPath}},
      {hostname:hosts.adminHost,service:'ssh://127.0.0.1:22',originRequest:{access:{required:true,
        teamName:this.env.ADMIN_ACCESS_TEAM,audTag:[record.accessAud]}}},
      ...(storeKeys?[{hostname:keysHost,path:'^'+keyPeer+'$',service:'https://127.0.0.1:8451',
        originRequest:peerTls}]:[]),
      ...(storePeers?[{hostname:keysHost,path:'^/v1/loyalty/peer$',service:'https://127.0.0.1:8451',originRequest:peerTls}]:[]),
      ...extra,
      {service:'http_status:404'}]}};
    const configurationHash=hash(JSON.stringify(configuration));
    if(record.configurationHash!==configurationHash){
      await this.api(account+`/cfd_tunnel/${record.tunnelId}/configurations`,'PUT',configuration);
      record.configurationHash=configurationHash;await this.state.storage.put('network',record);
    }
    const content=record.tunnelId+'.cfargotunnel.com';
    for(const name of [hosts.websiteHost,hosts.adminHost,...(storeKeys||storePeers?[keysHost]:[]),...(extra.length?[supportHost]:[])])await this.dns(name,'CNAME',content,true,
      record.previousTunnel?{type:'CNAME',content:record.previousTunnel+'.cfargotunnel.com'}:undefined);
    return {tunnelId:record.tunnelId,tunnelToken:await this.api(account+`/cfd_tunnel/${record.tunnelId}/token`),sshPublicKeys:keys};
  }
  async handle(request){
    try {
      if(request.method==='GET'&&new URL(request.url).pathname==='/storefront-entry'){
        const saved=await this.state.storage.get('network');
        if(this.env.PROVISION_STOREFRONT_ENROLLMENT!=='true'||!saved?.storefrontEdgeKey||
          !saved.storefrontTunnelId||!storefrontStores(this.env).includes(saved.locationId))reject(404,'Storefront is unavailable.');
        const active=await activeServer(this.env,{locationId:saved.locationId,serverInstanceId:saved.instanceId},saved.fingerprint);
        if(active.generation!==saved.generation)reject(404,'Storefront registration is changing.');
        return json({storeId:saved.locationId,instanceId:saved.instanceId,edgeKey:saved.storefrontEdgeKey});
      }
      if(new URL(request.url).pathname==='/directory'){
        if(request.method==='GET'){
          const records=await this.state.storage.list({prefix:'store:'});
          return json([...records.values()].map(({id,name})=>({id,name})).sort((a,b)=>a.id-b.id));
        }
        const entry=await request.json(),key='store:'+entry.id;
        const saved=await this.state.storage.get(key);
        if(!saved||entry.generation>=saved.generation)await this.state.storage.put(key,entry);
        return json({ok:true});
      }
      if(request.method==='GET'&&new URL(request.url).pathname==='/host-keys'){
        const saved=await this.state.storage.get('network');
        if(!saved?.sshHostKeys?.length)reject(404,'Verified SSH host keys are not available yet.');
        await activeServer(this.env,{locationId:saved.locationId,serverInstanceId:saved.instanceId},saved.fingerprint);
        return json({locationId:saved.locationId,host:names(saved.locationId,this.env.BASE_DOMAIN).adminHost,hostKeys:hostKeys(saved.sshHostKeys)});
      }
      const {payload,proof}=await request.json(),hosts=names(payload.locationId,this.env.BASE_DOMAIN);
      const path=new URL(request.url).pathname;
      if(Math.abs(Date.now()-proof.time)>120000)reject(401,'Expired server proof.');
      const server=await activeServer(this.env,payload,proof.fingerprint);
      const used=await this.state.storage.get('nonces')||{};
      for(const [nonce,time] of Object.entries(used))if(time<Date.now()-240000)delete used[nonce];
      if(used[proof.nonce])reject(409,'This request was already used.');
      if(Object.keys(used).length>=1000)reject(429,'Provisioning rate limit reached.');
      used[proof.nonce]=proof.time;await this.state.storage.put('nonces',used);
      if(path===keyRelay)return json({ok:true});
      if(peers[path]){
        const source=await this.state.storage.get('network');
        if(!source?.peerReady||source.instanceId!==server.serverInstanceId||source.generation!==server.generation)
          reject(503,'This store is still setting up its peer route.');
        return json({ok:true});
      }
      let record=await this.state.storage.get('network')||{};
      if(record.generation>server.generation)reject(403,'This server generation has been replaced.');
      if(record.instanceId&&record.instanceId!==server.serverInstanceId){
        // Fence the old connector before exposing its replacement. Existing SSH
        // sessions may require separate termination during the server handover.
        for(const id of [record.tunnelId,record.storefrontTunnelId].filter(Boolean))
          await this.api(`/accounts/${this.env.CF_ACCOUNT_ID}/cfd_tunnel/${id}/configurations`,
            'PUT',{config:{ingress:[{service:'http_status:404'}]}});
        record={...record,previousTunnel:record.tunnelId,tunnelId:null,configurationHash:null,sshHostKeys:[],caPath:null,upstreamTlsName:null,
          previousStorefrontTunnel:record.storefrontTunnelId,storefrontTunnelId:null,storefrontConfigurationHash:null,storefrontEdgeKey:null,
          keyRelayReady:false,keyRelayKey:null,peerReady:false,peerKeys:null};
      }
      record.instanceId=server.serverInstanceId;record.generation=server.generation;
      record.locationId=payload.locationId;record.fingerprint=proof.fingerprint;
      if(path==='/v1/provision'){
        let lanReady=false,lanError;
        if(payload.lanAddress!=null){
          if(!privateAddress(payload.lanAddress))reject(400,'Select a private store LAN address.');
          try{
            await this.dns(hosts.lanHost,'A',payload.lanAddress,false,record.lanAddress?{type:'A',content:record.lanAddress}:undefined);
            record.lanAddress=payload.lanAddress;
            await this.state.storage.put('network',record);
            lanReady=true;
          }catch(error){
            if(payload.independentRoutes!==true)throw error;
            lanError=error instanceof Denied?error.message:'Store LAN DNS setup will retry.';
          }
        }else if(payload.managedRouting!==true)reject(400,'Select a private store LAN address.');
        if(payload.sshHostKeys)record.sshHostKeys=hostKeys(payload.sshHostKeys);
        // The path is a fixed per-user installation location supplied only to the
        // verified connector configuration, never used as a command or URL.
        if(payload.caPath&&!/^(?:[A-Za-z]:[\\/]|\/)[^\r\n"\x00]{1,400}\.pem$/.test(payload.caPath))reject(400,'Invalid public CA path.');
        if(payload.caPath){
          if(typeof payload.upstreamTlsName!=='string'||! /^[A-Za-z0-9.-]{1,253}$/.test(payload.upstreamTlsName))reject(400,'Invalid upstream TLS name.');
          record.caPath=payload.caPath;record.upstreamTlsName=payload.upstreamTlsName;
        }
        await this.state.storage.put('network',record);
        let remote={remoteReady:false,serverUpdateRequired:payload.managedRouting!==true};
        const supportsRemote=this.env.PROVISION_REMOTE_ACCESS==='true'&&record.caPath&&payload.managedRouting===true;
        const storeKeys=supportsRemote&&keyRelayEnabled(this.env)&&payload.storeKeyRouting===true;
        const storePeers=supportsRemote&&this.env.PROVISION_STORE_PEERS==='true'&&payload.storePeerRouting===true;
        const extra=JSON.parse(this.env.SMARTSTOCK_AUXILIARY_ROUTES||'{}')[payload.locationId]||{};
        const allowedStorefront=storefrontStores(this.env).includes(payload.locationId);
        const sessionKey=this.env.STOREFRONT_SESSION_KEY||'';
        const enroll=allowedStorefront&&this.env.PROVISION_STOREFRONT_ENROLLMENT==='true'&&payload.enrollStorefront===true;
        const enrollmentReady=enroll&&/^[A-Za-z0-9+/]{43}=$/.test(sessionKey)&&Buffer.from(sessionKey,'base64').toString('base64')===sessionKey;
        const auxiliary={studio:enrollmentReady||extra.studio===true&&payload.storefrontRouting===true,
          scheduler:extra.scheduler===true,careers:extra.careers===true,wallet:extra.wallet===true};
        if(record.keyRelayReady&&!storeKeys){
          record.keyRelayReady=false;await this.state.storage.put('network',record);
        }
        if(record.peerReady&&!storePeers){record.peerReady=false;await this.state.storage.put('network',record);}
        if(supportsRemote){
          try{remote={remoteReady:true,...await this.remote(record,hosts,server,storeKeys,auxiliary,storePeers)};}
          catch(error){
            if(payload.independentRoutes!==true)throw error;
            remote.remoteError=error instanceof Denied?error.message:'SmartStock connector setup will retry.';
          }
        }
        if(enroll&&!enrollmentReady)remote.storefrontError='The company storefront session key is missing or invalid.';
        if(record.storefrontEdgeKey&&payload.enrollStorefront===false&&payload.storefrontRouting===true){
          record.storefrontEdgeKey=null;
          await this.state.storage.put('network',record);
        }
        if(storeKeys&&remote.remoteReady){
          record.keyRelayKey ||= randomBytes(32).toString('hex');
          record.keyRelayReady=true;
          await this.state.storage.put('network',record);
          remote.storeKeyRelayKey=record.keyRelayKey;
        }
        if(storePeers&&remote.remoteReady){
          record.peerKeys||={overseas:randomBytes(32).toString('hex'),loyalty:randomBytes(32).toString('hex')};
          record.peerKeys['custom-orders']||=randomBytes(32).toString('hex');
          record.peerReady=true;
          await this.state.storage.put('network',record);
          remote.storePeerKeys=record.peerKeys;
        }
        if(remote.remoteReady&&this.env.PROVISION_STORE_DIRECTORY==='true'){
          try{
            const response=await fetch('https://'+hosts.websiteHost+'/employees/health',{redirect:'manual',signal:AbortSignal.timeout(3500)});
            if(response.ok&&response.headers.get('Content-Type')?.startsWith('application/json')){
              const health=await response.json();
              remote.staffVerified=health.ok===true&&health.locationId===payload.locationId;
            }
          }catch{/* A new connector may start after this provisioning response. */}
        }
        const wantsStorefront=allowedStorefront&&(enrollmentReady||payload.storefrontRouting===true);
        if(wantsStorefront&&auxiliary.studio&&remote.remoteReady){
          try{
            Object.assign(remote,await this.storefront(record,server));
            if(enrollmentReady){
              if(!record.storefrontEdgeKey){
                record.storefrontEdgeKey=randomBytes(32).toString('hex');
                await this.state.storage.put('network',record);
              }
              remote.storefrontSettings={origin:'https://www.deckers.gy',instanceId:server.serverInstanceId,
                edgeKey:record.storefrontEdgeKey,sessionKey};
            }
          }
          catch(error){remote.storefrontError=error instanceof Denied?error.message:'Storefront connector setup will retry.';}
        }
        return json({...hosts,generation:server.generation,...(payload.independentRoutes===true?{lanReady,lanError}:{}),...remote});
      }
      if(payload.recordName!==`_acme-challenge.${hosts.lanHost}`||! /^[A-Za-z0-9_-]{43}$/.test(payload.value||''))
        reject(403,'DNS changes are limited to this store certificate challenge.');
      const base=`/zones/${this.env.CF_ZONE_ID}/dns_records`,records=await this.api(base+'?type=TXT&name='+encodeURIComponent(payload.recordName));
      const matching=records.filter(r=>r.type==='TXT'&&r.content===payload.value);
      if(path==='/v1/dns/present'&&!matching.length)await this.api(base,'POST',{type:'TXT',name:payload.recordName,content:payload.value,ttl:60});
      if(path==='/v1/dns/cleanup')for(const item of matching)await this.api(base+'/'+item.id,'DELETE');
      return json({ok:true});
    }catch(error){return json({error:error instanceof Denied?error.message:'Provisioning unavailable.'},error.status||503);}
  }
}
