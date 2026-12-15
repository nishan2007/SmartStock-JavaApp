import {desk,reply,fail,uuid,hash,DAY,CHUNK,EXTENSIONS} from './document-inbox.js';
import {uploadAsset} from './document-page.js';

const host='upload.deckers.gy';
const token=()=>crypto.randomUUID()+crypto.randomUUID();
const valid=value=>typeof value==='string'&&value.length===72&&uuid(value.slice(0,36))&&uuid(value.slice(36));
const cookie='__Host-deckers-upload';
export function destinations(env,configured){
  const stores=[{id:Number(env.SKELDON_STORE_ID),name:'Skeldon'},{id:Number(env.ROSE_HALL_STORE_ID),name:'Rose Hall'}];
  if(stores[0].id===stores[1].id||stores.some(s=>!configured.some(o=>o.storeId===s.id)))throw Error('Configure both upload stores');
  return stores;
}
export const enabled=env=>env.CUSTOMER_ACCOUNTS==='true'&&env.DOCUMENT_UPLOADS==='true'&&!!env.DOCUMENTS&&!!env.UPLOADS;
async function issue(env,details){
  const pass=token();
  const issued=await desk(env,'pass:'+await hash(pass),'issue',{...details,use:'redeem',until:Date.now()+120000});
  if(!issued.ok)throw Error('Unavailable');
  return pass;
}

export async function customerUpload(env,session,receipts){
  if(!session.id||!session.identityKey||!session.identityRevision||!session.expires)return fail('Please sign in again.',401);
  const owner='customer:'+session.id;
  if(receipts)return desk(env,'receipts:'+owner,'receipts');
  const pass=await issue(env,{owner,guest:false,identityKey:session.identityKey,revision:session.identityRevision,
    expires:session.expires*1000,sender:{name:session.displayName||session.name,accountName:session.name,
      phone:session.contactPhone||session.phone,email:session.contactEmail||session.email,guest:false}});
  return reply({pass});
}

export async function internalDocuments(request,env,configured,read){
  const url=new URL(request.url),storeId=Number(url.searchParams.get('storeId'));
  const origin=configured.find(o=>o.storeId===storeId),secret=origin&&JSON.parse(env.ORIGIN_KEYS_JSON||'{}')[origin.instanceId];
  if(request.method!=='POST'||typeof secret!=='string'||secret.length<32||request.headers.get('X-Storefront-Instance')!==origin.instanceId||
    request.headers.get('X-Storefront-Key')!==secret)return fail('Forbidden',403);
  if(!destinations(env,configured).some(s=>s.id===storeId))return fail('Unknown destination',403);
  const {action,id,index,part}=JSON.parse(await read(request,2048));
  if(action==='qr'){
    const pass=await issue(env,{guest:true,storeId});
    return reply({url:'https://'+host+'/#pass='+pass,expiresAt:Date.now()+120000});
  }
  if(action==='pending')return desk(env,'store:'+storeId,'pending');
  if(!uuid(id)||!['manifest','received','download'].includes(action))return fail('Unknown operation.');
  return desk(env,'job:'+id,action,{storeId,index,part});
}

async function current(env,grant){
  if(grant.guest)return true;
  if(!grant.identityKey||!grant.revision||grant.expires<=Date.now())return false;
  const registry=env.STORES.get(env.STORES.idFromName('customer-identities'));
  const check=await registry.fetch(new Request('https://coordinator/customer-identity',{method:'POST',
    body:JSON.stringify({action:'REVISION',emailKey:grant.identityKey})}));
  return check.ok&&(await check.json()).revision===grant.revision;
}

