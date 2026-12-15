import worker,{DocumentInbox,StoreCoordinator} from '../src/index.js';
import {instanceId,originSecrets} from './origin-fixture.mjs';

export class Storage{
  data=new Map();
  async setAlarm(value){this.alarm=value;}
  async deleteAlarm(){this.alarm=null;}
  async deleteAll(){this.data.clear();}
  async get(key){return structuredClone(this.data.get(key));}
  async delete(key){this.data.delete(key);}
  async put(key,value){
    if(typeof key==='object')for(const [k,v] of Object.entries(key))await this.put(k,v);
    else this.data.set(key,structuredClone(value));
  }
  async list({prefix,limit,startAfter=''}){return new Map([...this.data].filter(([key])=>key.startsWith(prefix)&&key>startAfter).sort().slice(0,limit));}
}
function namespace(Type,env){
  const objects=new Map();
  return {idFromName:name=>name,get(name){
    if(!objects.has(name))objects.set(name,new Type({storage:new Storage()},env));
    const obj=objects.get(name);
    return {obj,fetch:(url,options)=>obj.fetch(typeof url==='string'?new Request(url,options):url)};
  }};
}
class Bucket{
  uploads=new Map();files=new Map();
  async createMultipartUpload(path){const uploadId=crypto.randomUUID();this.uploads.set(uploadId,[]);return {uploadId};}
  resumeMultipartUpload(path,id){
    return {uploadPart:async(n,bytes)=>{this.uploads.get(id)[n-1]=Buffer.from(bytes);return {partNumber:n,etag:'part'+n};},
      complete:async parts=>{
        const file=Buffer.concat(parts.map(p=>this.uploads.get(id)[p.partNumber-1]));
        this.files.set(path,file);this.uploads.delete(id);return {size:file.length};
      },abort:async()=>this.uploads.delete(id)};
  }
  async head(path){return this.files.has(path)?{size:this.files.get(path).length}:null;}
  async get(path,{range}){return {body:this.files.get(path).subarray(range.offset,range.offset+range.length)};}
  async delete(path){this.files.delete(path);}
}
export function fixture(){
  const stores=[1,2].map(storeId=>({storeId,instanceId:instanceId(storeId),url:'https://store-'+storeId+'.example.invalid'}));
  const env={ORIGINS_JSON:JSON.stringify(stores),ORIGIN_KEYS_JSON:originSecrets,CANONICAL_HOST:'www.deckers.gy',
    SKELDON_STORE_ID:'1',ROSE_HALL_STORE_ID:'2',CUSTOMER_ACCOUNTS:'true',DOCUMENT_UPLOADS:'true',BROWSE_ONLY:'true',UPLOADS:new Bucket()};
  env.DOCUMENTS=namespace(DocumentInbox,env);env.STORES=namespace(StoreCoordinator,env);
  for(const {storeId} of stores)env.STORES.get(String(storeId)).obj.state.storage.data.set('snapshot:meta',
    {store:{id:storeId,name:storeId===1?'Skeldon':'Rose Hall',address:storeId===1?'Corriverton, Berbice':'Rose Hall Town, Berbice'}});
  const internal=(storeId,body)=>worker.fetch(new Request('https://www.deckers.gy/shop/internal/documents?storeId='+storeId,
    {method:'POST',headers:{'X-Storefront-Instance':instanceId(storeId),'X-Storefront-Key':JSON.parse(originSecrets)[instanceId(storeId)]},body:JSON.stringify(body)}),env);
  const upload=(path,body={},cookie='',digest)=>worker.fetch(new Request('https://upload.deckers.gy/'+path,
    {method:'POST',headers:{Cookie:cookie,Origin:'https://upload.deckers.gy','X-Deckers-Upload':'1',...(digest?{'X-Part-Digest':digest}:{})},
      body:digest?body:JSON.stringify(body)}),env);
  const redeem=async pass=>(await upload('redeem',{pass})).headers.get('set-cookie')?.split(';')[0];
  const qr=async id=>(await (await internal(id,{action:'qr'})).json()).url.split('pass=')[1];
  return {env,internal,upload,redeem,qr};
}
