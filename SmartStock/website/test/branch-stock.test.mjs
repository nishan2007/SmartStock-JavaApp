import assert from 'node:assert/strict';
import {after,before,test} from 'node:test';
import {createElement as el} from 'react';
import {renderToStaticMarkup as render} from 'react-dom/server';
import {createServer} from 'vite';
import {serviceItemGallery} from '../src/serviceItemGallery.mjs';
import {serviceDirectory} from '../src/serviceDirectory.mjs';

let vite,sharedCatalog,stockText,productAt,productUrl,TransferEnquiry;
before(async()=>{
  vite=await createServer({server:{middlewareMode:true,hmr:false,watch:null},optimizeDeps:{noDiscovery:true}});
  ({sharedCatalog,productAt,productUrl}=await vite.ssrLoadModule('/src/branchStock.ts'));
  ({stockText,TransferEnquiry}=await vite.ssrLoadModule('/src/StockNotice.tsx'));
});
after(async()=>{await vite?.close();});

const stores=[{id:1,name:'Skeldon'},{id:2,name:'Rosehall'}];
const now=Date.parse('2026-12-24T00:00:00Z');
const catalog=(id,fields={})=>({locationId:id,store:stores[id-1],settings:{currency:'GYD'},
  capturedAt:new Date(now).toISOString(),products:[],...fields});
const pen=(id,availability,changes={})=>({id,name:'Soft ink pen',sku:'PEN',color:'Black',size:'0.5',
  availability,canOrder:availability!=='Out of Stock',price:100,image:'available',...changes});
const pair=(a,b,all=false)=>sharedCatalog(a,[b],stores,all,now);
const label=p=>stockText(p.stock);
const product=(a,b,all)=>pair(a,b,all).products[0];

test('branch selection changes the line, never the range or global sold-out watermark',()=>{
  const states=['In Stock','Low Stock','Out of Stock','Unknown'];
  for(const left of states)for(const right of states){
    const a=catalog(1,{products:[pen(99,left)]});
    const b=catalog(2,{products:[pen(22,right,{price:105})]});
    const before=structuredClone([a,b]);
    const x=product(a,b),y=product(b,a),all=product(b,a,true);
    assert.equal(x.id,99);
    assert.equal(y.id,22);
    assert.equal(y.price,105);
    assert.equal(x.stock.local.status,left);
    assert.equal(y.stock.local.status,right);
    assert.equal(x.canOrder,['In Stock','Low Stock'].includes(left));
    assert.equal(y.canOrder,['In Stock','Low Stock'].includes(right));
    assert.equal(all.canOrder,false);
    assert.equal(label(all).text==='Out of stock at all stores',left===right&&right==='Out of Stock');
    assert.equal(x.availability,y.availability);
    assert.equal(x.availability==='Out of Stock',left===right&&right==='Out of Stock');
    assert.equal(x.availability,all.availability);
    assert.deepEqual([a,b],before);
  }
});

test('equivalent listings use one department without substituting the price or order identity',()=>{
  const a=catalog(1,{products:[pen(42,'In Stock',{category:'Stationery',tags:['Writing'],price:100})]});
  const b=catalog(2,{products:[pen(33,'Low Stock',{category:'Essentials',price:120})]});
  const item=product(b,a);
  assert.equal(item.category,'Stationery');
  assert.deepEqual(item.tags,['Writing']);
  assert.equal(item.price,120);
  assert.equal(item.id,33);
  assert.equal(item.canOrder,true);
  assert.equal(label(item).text,'Low stock at Rose Hall');
});

