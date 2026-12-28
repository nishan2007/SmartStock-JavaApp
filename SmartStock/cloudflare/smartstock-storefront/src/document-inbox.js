// One durable object per submission, session, store index or customer receipt book.
// Requests to this class are created by the Worker. The browser never selects a principal.
export const CHUNK=8*1024*1024;
export const DAY=86400000;
export const EXTENSIONS='pdf doc docx xls xlsx ppt pptx odt ods odp rtf txt csv jpg jpeg png heic heif webp gif bmp tif tiff svg psd ai eps cdr zip mp3 wav m4a mp4 mov webm stl 3mf';
const allowed=new Set(EXTENSIONS.split(' '));
export const uuid=value=>typeof value==='string'&&/^[a-f0-9]{8}-[a-f0-9]{4}-4[a-f0-9]{3}-[89ab][a-f0-9]{3}-[a-f0-9]{12}$/.test(value);
const safeName=name=>typeof name==='string'&&name.length>0&&name.length<=180&&name.trim()===name&&
  !/^[.]|[\x00-\x1f\x7f\\/:*?"<>|\u202a-\u202e\u2066-\u2069]|\.(?:exe|bat|js|sh|ps1|com|scr|lnk|cmd|msi|vbs|dll|jar)\./i.test(name)&&
  !/^(?:con|aux|prn|nul|com\d|lpt\d)\./i.test(name)&&name.includes('.')&&allowed.has(name.split('.').pop().toLowerCase());
export const reply=(data,status=200)=>Response.json(data,{status,headers:{'Cache-Control':'no-store','Referrer-Policy':'no-referrer','X-Content-Type-Options':'nosniff'}});
export const fail=(message,status=400)=>reply({message},status);
export const hash=async value=>Array.from(new Uint8Array(await crypto.subtle.digest('SHA-256',typeof value==='string'?new TextEncoder().encode(value):value)),v=>v.toString(16).padStart(2,'0')).join('');
export function desk(env,name,action,payload={},body){
  const stub=env.DOCUMENTS.get(env.DOCUMENTS.idFromName(name));
  const init={method:'POST',body:body||JSON.stringify(payload)};
  if(body){init.headers={'X-Part':JSON.stringify(payload)};init.duplex='half';}
  return stub.fetch(new Request('https://documents/'+action,init));
}
export function validateFiles(files){
  if(!Array.isArray(files)||!files.length||files.length>100)return 'Choose between 1 and 100 files.';
  let total=0;
  for(const f of files){
    if(!f||!safeName(f.name))return 'Choose a supported file and use a simple filename.';
    if(!Number.isSafeInteger(f.size)||f.size<=0||f.size>2_000_000_000)return 'Each file must be non-empty and at most 2 GB.';
    total+=f.size;
  }
  if(total>3_000_000_000)return 'Choose up to 3 GB per submission.';
}
const key=(job,index)=>'intake/'+job.storeId+'/'+job.id+'/'+index;
const waiting=job=>'waiting:'+job.submittedAt+':'+job.id;
const receipt=job=>({id:job.id,storeId:job.storeId,storeName:job.storeName,count:job.files.length,submittedAt:job.submittedAt,expiresAt:job.expiresAt});
const partCount=f=>Math.ceil(f.size/CHUNK);
const fileInfo=({name,size})=>({name,size});
const expired=()=>fail('This upload has expired. Start a new submission.',410);
const denied=()=>fail('This upload is unavailable.',403);
const ok=()=>reply({ok:true});
const budget=(env,action,id,size)=>desk(env,'shared-upload-budget',action,{id,size});

// One serialized ledger across stores. Keep reservations through outages and
// month boundaries. Only successful cleanup releases space.
async function usage(storage,action,{id,size},now){
  const state=await storage.get('usage')||{held:{}};
  if(action==='release'){
    delete state.held[id];
  }else{
    const day=Math.floor(now/DAY);
    if(state.day!==day)Object.assign(state,{day,writes:0,reads:0});
    if(action==='readBudget'){
      if(++state.reads>100_000)return fail('Daily download limit reached. Retry tomorrow.',429);
    }else{
      // A part can create a multipart upload, upload a part and complete it.
      if(++state.writes>8_000)return fail('Daily upload limit reached. Retry tomorrow.',429);
      if(!Object.hasOwn(state.held,id)){
        const sizes=Object.values(state.held);
        if(sizes.length>=1000||sizes.reduce((sum,n)=>sum+n,size)>3_000_000_000)
          return fail('Upload storage is full. Please try again later.',429);
        state.held[id]=size;
      }else if(state.held[id]!==size)return fail('Upload size changed.',409);
    }
  }
  await storage.put('usage',state);
  return ok();
}

async function exactBytes(stream,size){
  if(!stream)return;
  const reader=stream.getReader(),out=new Uint8Array(size);
  let written=0;
  try{
    while(true){
      const {done,value}=await reader.read();
      if(done)break;
      if(written+value.byteLength>size){await reader.cancel();return;}
      out.set(value,written);written+=value.byteLength;
    }
    if(written===size)return out;
  }finally{reader.releaseLock();}
}
export class DocumentInbox {
  constructor(state,env){this.storage=state.storage;this.env=env;this.tail=Promise.resolve();}
  serial(fn){
    const run=this.tail.then(fn);
    this.tail=run.catch(()=>{});
    return run;
  }
  fetch(request){return this.serial(()=>this.handle(request));}
  alarm(){return this.serial(()=>this.clean());}
  async handle(request){
    const action=new URL(request.url).pathname.slice(1),s=this.storage,now=Date.now();
    const b=action==='part'?JSON.parse(request.headers.get('X-Part')):await request.json();
    if(['writeBudget','readBudget','release'].includes(action))return usage(s,action,b,now);
    if(action==='rate'){
      const prior=await s.get('counter'),fresh=!prior||prior.until<=now;
      const counter=fresh?{until:now+3600000,count:1}:{...prior,count:prior.count+1};
      if(fresh)await s.setAlarm(counter.until);
      await s.put('counter',counter);
      return counter.count<=b.limit?ok():fail('Too many uploads. Please try again later.',429);
    }
    if(action==='issue'){
      await s.setAlarm(b.until);await s.put('grant',b);return ok();
    }
    if(action==='redeem'||action==='session'){
      const grant=await s.get('grant');
      if(!grant||grant.until<=now||grant.use!==action)return fail('Sign in again or scan a current store code.',401);
      if(action==='redeem'&&!grant.guest)await s.delete('grant');
      return reply(grant);
    }
    if(action==='clear'){await s.delete('grant');return ok();}
    if(action==='enqueue'){await s.put(b.key,{id:b.id,expiresAt:b.expiresAt});return ok();}
    if(action==='dequeue'){await s.delete(b.key);return ok();}
    if(action==='pending'){
      const jobs=[];
      // Rotate full pages so failures at the front cannot starve later submissions.
      const cursor=await s.get('cursor'),page={prefix:'waiting:',limit:100};
      let entries=await s.list(cursor?{...page,startAfter:cursor}:page);
      if(!entries.size&&cursor)entries=await s.list(page);
      if(entries.size===page.limit)await s.put('cursor',[...entries.keys()].at(-1));
      else if(cursor)await s.delete('cursor');
      for(const [k,row] of entries){
        if(row.expiresAt<=now)await s.delete(k);
        else jobs.push(row.id);
      }
      return reply({jobs});
    }
    if(action==='record'){
      const recent=await s.get('recent')||[];
      await s.put('recent',[b,...recent.filter(r=>r.id!==b.id)].sort((a,b)=>b.submittedAt-a.submittedAt).slice(0,100));
      return ok();
    }
    if(action==='receipts')return reply({receipts:await s.get('recent')||[]});

    let job=await s.get('job');
    if(action==='begin'&&!job){
      const error=validateFiles(b.files);
      if(error)return fail(error);
      if(!uuid(b.id)||typeof b.notes!=='string'||b.notes.length>2000||b.notes.includes('\0'))return fail('Check the instructions and upload reference.');
      job={id:b.id,owner:b.owner,storeId:b.storeId,storeName:b.storeName,notes:b.notes,
        sender:b.sender,files:b.files.map(fileInfo),expiresAt:now+DAY};
      await s.setAlarm(job.expiresAt);
      await s.put('job',job);
    }
    if(!job||job.expiresAt<=now)return expired();
    if(['manifest','download','received'].includes(action)){
      if(job.storeId!==b.storeId||!job.submittedAt)return denied();
      if(action==='received'){
        job.received=true;
        await s.setAlarm(now+1000);await s.put('job',job);
        await this.withdraw(job);
        return ok();
      }
      if(job.received)return expired();
      if(action==='manifest'){
        const files=[];
        for(let i=0;i<job.files.length;i++){
          const parts=await s.get('parts:'+i);
          files.push({...fileInfo(job.files[i]),digests:parts.map(p=>p.digest)});
        }
        return reply({...receipt(job),sender:job.sender,notes:job.notes,files,chunkSize:CHUNK});
      }
      const file=job.files[b.index];
      if(!file||!Number.isInteger(b.index)||!Number.isInteger(b.part)||b.part<0||b.part>=partCount(file))return fail('Invalid part.');
      const offset=CHUNK*b.part,length=Math.min(CHUNK,file.size-offset);
      const allowance=await budget(this.env,'readBudget',job.id);
      if(!allowance.ok)return allowance;
      const object=await this.env.UPLOADS.get(key(job,b.index),{range:{offset,length}});
      if(!object)return fail('File is unavailable.',503);
      return new Response(object.body,{headers:{'Content-Type':'application/octet-stream','Cache-Control':'no-store','X-Content-Type-Options':'nosniff'}});
    }
    if(job.owner!==b.owner||b.restrictedStore&&job.storeId!==b.restrictedStore)return denied();
    if(job.submittedAt){
      if(!job.published&&!job.received)await this.publish(job);
      return reply({receipt:receipt(job)});
    }
    if(action==='begin'||action==='resume'){
      if(action==='begin'&&(validateFiles(b.files)||b.storeId!==job.storeId||JSON.stringify(b.files.map(fileInfo))!==JSON.stringify(job.files.map(fileInfo))||b.notes!==job.notes))
        return fail('The selected files or instructions changed. Start a new upload.',409);
      const files=[];
      for(let i=0;i<job.files.length;i++){
        const parts=await s.get('parts:'+i)||[];
        files.push({...fileInfo(job.files[i]),digests:parts.map(p=>p.digest),complete:!!job.files[i].complete});
      }
      return reply({id:job.id,storeId:job.storeId,files,notes:job.notes,chunkSize:CHUNK,expiresAt:job.expiresAt});
    }
    if(action==='part')return this.part(job,b,request.body);
    if(action==='submit'){
      if(!job.files.every(f=>f.complete))return fail('Finish uploading each file first.',409);
      job.submittedAt=now;job.expiresAt=now+14*DAY;
      await s.setAlarm(now+60000);
      await s.put('job',job);
      await this.publish(job);
      return reply({receipt:receipt(job)});
    }
    return fail('Unknown operation.');
  }
  async part(job,b,stream){
    const f=job.files[b.index],s=this.storage,bucket=this.env.UPLOADS;
    if(!Number.isInteger(b.index)||!f||!Number.isInteger(b.part)||b.part<0||b.part>=partCount(f))return fail('Invalid file part.');
    const tag='parts:'+b.index,parts=await s.get(tag)||[];
    if(b.part>parts.length)return fail('Resume the upload in order.',409);
    if(b.part<parts.length){
      if(parts[b.part].digest!==b.digest)return fail('Please select the original file.',409);
      if(f.complete||parts.length<partCount(f))return ok();
    }
    const path=key(job,b.index);
    let bytes;
    if(b.part===parts.length){
      bytes=await exactBytes(stream,Math.min(CHUNK,f.size-b.part*CHUNK));
      if(!bytes||await hash(bytes)!==b.digest)return fail('The file part was corrupted. Please retry.',422);
      if(!b.part&&((bytes[0]===77&&bytes[1]===90)||(bytes[0]===127&&bytes[1]===69&&bytes[2]===76&&bytes[3]===70)))
        return fail('Executable files cannot be uploaded.',415);
    }
    const allowance=await budget(this.env,'writeBudget',job.id,job.files.reduce((sum,file)=>sum+file.size,0));
    if(!allowance.ok)return allowance;
    if(bytes){
      if(!f.uploadId){
        const created=await bucket.createMultipartUpload(path,{httpMetadata:{contentType:'application/octet-stream'}});
        f.uploadId=created.uploadId;await s.put('job',job);
      }
      const part=await bucket.resumeMultipartUpload(path,f.uploadId).uploadPart(b.part+1,bytes);
      parts.push({partNumber:b.part+1,etag:part.etag,digest:b.digest});
      await s.put(tag,parts);
    }
    if(parts.length===partCount(f)){
      // A response can disappear after R2 commits the object. A retry must not repeat that upload.
      const object=await bucket.head(path)||await bucket.resumeMultipartUpload(path,f.uploadId)
        .complete(parts.map(({partNumber,etag})=>({partNumber,etag})));
      if(object.size!==f.size)return fail('File size verification failed.',409);
      f.complete=true;delete f.uploadId;
      await s.put('job',job);
    }
    return ok();
  }
  async publish(job){
    const s=this.storage;
    if(!job.sender.guest&&!(await desk(this.env,'receipts:'+job.owner,'record',receipt(job))).ok)throw Error('Recording receipt failed');
    if(!(await desk(this.env,'store:'+job.storeId,'enqueue',{key:waiting(job),id:job.id,expiresAt:job.expiresAt})).ok)throw Error('Queue unavailable');
    job.published=true;
    await s.put('job',job);await s.setAlarm(job.expiresAt);
  }
  async withdraw(job){
    if(!(await desk(this.env,'store:'+job.storeId,'dequeue',{key:waiting(job)})).ok)throw Error('Queue unavailable');
  }
  async clean(){
    const s=this.storage,job=await s.get('job'),now=Date.now();
    if(!job){
      const until=(await s.get('grant'))?.until||(await s.get('counter'))?.until;
      if(until>now)await s.setAlarm(until);else await s.deleteAll();
      return;
    }
    if(!job.received&&job.expiresAt>now){
      if(job.submittedAt&&!job.published){
        await s.setAlarm(Math.min(job.expiresAt,now+60000));await this.publish(job);
      }else await s.setAlarm(job.expiresAt);
      return;
    }
    // Schedule retries before external I/O. Remove temporary bytes immediately after store acknowledgement.
    await s.setAlarm(now+60000);
    if(job.submittedAt)await this.withdraw(job);
    const bucket=this.env.UPLOADS;
    let i=job.cleanupIndex||0;
    for(let end=Math.min(i+12,job.files.length);i<end;i++){
      const path=key(job,i),f=job.files[i];
      if(f.uploadId&&!await bucket.head(path)){
        try{await bucket.resumeMultipartUpload(path,f.uploadId).abort();}
        catch(error){if(!/NoSuchUpload|does not exist|10024/.test(String(error)))throw error;}
      }
      await bucket.delete(path);
      await s.delete('parts:'+i);
    }
    if(i<job.files.length){job.cleanupIndex=i;await s.put('job',job);await s.setAlarm(now+1000);return;}
    if(!(await budget(this.env,'release',job.id)).ok)throw Error('Storage release failed');
    if(job.received&&job.expiresAt>now){
      // Keep only an idempotent acknowledgement for receipt retries, never filenames, contacts or notes.
      const minimal={...receipt(job),owner:job.owner,received:true,published:true,files:Array(job.files.length).fill({})};
      minimal.cleanupIndex=i;
      await s.put('job',minimal);await s.setAlarm(job.expiresAt);
    }else{await s.deleteAll();await s.deleteAlarm();}
  }
}
