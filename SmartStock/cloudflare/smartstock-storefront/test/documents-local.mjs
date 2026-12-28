// Exercise the bundled Worker with Wrangler's local workerd, SQLite Durable Objects and simulated private R2.
import assert from 'node:assert/strict';
import {createRequire} from 'node:module';
import {instanceId,originSecrets} from './origin-fixture.mjs';
import {CHUNK,hash} from '../src/document-inbox.js';
import {mkdtemp,rm,statfs} from 'node:fs/promises';
import {tmpdir} from 'node:os';
import path from 'node:path';
const require=createRequire(import.meta.url);
const wrangler=createRequire(require.resolve('wrangler'));
const {Miniflare,convertV4MiniflareOptions}=wrangler('miniflare'),{build}=wrangler('esbuild');
const {outputFiles}=await build({entryPoints:['src/index.js'],format:'esm',bundle:true,write:false,target:'es2022'});
const ORIGINS_JSON=JSON.stringify([1,2].map(storeId=>({storeId,instanceId:instanceId(storeId),url:'https://store-'+storeId+'.invalid'})));
const large=process.env.DECKERS_TEST_LARGE==='1';
const dir=await mkdtemp(path.join(tmpdir(),'deckers-local-r2-'));
const mf=new Miniflare({...convertV4MiniflareOptions({
  modules:true,script:outputFiles[0].text,compatibilityDate:'2026-09-24',
  bindings:{ORIGINS_JSON,ORIGIN_KEYS_JSON:originSecrets,CANONICAL_HOST:'www.deckers.gy',
    SKELDON_STORE_ID:'1',ROSE_HALL_STORE_ID:'2',CUSTOMER_ACCOUNTS:'true',DOCUMENT_UPLOADS:'true',BROWSE_ONLY:'true'},
  durableObjects:{DOCUMENTS:{className:'DocumentInbox',useSQLite:true},STORES:{className:'StoreCoordinator',useSQLite:true},CAPTURES:{className:'StudioCapture',useSQLite:true}},
  r2Buckets:['UPLOADS'],outboundService:()=>{throw Error('Unexpected outbound request');}
}),resourcePersistencePath:dir});
let cookie='';
const internal=(storeId,body)=>mf.dispatchFetch('https://www.deckers.gy/shop/internal/documents?storeId='+storeId,
  {method:'POST',headers:{'X-Storefront-Instance':instanceId(storeId),'X-Storefront-Key':JSON.parse(originSecrets)[instanceId(storeId)]},body:JSON.stringify(body)});
const send=async(path,body)=>{
  const file=body instanceof Uint8Array;
  const res=await mf.dispatchFetch('https://upload.deckers.gy/'+path,{method:'POST',
    headers:{cookie,Origin:'https://upload.deckers.gy','X-Deckers-Upload':'1',...(file?{'X-Part-Digest':await hash(body)}:{})},
    body:file?body:JSON.stringify(body)});
  if(path==='redeem')cookie=res.headers.get('set-cookie')?.split(';')[0];
  const data=await res.json();
  assert.equal(res.status,200,path+' '+JSON.stringify(data));return data;
};
try{
  const qr=await (await internal(1,{action:'qr'})).json();
  await send('redeem',{pass:qr.url.split('pass=')[1]});
  assert.equal((await send('session',{})).stores[0].name,'Skeldon');
  const id=crypto.randomUUID();
  const first=new Uint8Array(CHUNK).fill(1),second=new Uint8Array([1,4,9,16]);
  await send('begin',{id,storeId:1,notes:'A4',name:'Guest Example',files:[{name:'image.png',size:CHUNK+4},{name:'small.pdf',size:4}]});
  await send('part?id='+id+'&index=0&part=0',first);
  assert.equal((await send('resume',{id})).files[0].digests[0],await hash(first));
  await send('part?id='+id+'&index=0&part=1',second);
  await send('part?id='+id+'&index=1&part=0',second);
  assert.equal((await send('submit',{id})).receipt.count,2);
  assert.deepEqual((await (await internal(1,{action:'pending'})).json()).jobs,[id]);
  assert.equal((await internal(2,{action:'download',id,index:0,part:1})).status,403);
  const download=await internal(1,{action:'download',id,index:0,part:1});
  assert.equal(download.status,200);
  assert.deepEqual(new Uint8Array(await download.arrayBuffer()),second);
  assert.equal((await internal(1,{action:'received',id})).status,200);
  assert.equal((await internal(1,{action:'manifest',id})).status,410);
  console.log('Local Worker, Durable Objects and R2 multipart delivery passed.');
  if(large){
    // The first job's acknowledged files still count until the cleanup alarm finishes.
    await new Promise(resolve=>setTimeout(resolve,2500));
    const space=await statfs(dir);
    assert.ok(space.bavail*space.bsize>12e9,'Full-size simulation requires 12 GB of free temporary space.');
    const id=crypto.randomUUID();
    const files=[2e9,1e9].map((size,index)=>({size,name:'sample-'+index+'.mp4'}));
    await send('begin',{id,storeId:1,notes:'Limit test',name:'Local Test',files});
    const bytes=new Uint8Array(CHUNK);
    for(const [index,file] of files.entries()){
      console.log('Uploading '+file.size+' bytes');
      for(let offset=0,part=0;offset<file.size;offset+=CHUNK,part++){
        bytes.fill(1+index);new DataView(bytes.buffer).setInt32(4,part);
        await send('part?id='+id+'&index='+index+'&part='+part,bytes.subarray(0,Math.min(CHUNK,file.size-offset)));
      }
      console.log('Uploaded and confirmed '+file.size+' bytes');
    }
    assert.equal((await send('submit',{id})).receipt.count,files.length);
    const manifest=await (await internal(1,{action:'manifest',id})).json();
    for(const [index,file] of files.entries()){
      assert.equal(manifest.files[index].size,file.size);
      let length=0;
      for(const [part,checksum] of manifest.files[index].digests.entries()){
        const result=await internal(1,{action:'download',id,index,part});
        assert.equal(result.status,200);
        const body=await result.arrayBuffer();length+=body.byteLength;
        assert.equal(await hash(body),checksum);
      }
      assert.equal(length,file.size);
      console.log('Read back and verified '+length+' bytes');
    }
    assert.equal((await internal(1,{action:'received',id})).status,200);
  }
}finally{
  await mf.dispose();
  if(path.dirname(dir)===path.resolve(tmpdir())&&/^deckers-local-r2-[a-zA-Z0-9]{6}$/.test(path.basename(dir)))
    await rm(dir,{recursive:true,force:true,maxRetries:5});
}