export async function uploadRoute(request,env,configured,read,meta){
  const url=new URL(request.url);
  if(!enabled(env)||url.hostname!==host)return fail('Not found',404);
  if(['GET','HEAD'].includes(request.method))return uploadAsset(url.pathname,request.method);
  if(request.method!=='POST'||request.headers.get('Origin')!==url.origin||request.headers.get('X-Deckers-Upload')!=='1')
    return fail('Open the Deckers upload page.',403);
  const action=url.pathname.slice(1);
  if(!['redeem','session','begin','resume','part','submit','exit'].includes(action))return fail('Not found',404);
  const stores=destinations(env,configured);
  let body={};
  if(action!=='part'){
    try{body=JSON.parse(await read(request,65536));if(!body||typeof body!=='object'||Array.isArray(body))throw Error();}
    catch{return fail('Invalid upload details.');}
  }
  const ip=await hash(request.headers.get('CF-Connecting-IP')||'unknown');
  if(action==='redeem'){
    if(!valid(body.pass))return fail('Scan a current QR code or sign in.',401);
    const rate=await desk(env,'redeem:'+ip,'rate',{limit:120});
    if(!rate.ok)return rate;
    const result=await desk(env,'pass:'+await hash(body.pass),'redeem');
    if(!result.ok)return result;
    const grant=await result.json();
    if(!await current(env,grant))return fail('Please sign in again.',401);
    const key=token(),now=Date.now(),until=grant.guest?now+DAY:grant.expires;
    const issued=await desk(env,'session:'+await hash(key),'issue',{...grant,use:'session',until,
      owner:grant.guest?'guest:'+crypto.randomUUID():grant.owner,startUntil:grant.guest?now+1800000:until});
    if(!issued.ok)return issued;
    const resultCookie=reply({ok:true});
    resultCookie.headers.set('Set-Cookie',cookie+'='+key+'; Path=/; Secure; HttpOnly; SameSite=Strict; Max-Age='+Math.floor((until-now)/1000));
    return resultCookie;
  }
  const value=(request.headers.get('Cookie')||'').split(';').map(p=>p.trim()).find(p=>p.startsWith(cookie+'='))?.slice(cookie.length+1);
  if(!valid(value))return fail('Sign in or scan the QR code at your store.',401);
  const session='session:'+await hash(value);
  if(action==='exit'){
    await desk(env,session,'clear');
    const result=reply({ok:true});
    result.headers.set('Set-Cookie',cookie+'=; Path=/; Secure; HttpOnly; SameSite=Strict; Max-Age=0');
    return result;
  }
  const access=await desk(env,session,'session');
  if(!access.ok)return access;
  const grant=await access.json();
  if(!await current(env,grant))return fail('Your account has changed. Sign in again to resume.',401);
  const principal={owner:grant.owner,restrictedStore:grant.guest?grant.storeId:null};
  if(action==='session'){
    const visible=stores.filter(s=>!grant.guest||grant.storeId===s.id);
    for(const store of visible)store.address=(await meta(store.id))?.store?.address||'';
    return reply({guest:grant.guest,name:grant.sender?.name,stores:visible,extensions:EXTENSIONS,
      resumeKey:(await hash(grant.owner)).slice(0,24),startUntil:grant.startUntil});
  }
  const id=action==='part'?url.searchParams.get('id'):body.id;
  if(!uuid(id))return fail('Invalid reference.');
  const object='job:'+id;
  if(action==='part'){
    const index=Number(url.searchParams.get('index')),part=Number(url.searchParams.get('part')),digest=request.headers.get('X-Part-Digest');
    if(!request.body||Number(request.headers.get('Content-Length'))>CHUNK||!(/^[0-9a-f]{64}$/.test(digest||'')))return fail('Invalid part.');
    return desk(env,object,'part',{...principal,index,part,digest},request.body);
  }
  if(action==='begin'){
    if(grant.startUntil<=Date.now())return fail('Scan a fresh QR code or sign in to start a new upload.',401);
    const store=stores.find(s=>s.id===body.storeId);
    if(!store||grant.guest&&grant.storeId!==store.id)return fail('Confirm your store.',403);
    let sender=grant.sender;
    if(grant.guest){
      const name=typeof body.name==='string'?body.name.trim():'',phone=typeof body.phone==='string'?body.phone.trim():'';
      if(!name||name.length>150||/[\x00-\x1f\x7f]/.test(name)||phone&&
          (!/^[+]?[0-9 ()-]{7,32}$/.test(phone)||!/^\d{7,15}$/.test(phone.replace(/\D/g,''))))
        return fail('Enter your name and check the optional phone number.');
      sender={name,phone,guest:true};
    }
    const rate=await desk(env,'begin:'+(grant.guest?ip:grant.owner),'rate',{limit:grant.guest?30:20});
    if(!rate.ok)return rate;
    return desk(env,object,action,{...principal,id,storeId:store.id,storeName:store.name,sender,notes:body.notes,files:body.files});
  }
  return desk(env,object,action,principal);
}
