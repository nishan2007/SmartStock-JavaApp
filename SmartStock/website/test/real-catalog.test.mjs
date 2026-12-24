// No live data, store credentials, register access or external requests.
import assert from 'node:assert/strict';
import {once} from 'node:events';
import {test} from 'node:test';
import {buildPreview,buildSharedPreview,checkCatalog,imageReader,photoKey,raster} from './real-catalog.mjs';
import {previewServer} from './real-catalog-preview.mjs';

function catalog(id){
  return {
    store:{id,name:id===1?'Skeldon':'Rosehall'},locationId:id,settings:{location_id:id,enabled:true,currency:'GYD'},
    browseOnly:false,accountsEnabled:true,uploadsEnabled:true,capturedAt:'2026-10-02T17:00:00Z',
    products:[],shirts:[],projects:[],unavailableServices:[],customItemCategories:[],branding:{}
  };
}
function fixtures(){
  const sk=catalog(1),rose=catalog(2);
  sk.branding={name:'Deckers',logo:'stock-logo',addressLine1:'Skeldon address'};
  sk.products=[
    {id:4,sku:'PAD1',name:'Writing pad',size:'A5',image:'available',price:300,availability:'In Stock',canOrder:true},
    {id:2,sku:'INK1',name:'Ink cartridge',size:'XL',image:'available',price:2000,availability:'In Stock',canOrder:true}
  ];
  sk.shirts=[{id:12,name:'Green shirt',outOfStock:true,variants:[{id:3,outOfStock:false}]}];
  sk.laserProducts=[{id:8,name:'Plaque',image:true,photoCount:1,outOfStock:false,
    variants:[{id:20,name:'Star',image:true,photoCount:2,outOfStock:true}]}];
  sk.customItemCategories=[{name:'Frames',items:[{id:62,name:'Black frame',image:true,outOfStock:true}]}];
  rose.unavailableServices=['embroidery'];
  const stock={capturedAt:'2026-10-02T12:05:00Z',products:[
    {id:2,sku:'PAD1',name:'Writing pad',size:'A5',price:325,availability:'Out of Stock',publicPhoto:4,quantityOnHand:0,barcode:'private'},
    {id:5,sku:'PEN2',name:'Black pen',size:'0.5',price:500,availability:'In Stock'}
  ]};
  const photos=new Map([['shirt/12',{bytes:Buffer.from('shirt'),type:'image/jpeg'}],
                        ['product/5',{bytes:Buffer.from('pen'),type:'image/png'}]]);
  return {sk,rose,stock,photos};
}
test('reject swapped or malformed stores and missing capture dates',()=>{
  const {sk,rose,stock}=fixtures();
  assert.throws(()=>buildPreview(rose,sk));
  assert.throws(()=>checkCatalog({...sk,store:{id:1,name:'Rose Hall'}},1));
  assert.throws(()=>checkCatalog({...sk,settings:{...sk.settings,currency:'USD'}},1));
  assert.throws(()=>buildPreview(sk,rose,{stock:{...stock,capturedAt:'wrong'}}));
});
test('separate branch IDs, price and availability, with only verified photo reuse',()=>{
  const {sk,rose,stock,photos}=fixtures();
  const {catalogs,images,stores}=buildPreview(sk,rose,{stock,photos});
  assert.deepEqual(stores.map(s=>s.name),['Skeldon','Rose Hall']);
  const local=catalogs.get(2);
  const pad=local.products.find(p=>p.id===2);
  assert.equal(pad.name,'Writing pad');
  assert.equal(pad.price,325);
  assert.equal(pad.availability,'Out of Stock');
  assert.equal(local.capturedAt,stock.capturedAt);
  assert.equal(local.branding.addressLine1,undefined);
  assert.equal(images.get(photoKey('storeId=2&id=2')),photoKey('storeId=1&id=4'));
  assert.equal(images.get(photoKey('storeId=2&id=5')),photos.get('product/5'));
  assert.doesNotMatch(JSON.stringify(local),/barcode|quantityOnHand|publicPhoto|smartstock-asset|Skeldon address/);
  assert.deepEqual(local.unavailableServices,rose.unavailableServices);
  for(const c of catalogs.values()){
    assert.equal(c.browseOnly,true);
    assert.equal(c.settings.enabled,false);
    assert.equal(c.uploadsEnabled||c.accountsEnabled,false);
    assert.ok(c.products.every(p=>p.canOrder===false));
  }
  for(const change of [{sku:'DIFFERENT'},{size:'A4'},{name:'Unrelated item'}]){
    const other=buildPreview(sk,rose,{stock:{...stock,products:[{...stock.products[0],...change}]}});
    assert.equal(other.images.has(photoKey('storeId=2&id=2')),false);
    assert.equal(other.catalogs.get(2).products[0].image,'');
  }
});
test('shared catalogue adds branch status only for unique verified published matches',()=>{
  const {sk,rose,stock,photos}=fixtures();
  const result=buildSharedPreview(sk,rose,{stock,photos});
  const local=result.catalogs.get(2);
  assert.deepEqual(local.products,[]);
  assert.deepEqual(local.stockForListings,{1:{products:{4:'Out of Stock'}}});
  assert.equal(local.preview.storeStock,true);
  assert.equal(local.capturedAt,stock.capturedAt);
  assert.doesNotMatch(JSON.stringify(local),/PEN2|Black pen|quantityOnHand|barcode|325|publicPhoto|smartstock-asset/);
  assert.equal(result.images.has('product/5'),false);
  for(const change of [{sku:''},{color:'different'},{size:'A4'},{name:'Colouring book'},{publicPhoto:5},{availability:'maybe'}]){
    const input={...stock,products:[{...stock.products[0],...change}]};
    assert.deepEqual(buildSharedPreview(sk,rose,{stock:input}).catalogs.get(2).stockForListings[1].products,{});
  }
  const duplicate={...stock,products:[stock.products[0],{...stock.products[0],id:108}]};
  assert.deepEqual(buildSharedPreview(sk,rose,{stock:duplicate}).catalogs.get(2).stockForListings[1].products,{});
});

