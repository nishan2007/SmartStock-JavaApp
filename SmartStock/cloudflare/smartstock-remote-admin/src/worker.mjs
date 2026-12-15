// No database, credential storage or generic upstream URL. The primary signs
// a fresh challenge on its own connection before it can receive a request.
const paths = new Set([
  'devices/enroll','devices/claim','devices/metadata','devices/rotate','devices/auto-launch',
  'sessions/login','sessions/refresh','sessions/logout','sessions/stores','sessions/switch-store',
  'sessions/policy','sessions/badge-status','sessions/wallet-login','session/permissions',
  'remote/commands','cloud/update/latest','cloud/update/sign','configuration/read','sync/status',
  'reports/options','reports/load','reports/orders','reports/invoices','studio/branding',
  'studio/models/status','locations/list','catalog/search','catalog/identifier'
].map(name => '/v1/'+name));
const headers = {'Content-Type':'application/json','Cache-Control':'no-store','X-Content-Type-Options':'nosniff'};
function error(status,code='GATEWAY_UNAVAILABLE') {
  return Response.json({success:false,error:{code,message:status===503?'The Remote Admin server is offline.':'Request unavailable.',retryable:status===503}},
    {status,headers});
}
export function allowed(method,path) {
  return method==='GET' ? path==='/v1/health' : method==='POST' && paths.has(path);
}
export default {
  async fetch(request,env) {
    const url=new URL(request.url);
    if(url.search || url.hostname!=='remote.deckers.gy' || url.protocol!=='https:') return error(404,'NOT_FOUND');
    const upgrade=request.headers.get('Upgrade')?.toLowerCase()==='websocket';
    if(upgrade ? url.pathname!=='/primary' : !allowed(request.method,url.pathname)) return error(404,'NOT_FOUND');
    if(!env.PRIMARY_SPKI) return error(503);
    try {
      return await env.GATEWAY.get(env.GATEWAY.idFromName('store-1')).fetch(request);
    } catch { return error(503); }
  }
};
const bytes = text => Uint8Array.from(atob(text), c=>c.charCodeAt(0));
export async function verified(spki,nonce,signature) {
  try {
    const key=await crypto.subtle.importKey('spki',bytes(spki),{name:'RSASSA-PKCS1-v1_5',hash:'SHA-256'},false,['verify']);
    return await crypto.subtle.verify('RSASSA-PKCS1-v1_5',key,bytes(signature),
      new TextEncoder().encode('SmartStock Remote Admin v1\nremote.deckers.gy\n1\n'+nonce));
  } catch {return false;}
}
export class RemoteAdmin {
  constructor(state,env) {
    this.env=env;
    this.pending=new Map();
    this.rates=new Map();
    this.challenges=0;
  }
  connect(){
    if(this.challenges>=8) return error(429,'BUSY');
    const [client,socket]=Object.values(new WebSocketPair());
    socket.accept();
    const nonce=crypto.randomUUID();
    this.challenges++;
    let phase='challenge';
    const close=()=>{
      if(phase==='closed')return;
      if(phase!=='ready')this.challenges--;
      phase='closed';
      clearTimeout(timer);
      if(this.primary===socket) {
        this.primary=null;
        for(const finish of this.pending.values()) finish(error(503));
      }
      try{socket.close(1000,'Closed');}catch{}
    };
    const timer=setTimeout(close,10000);
    socket.addEventListener('close',close);
    socket.addEventListener('error',close);
    socket.addEventListener('message',async event=>{
      try {
        if(typeof event.data!=='string'||event.data.length>8*1024*1024) return close();
        const msg=JSON.parse(event.data);
        if(phase==='challenge'){
          phase='checking';
          if(!await verified(this.env.PRIMARY_SPKI,nonce,msg.signature)||phase!=='checking')return close();
          clearTimeout(timer);
          this.challenges--;
          phase='ready';
          if(this.primary) this.disconnect();
          this.primary=socket;
          this.disconnect=close;
          socket.send(JSON.stringify({ready:true}));
          return;
        }
        if(this.primary!==socket||phase!=='ready')return close();
        if(msg.ping){socket.send('{"pong":true}');return;}
        if(!Number.isInteger(msg.status)||msg.status<200||msg.status>599||typeof msg.body!=='string')return close();
        this.pending.get(msg.id)?.(new Response(msg.body,{status:msg.status,headers}));
      } catch {close();}
    });
    socket.send(JSON.stringify({nonce}));
    return new Response(null,{status:101,webSocket:client});
  }
  async fetch(request){
    const path=new URL(request.url).pathname;
    if(path==='/primary')return this.connect();
    if(!allowed(request.method,path))return error(404,'NOT_FOUND');
    const socket=this.primary;
    if(!socket)return error(503);
    const device=request.headers.get('X-SmartStock-Device')||'';
    const auth=request.headers.get('Authorization')||'';
    if(!device&&!['/v1/health','/v1/devices/enroll','/v1/devices/claim'].includes(path))return error(401,'DEVICE_CREDENTIAL_REQUIRED');
    if(device.length>512||auth.length>1024)return error(400,'INVALID_HEADER');
    const minute=Math.floor(Date.now()/60000);
    if(this.minute!==minute){this.minute=minute;this.rates.clear();}
    const key=(request.headers.get('CF-Connecting-IP')||'unknown')+':'+path;
    const count=(this.rates.get(key)||0)+1;
    if(count>(path==='/v1/devices/enroll'||path==='/v1/sessions/login'?10:120)||this.rates.size>=4096)return error(429,'BUSY');
    this.rates.set(key,count);
    const length=Number(request.headers.get('Content-Length'));
    let body='';
    if(request.method==='POST'){
      if(!request.body||length>131072||!request.headers.get('Content-Type')?.startsWith('application/json'))return error(413,'INVALID_BODY');
      const reader=request.body.getReader(),decoder=new TextDecoder();
      let total=0;
      while(true){
        const {done,value}=await reader.read();
        if(done)break;
        total+=value.byteLength;
        if(total>131072){await reader.cancel();return error(413,'INVALID_BODY');}
        body+=decoder.decode(value,{stream:true});
      }
      body+=decoder.decode();
    }
    if(this.pending.size>=16||socket!==this.primary)return error(503);
    const id=crypto.randomUUID();
    return new Promise(resolve=>{
      const finish=response=>{clearTimeout(timer);this.pending.delete(id);resolve(response);};
      const timer=setTimeout(()=>finish(error(503)),25000);
      this.pending.set(id,finish);
      try {socket.send(JSON.stringify({id,path,device,auth,body}));}catch{finish(error(503));}
    });
  }
}