test('a matched remote listing is visible in the local shop but stays outside local ordering',()=>{
  const a=catalog(1,{products:[pen(7,'Low Stock')],branding:{emailLine1:'shop@example.test'}});
  const b=catalog(2,{stockForListings:{1:{products:{7:'Out of Stock'}}}});
  const item=product(b,a);
  assert.ok(item.id<0);
  assert.deepEqual(item.source,{storeId:1,id:7});
  assert.equal(item.canOrder,false);
  assert.deepEqual(label(item),{tone:'local-out',text:'Out of stock at Rose Hall',other:'Available at Skeldon',transfer:true});
  assert.equal(productUrl(item,2),'/shop/products/1/7?viewStore=2');
  assert.equal(productUrl(product(b,a,true),2),'/shop/products/1/7?viewStore=all');
  assert.equal(productAt([item],2,{storeId:1,id:7}),item);
  assert.equal(productAt([item],2,{storeId:2,id:7}),undefined);
  const markup=render(el(TransferEnquiry,{item}));
  assert.match(markup,/pickup at Rose Hall/);
  assert.match(markup,/Soft ink pen · 0.5 · Black · SKU PEN/);
  assert.match(markup,/mailto:shop@example\.test/);
  assert.doesNotMatch(markup,/<form|type="submit"/);
  b.stockForListings[1].products[7]='In Stock';
  const stocked=product(b,a);
  assert.equal(stocked.canOrder,false);
  assert.equal(label(stocked).text,'In stock at Rose Hall');
  assert.equal(render(el(TransferEnquiry,{item:stocked})),'');
  a.products[0].availability='Out of Stock';
  assert.equal(label(product(a,b)).other,'Available at Rose Hall');
  assert.equal(label(product(a,b,true)).text,'Available at Rose Hall');
});

test('missing, old, backup and invalid stock never create a sellout or a transfer promise',()=>{
  const a=catalog(1,{products:[pen(12,'Out of Stock')]});
  for(const patch of [
    {},{products:[pen(32,'Low Stock')],servingBackup:true},
    {products:[pen(32,'In Stock')],capturedAt:'not a date'},
    {products:[pen(32,'Out of Stock')],capturedAt:new Date(now-900001).toISOString()},
    {products:[pen(32,'In Stock')],capturedAt:new Date(now+60001).toISOString()},
    {stockForListings:{1:{products:{12:'1'}}}},
    {settings:{currency:'USD'},products:[pen(32,'In Stock')]},
    {store:stores[0],products:[pen(32,'In Stock')]}
  ]){
    const item=product(a,catalog(2,patch));
    assert.equal(item.availability,'Unknown');
    assert.equal(label(item).other,'Check stock at Rose Hall');
    assert.equal(render(el(TransferEnquiry,{item})),'');
  }
  const offline=sharedCatalog(a,[],stores,true,now);
  assert.equal(label(offline.products[0]).text,'Check store availability');
  assert.equal(sharedCatalog(a,[],[stores[0]],false,now),a);
});

test('local row numbers never prove a match, even for two identically named items',()=>{
  const a=catalog(1,{products:[pen(7,'In Stock')]});
  for(const field of [{sku:''},{sku:'PEN-2'},{color:'Blue'},{size:'0.7'},{name:'Pencil'}]){
    const b=catalog(2,{products:[pen(7,'Out of Stock',field)]});
    const items=pair(b,a).products;
    assert.equal(items.length,2);
    assert.notEqual(items[0].id,items[1].id);
    assert.equal(items[0].stock.local.status,'Unknown');
    assert.equal(items[1].stock.locations[0].status,'Unknown');
  }
  const ambiguous=catalog(2,{products:[pen(8,'In Stock'),pen(9,'Out of Stock')]});
  assert.equal(pair(a,ambiguous).products.length,3);
  const b=catalog(2,{products:[pen(22,'Low Stock',{image:'',name:'  SOFT ink pen '})]});
  const item=product(b,a);
  assert.deepEqual(item.photoSource,{storeId:1,id:7});
  assert.equal(productAt([item],2,{storeId:1,id:7}),item);
});

