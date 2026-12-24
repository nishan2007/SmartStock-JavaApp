// Local tooling only. No register or preview data goes into the production bundle.
import {spawn} from 'node:child_process';
import {delimiter,resolve} from 'node:path';
import {createInterface} from 'node:readline';
import {fileURLToPath} from 'node:url';
import {isPlaqueItem,serviceItemGallery} from '../src/serviceItemGallery.mjs';

const site='https://www.deckers.gy';
const stores=new Map([[1,'Skeldon'],[2,'Rose Hall']]);
const customLists=['sublimationProducts','businessCardsProducts','largeFormatPrintingProducts','laserProducts'];
const items=catalog=>[...customLists.flatMap(key=>catalog[key]||[]),...(catalog.customItemCategories||[]).flatMap(c=>c.items||[])];
const hasCustom=catalog=>!!(catalog.shirts?.length||items(catalog).length);
const normal=name=>String(name).toLowerCase().replaceAll(' ','');
const photoLimit=8_000_000;

export function checkCatalog(catalog,id){
  if(!stores.has(id)||catalog?.locationId!==id||catalog.store?.id!==id||normal(catalog.store.name)!==normal(stores.get(id))||
    catalog.settings?.location_id!==id||catalog.settings.currency!=='GYD'||!Array.isArray(catalog.products)||
    !Number.isFinite(Date.parse(catalog.capturedAt)))throw Error('Unexpected Deckers store identity or catalogue format.');
}

// Never forward a browser URL, headers, credentials, cookies, or POST body upstream.
async function readCatalog(storeId){
  const response=await fetch(site+'/shop/api/v1/catalog',{
    method:'POST',redirect:'error',signal:AbortSignal.timeout(20000),
    headers:{Origin:site,'Content-Type':'application/json','X-Storefront-Request':'same-origin'},
    body:JSON.stringify({storeId})
  });
  if(!response.ok)throw Error('The public Deckers catalogue is unavailable for '+stores.get(storeId)+'.');
  const catalog=await response.json();
  checkCatalog(catalog,storeId);
  return catalog;
}

export function raster(bytes){
  if(!bytes?.length||bytes.length>photoLimit)return;
  let type;
  if(bytes.subarray(0,3).toString('hex')==='ffd8ff')type='image/jpeg';
  else if(bytes.subarray(0,8).toString('hex')==='89504e470d0a1a0a')type='image/png';
  else if(bytes.toString('ascii',0,4)==='RIFF'&&bytes.toString('ascii',8,12)==='WEBP')type='image/webp';
  else if(/^GIF8[79]a$/.test(bytes.toString('ascii',0,6)))type='image/gif';
  if(type)return {bytes,type};
}

async function registerInput(skeldon,roseHall,sharedStock){
  const root=fileURLToPath(new URL('../../',import.meta.url));
  const build=resolve(root,process.env.SMARTSTOCK_PREVIEW_BUILD||'target');
  const classpath=[resolve(build,'classes'),resolve(build,'dependency','*')].join(delimiter);
  const child=spawn('java',['-Xmx320m','-XX:ActiveProcessorCount=2','-Djava.awt.headless=true','-Dsmartstock.environment=production',
    '-cp',classpath,'website/test/PreviewInventory.java'],
    {cwd:root,windowsHide:true,stdio:['pipe','pipe','ignore'],timeout:150_000});
  const exit=new Promise(resolve=>{
    child.once('error',()=>resolve(-1));
    child.once('close',resolve);
  });
  const input={
    sharedStock,needRoseHall:sharedStock?skeldon.products.some(p=>!roseHall.stockForListings?.[1]?.products?.[p.id]):!roseHall.products.length,
    listings:skeldon.products.filter(p=>sharedStock||p.image).map(({id,sku,name,size,color})=>({id,sku,name,size,color})),
    shirts:skeldon.shirts?.map(({id,name,variants})=>({id,name,onlyVariantId:variants.length===1?variants[0].id:null}))||[]
  };
  const photos=new Map();
  let stock,done=false,bytes=0;
  child.stdin.on('error',()=>{}); // Exit code handles compilation or classpath errors.
  const lines=createInterface({input:child.stdout});
  child.stdin.end(JSON.stringify(input)+'\n');
  try{
    for await(const line of lines){
      if(!line.startsWith('{'))continue;
      const record=JSON.parse(line);
      if(record.stock)stock=record.stock;
      if(record.done)done=true;
      if(record.photo){
        const image=raster(Buffer.from(record.data,'base64'));
        if(!image)continue;
        bytes+=image.bytes.length;
        if(bytes>128_000_000)throw Error('Too many register photos for the in-memory preview.');
        photos.set(record.photo,image);
      }
    }
    if(await exit!==0||!done||(input.needRoseHall&&(!Array.isArray(stock?.products)||!sharedStock&&!stock.products.length))){
      throw Error('No verified Store Stock preview. Check the compiled client, authorized Skeldon session and Rose Hall sync.');
    }
  }finally{
    if(child.exitCode===null&&!child.killed)child.kill();
  }
  return {stock,photos};
}