test('a completed stock check defaults missing quantities to zero and an independent audit cannot override them',()=>{
  const {sk,rose,stock}=fixtures();
  const coverage={storeId:2,listingStoreId:1,capturedAt:stock.capturedAt,activeWithoutBalance:[[2,'INK1']]};
  const read=proof=>buildSharedPreview(sk,rose,{stock,coverage:proof}).catalogs.get(2);
  assert.deepEqual(read().stockForListings[1].products,{4:'Out of Stock'});
  assert.throws(()=>read(coverage));
  const missing={publicId:2,sku:'INK1',name:'Ink cartridge',size:'XL',noQuantity:true,availability:'In Stock'};
  stock.products.push(missing);
  assert.deepEqual(read().stockForListings[1].products,{4:'Out of Stock'});
  missing.availability='Out of Stock';
  assert.deepEqual(read().stockForListings[1].products,{4:'Out of Stock',2:'Out of Stock'});
  assert.throws(()=>read({...coverage,activeWithoutBalance:[]}));
  const branch=read(coverage);
  assert.deepEqual(branch.stockForListings[1].products,{4:'Out of Stock',2:'Out of Stock'});
  assert.equal(branch.products.length,0);
  assert.equal(sk.products[1].availability,'In Stock');
  assert.doesNotMatch(JSON.stringify(branch),/activeWithoutBalance|noQuantity|INK1|quantityOnHand|barcode/);
  for(const bad of [
    {storeId:1},{listingStoreId:2},{capturedAt:'2026-10-02T12:06:00Z'},
    {activeWithoutBalance:[[2,'PAD1']]},{activeWithoutBalance:[[991,'INK1']]},
    {activeWithoutBalance:[[2,'INK1'],[2,'INK1']]},{activeWithoutBalance:[[4,'PAD1']]}
  ])assert.throws(()=>read({...coverage,...bad}));
});

test('live branch availability takes precedence over a staff preview and missing photos do not hide stock',()=>{
  const {sk,rose,stock}=fixtures();
  sk.products[1].image='';
  stock.products=[{publicId:2,sku:'INK1',name:'Ink cartridge',size:'XL',availability:'Low Stock'}];
  const statuses=()=>buildSharedPreview(sk,rose,{stock}).catalogs.get(2).stockForListings[1].products;
  assert.deepEqual(statuses(),{2:'Low Stock'});
  rose.stockForListings={1:{products:{2:'Out of Stock',4:'In Stock',55:'Low Stock'}}};
  assert.deepEqual(statuses(),{2:'Out of Stock',4:'In Stock'});
});