test('custom items and shirts keep exact variant stock and the original photo URLs',()=>{
  const variant=(id,size,color,outOfStock)=>({id,name:size+' '+color,size,color,outOfStock});
  const small={...variant(50,'S','Blue',false),image:true,photoCount:1};
  const medium=variant(55,'M','Black',true);
  const top={id:20,name:'Staff shirt',outOfStock:false,config:{shirtType:'TEE'},variants:[small,medium]};
  const localTop={...top,id:39,outOfStock:true,variants:[variant(89,'S','Blue',true)]};
  const mug={id:15,name:'Mug',size:'20 oz',image:true,photoCount:1,outOfStock:false,variants:[small,medium]};
  const localMug={...mug,id:22,size:'20oz',image:false,photoCount:0,outOfStock:true,variants:localTop.variants};
  const a=catalog(1,{shirts:[top],sublimationProducts:[mug],customItemCategories:[
    {id:'billbooks',name:'Business Stationery',items:[{id:18,name:'Carbonless billbook',variants:[]}]}
  ]});
  const b=catalog(2,{shirts:[localTop],sublimationProducts:[localMug],stockForListings:{1:{custom:{15:{55:'In Stock'}}}}});
  const c=pair(b,a);
  assert.equal(c.shirts.length,1);
  assert.equal(c.shirts[0].variants.length,2);
  assert.equal(c.shirts[0].variants[0].id,89);
  assert.equal(label(c.shirts[0].variants[0]).other,'Available at Skeldon');
  assert.equal(label(c.shirts[0].variants[1]).text,'Check stock at Rose Hall');
  assert.equal(c.sublimationProducts.length,1);
  const item=c.sublimationProducts[0];
  assert.equal(item.id,22);
  assert.equal(label(item).text,'In stock at Rose Hall');
  assert.equal(label(item.variants[1]).text,'In stock at Rose Hall');
  const photos=serviceItemGallery(item,2);
  assert.ok(photos.length>0);
  assert.ok(photos.every(p=>p.src.includes('storeId=1')&&p.src.includes('id=15')));
  assert.ok(photos.some(p=>p.src.includes('variantId=50')));
  const service=serviceDirectory(c).groups.find(g=>g.topic==='Business Stationery').items[0];
  assert.equal(service.name,'Carbonless billbook');
  assert.equal(service.stock,undefined);
  assert.equal(pair({...b,unavailableServices:['sublimation']},a).sublimationProducts.length,0);
  assert.equal(pair({...b,shirts:[{...localTop,stockKey:'b'}]},{...a,shirts:[{...top,stockKey:'a'}]}).shirts.length,2);
});

test('the photo and sellout label follow the selected colour in a custom item search',async()=>{
  const {ServiceProductImage}=await vite.ssrLoadModule('/src/ServiceProductImage.tsx');
  const item={id:19,name:'Ceramic mug',outOfStock:false,variants:[
    {id:50,name:'Blue',color:'Blue',image:true,outOfStock:false},
    {id:55,name:'Pink',color:'Pink',image:true,outOfStock:true}
  ]};
  const other={...item,id:29,outOfStock:true,variants:item.variants.map(v=>({...v,id:v.id+10,image:false,outOfStock:true}))};
  const merged=pair(catalog(2,{sublimationProducts:[other]}),catalog(1,{sublimationProducts:[item]})).sublimationProducts[0];
  const photo=variantId=>render(el(ServiceProductImage,{item:merged,storeId:2,variantId}));
  const pink=photo(65),blue=photo(60);
  assert.match(pink,/storeId=1.*id=19.*variantId=55/);
  assert.match(pink,/out-of-stock-watermark/);
  assert.match(blue,/variantId=50/);
  assert.doesNotMatch(blue,/out-of-stock-watermark/);
  assert.equal(label(merged.variants[0]).other,'Available at Skeldon');
});

test('Rosehall shows matched listings on first response without a second browser request',()=>{
  const peer=catalog(1,{products:[pen(7,'In Stock')]});
  const local=catalog(2,{browseOnly:true,sharedListings:peer,stockForListings:{1:{products:{7:'Out of Stock'}}}});
  const first=sharedCatalog(local,[],stores,false,now).products;
  assert.equal(first.length,1);
  assert.equal(first[0].stock.local.status,'Out of Stock');
  assert.equal(first[0].canOrder,false);
  assert.equal(productUrl(first[0],2),'/shop/products/1/7?viewStore=2');
  assert.equal(pair(local,peer).products.length,1);
});