// These designs are shared. Availability and selling permissions belong to each
// branch, including on nested variants. Do not infer them from another store.
function sharedDesigns(source){
  const fields=Object.fromEntries([...customLists,'customItemCategories','shirts'].map(key=>[key,source[key]||[]]));
  const localFields=new Set(['outOfStock','availability','canOrder','quantity','quantityOnHand','stock','available']);
  return JSON.parse(JSON.stringify(fields,(key,value)=>localFields.has(key)?undefined:value));
}

export function photoKey(query){
  const params=new URLSearchParams(query);
  params.sort();
  return params.toString();
}

export function buildPreview(skeldon,roseHall,{stock,photos=new Map()}={}){
  checkCatalog(skeldon,1);
  checkCatalog(roseHall,2);
  const catalogs=new Map(),images=new Map();
  const allow=(query,source=query)=>images.set(photoKey(query),typeof source==='string'?photoKey(source):source);
  for(const source of [skeldon,roseHall]){
    const id=source.locationId;
    const storeStock=id===2&&!source.products.length&&!!stock?.products?.length;
    const sharedCustom=id===2&&!hasCustom(source)&&hasCustom(skeldon);
    const catalog={
      ...structuredClone(source),...(sharedCustom?sharedDesigns(skeldon):{}),
      store:{...source.store,name:stores.get(id)},settings:{...source.settings,enabled:false},
      browseOnly:true,accountsEnabled:false,uploadsEnabled:false,preview:{storeStock,sharedCustom}
    };
    if(storeStock){
      if(!Number.isFinite(Date.parse(stock.capturedAt)))throw Error('Missing Store Stock date.');
      catalog.capturedAt=stock.capturedAt;
      const pictures=new Map(skeldon.products.filter(p=>p.image).map(p=>[p.id,p]));
      catalog.products=stock.products.map(({publicPhoto,id:productId,name,sku,size,description,color,price,brand,category,availability})=>{
        const publicItem=pictures.get(publicPhoto);
        const match=publicItem&&publicItem.sku===sku&&publicItem.name.trim().toLowerCase()===name.toLowerCase()
          &&(publicItem.size||'').trim().toLowerCase()===size.toLowerCase();
        const picture=match?'storeId=1&id='+publicPhoto:photos.get('product/'+productId);
        if(picture)allow('storeId=2&id='+productId,picture);
        return {id:productId,sku,name,size,description,color,price,brand,category,availability,
          image:picture?'available':'',featured:false,canOrder:false,tags:[],optionNames:[],variantOptions:{}};
      }).sort((a,b)=>a.name.localeCompare(b.name,'en',{numeric:true}));
    }else for(const product of catalog.products){
      product.canOrder=false;
      if(product.image)allow('storeId='+id+'&id='+product.id);
    }
    const brand=catalog.branding??={};
    if(!brand.name||brand.name==='SmartStock')brand.name='Deckers';
    const logoStore=brand.logo?id:1;
    brand.logo||=skeldon.branding?.logo;
    if(brand.logo)allow('storeId='+id+'&kind=logo&v='+encodeURIComponent(brand.logo),'storeId='+logoStore+'&kind=logo');
    for(const shirt of catalog.shirts||[]){
      const picture=photos.get('shirt/'+shirt.id);
      if(picture&&(id===1||sharedCustom)){
        allow('storeId='+id+'&kind=shirt&id='+shirt.id,picture);
        shirt.image=true;
      }
    }
    const designStore=sharedCustom?1:id;
    for(const item of items(catalog)){
      for(const photo of serviceItemGallery(item,designStore)){
        const sourceQuery=photo.src.split('?')[1];
        const target=new URLSearchParams(sourceQuery);
        target.set('storeId',String(id));
        allow(target,sourceQuery);
        if(photo.variantId&&isPlaqueItem(item)&&!target.has('photoIndex')){
          target.set('kind','plaque');
          allow(target,sourceQuery);
        }
      }
    }
    for(const project of catalog.projects||[]){
      const key='&projectId='+encodeURIComponent(project.id);
      if(project.cover)allow('storeId='+id+'&kind=project'+key);
      for(const media of project.gallery||[])allow('storeId='+id+'&kind=project-media'+key+'&mediaId='+encodeURIComponent(media.id));
    }
    catalogs.set(id,catalog);
  }
  return {catalogs,images,stores:[...catalogs.values()].map(c=>({...c.store,capturedAt:c.capturedAt}))};
}