test('share design photos without sharing stock, including variant and plaque galleries',()=>{
  const {sk,rose,photos}=fixtures();
  const {catalogs,images}=buildPreview(sk,rose,{photos});
  const local=catalogs.get(2);
  assert.equal(local.products.length,0);
  assert.equal(local.preview.sharedCustom,true);
  assert.doesNotMatch(JSON.stringify(local),/outOfStock/);
  assert.equal(catalogs.get(1).laserProducts[0].variants[0].outOfStock,true);
  assert.equal(images.get(photoKey('storeId=2&kind=shirt&id=12')),photos.get('shirt/12'));
  for(const [q,expected] of [
    ['kind=custom-item&id=8&variantId=20&photoIndex=1','kind=custom-item&id=8&variantId=20&photoIndex=1'],
    ['kind=plaque&id=8&variantId=20','kind=custom-item&id=8&variantId=20'],
    ['kind=custom-item&id=62','kind=custom-item&id=62']
  ])assert.equal(images.get(photoKey('storeId=2&'+q)),photoKey('storeId=1&'+expected));
  assert.equal(images.has(photoKey('storeId=2&kind=custom-item&id=8&variantId=20&photoIndex=2')),false);
  assert.equal(sk.shirts[0].image,undefined);
});
test('a populated Rose Hall feed takes precedence over Stock and shared examples',()=>{
  const {sk,rose,stock,photos}=fixtures();
  rose.products=[{id:2,name:'Branch item',image:'available'}];
  rose.shirts=[{id:12,name:'Different shirt',outOfStock:true,variants:[]}];
  const {catalogs,images}=buildPreview(sk,rose,{stock,photos});
  const local=catalogs.get(2);
  assert.deepEqual(local.preview,{storeStock:false,sharedCustom:false});
  assert.equal(local.products[0].name,'Branch item');
  assert.equal(local.shirts[0].name,'Different shirt');
  assert.equal(local.shirts[0].outOfStock,true);
  assert.equal(local.shirts[0].image,undefined);
  assert.equal(images.get(photoKey('storeId=2&id=2')),photoKey('storeId=2&id=2'));
});
test('only allowlisted canonical photo queries can load images, requests are deduplicated',async()=>{
  const {sk,rose,stock}=fixtures();
  let count=0;
  const read=imageReader(buildPreview(sk,rose,{stock}).images,async source=>{
    count++;
    assert.equal(source,photoKey('storeId=1&id=4'));
    return raster(Buffer.from('ffd8ff00','hex'));
  });
  for(const query of ['id=4&storeId=2','id=2&storeId=2&url=other','id=2&id=2&storeId=2','storeId=1&kind=account&id=4']){
    assert.equal(await read(query),undefined);
  }
  const [a,b]=await Promise.all([read('id=2&storeId=2'),read('storeId=1&id=4')]);
  assert.equal(a,b);
  assert.equal((await read('id=2&storeId=2')).type,'image/jpeg');
  assert.equal(count,1);
  assert.equal(raster(Buffer.from('<svg onload="alert()"/>')),undefined);
});
test('local server only accepts read requests from the expected loopback origin',async t=>{
  const {sk,rose,stock}=fixtures();
  const server=await previewServer(buildPreview(sk,rose,{stock}),async()=>undefined);
  server.listen(0,'127.0.0.1');
  await once(server,'listening');
  t.after(()=>server.close());
  const origin='http://127.0.0.1:'+server.address().port;
  const api=(route,body='{}',headers={})=>fetch(origin+'/shop/api/v1/'+route,{method:'POST',body,
    headers:{'X-Storefront-Request':'same-origin','Content-Type':'application/json',Origin:origin,...headers}});
  const r=await api('catalog','{"storeId":2}');
  assert.equal(r.status,200);
  assert.equal((await r.json()).store.name,'Rose Hall');
  assert.match(r.headers.get('cache-control'),/no-store/);
  assert.match(r.headers.get('x-robots-tag'),/noindex/);
  assert.equal((await (await api('stores')).json()).stores.length,2);
  assert.equal((await api('catalog','{"storeId":1}',{Origin:'https://example.invalid'})).status,403);
  assert.equal((await api('catalog','{"storeId":1}',{'X-Storefront-Request':'other'})).status,403);
  assert.equal((await api('catalog','{"storeId":3}')).status,404);
  assert.equal((await api('catalog','{"storeId":1,"price":10}')).status,404);
  assert.equal((await api('catalog','[')).status,400);
  assert.equal((await api('catalog','x'.repeat(500))).status,413);
  for(const route of ['auth/session','checkout','custom-quote','favorite','account','shirt-finalize','upload','admin']){
    assert.equal((await api(route)).status,403);
  }
  for(const path of ['bundle-manifest.json','test/real-catalog.mjs','test/PreviewInventory.java','image?id=99&storeId=3']){
    assert.equal((await fetch(origin+'/shop/'+path)).status,404);
  }
  for(const page of ['','services','services/sublimation','products/2/2']){
    const response=await fetch(origin+'/shop/'+page);
    assert.equal(response.status,200);
    assert.match(response.headers.get('content-type'),/html/);
  }
});