// The shared range only exposes a status for a public listing. Unpublished
// names, internal identifiers, balances, prices and photos stay out of the feed.
export function buildSharedPreview(skeldon,roseHall,{stock,photos,coverage}={}){
  const result=buildPreview(skeldon,roseHall,{photos});
  if(!stock)return result;
  if(!Number.isFinite(Date.parse(stock.capturedAt)))throw Error('Missing Store Stock date.');
  const local=result.catalogs.get(2);
  const publicRows=new Map(skeldon.products.map(p=>[p.id,p]));
  const matched={},seen=new Set(),defaults=new Set();
  const norm=value=>String(value||'').trim().toLowerCase();
  for(const p of stock.products){
    const other=publicRows.get(p.publicId??p.publicPhoto);
    if(!other||!p.sku||!['sku','name','size','color'].every(k=>norm(p[k])===norm(other[k])))continue;
    if(seen.has(other.id)){delete matched[other.id];defaults.delete(other.id);continue;}
    seen.add(other.id);
    if(p.noQuantity){
      if(!p.publicId||p.availability!=='Out of Stock')continue;
      defaults.add(other.id);
    }
    if(['In Stock','Low Stock','Out of Stock'].includes(p.availability))matched[other.id]=p.availability;
  }
  // Optional independent reconciliation. It can reject a changed preview,
  // but never creates or overrides an availability status.
  if(coverage){
    if(coverage.storeId!==2||coverage.listingStoreId!==1||!Array.isArray(coverage.activeWithoutBalance)||
       Date.parse(coverage.capturedAt)!==Date.parse(stock.capturedAt)){
      throw Error('The branch catalogue check does not match this Store Stock snapshot.');
    }
    const unchecked=new Set(defaults);
    for(const [id,sku] of coverage.activeWithoutBalance){
      const p=publicRows.get(id);
      if(!p||!norm(sku)||norm(p.sku)!==norm(sku)||!unchecked.delete(id)){
        throw Error('Review changed, duplicate or conflicting branch catalogue entries.');
      }
    }
    if(unchecked.size)throw Error('The branch catalogue check is incomplete.');
  }
  // A primary server can also supply availability net of reservations. Keep
  // it authoritative when the upgraded server already provides the listing.
  for(const [id,status] of Object.entries(local.stockForListings?.[1]?.products||{})){
    if(publicRows.has(Number(id))&&['In Stock','Low Stock','Out of Stock'].includes(status))matched[id]=status;
  }
  local.stockForListings={...local.stockForListings,1:{...local.stockForListings?.[1],products:matched}};
  local.preview.storeStock=true;
  local.capturedAt=stock.capturedAt;
  console.log('Confirmed %d Rose Hall stock statuses for published listings (%d active without a balance).',
    Object.keys(matched).length,defaults.size);
  return result;
}

export async function loadPreview(withStock,sharedStock=false,coverage){
  const [skeldon,roseHall]=await Promise.all([readCatalog(1),readCatalog(2)]);
  const input=withStock?await registerInput(skeldon,roseHall,sharedStock):{};
  const result=sharedStock?buildSharedPreview(skeldon,roseHall,{...input,coverage}):buildPreview(skeldon,roseHall,input);
  for(const c of result.catalogs.values()){
    console.log('%s · %d products (%d with photos) · %d shirts (%d with photos) · %d custom listings · %s',
      c.store.name,c.products.length,c.products.filter(p=>p.image).length,c.shirts.length,
      c.shirts.filter(s=>s.image).length,items(c).length,c.capturedAt);
  }
  if(input.stock&&!sharedStock)console.log('Omitted %d unmatched or unpriced Store Stock entries.',input.stock.unmatched);
  return result;
}

async function readImage(key){
  const response=await fetch(site+'/shop/image?'+key,{redirect:'error',signal:AbortSignal.timeout(15000)});
  if(!response.ok||!response.headers.get('content-type')?.startsWith('image/')||
    Number(response.headers.get('content-length'))>photoLimit){
    await response.body?.cancel();
    return;
  }
  const chunks=[];
  let size=0;
  for await(const chunk of response.body){
    size+=chunk.length;
    if(size>photoLimit)return;
    chunks.push(chunk);
  }
  return raster(Buffer.concat(chunks));
}

// Deduplicate simultaneous views of a shared photo. Only read canonical queries
// derived from the two verified catalogues, never a client-supplied image URL.
export function imageReader(images,fetchImage=readImage){
  const cache=new Map(),pending=new Map();
  let bytes=0;
  return async query=>{
    const key=images.get(photoKey(query));
    if(typeof key!=='string')return key;
    if(cache.has(key))return cache.get(key);
    if(pending.has(key))return pending.get(key);
    if(pending.size>=24)return;
    const task=fetchImage(key).then(image=>{
      if(image){
        bytes+=image.bytes.length;
        cache.set(key,image);
        while(bytes>64_000_000){
          const first=cache.keys().next().value;
          bytes-=cache.get(first).bytes.length;
          cache.delete(first);
        }
      }
      return image;
    }).finally(()=>pending.delete(key));
    pending.set(key,task);
    return task;
  };
}
