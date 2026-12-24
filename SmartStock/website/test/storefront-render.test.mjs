import assert from 'node:assert/strict';
import {after,before,test} from 'node:test';
import {createElement as el} from 'react';
import {renderToStaticMarkup} from 'react-dom/server';
import {createServer} from 'vite';
import {serviceDirectory} from '../src/serviceDirectory.mjs';

let vite,Home,StoreHeader,ServicesPage,Shop,BagPage,CustomQuote,ShirtCatalog;
before(async()=>{
  // Compile the same TSX and image imports as the shop, with no HTTP listener.
  vite=await createServer({server:{middlewareMode:true,hmr:false,watch:null},optimizeDeps:{noDiscovery:true}});
  ({Home}=await vite.ssrLoadModule('/src/Home.tsx'));
  ({StoreHeader}=await vite.ssrLoadModule('/src/StoreHeader.tsx'));
  ({ServicesPage}=await vite.ssrLoadModule('/src/DiscoverPages.tsx'));
  ({Shop}=await vite.ssrLoadModule('/src/CatalogPage.tsx'));
  ({BagPage}=await vite.ssrLoadModule('/src/BagPage.tsx'));
  ({CustomQuote}=await vite.ssrLoadModule('/src/CustomQuote.tsx'));
  ({ShirtCatalog}=await vite.ssrLoadModule('/src/ShirtCatalog.tsx'));
});
after(async()=>{await vite?.close();});
test('branch links keep filters, anchors and existing branch-specific product paths',async()=>{
  const {previewUrl}=await vite.ssrLoadModule('/src/StoreLink.tsx');
  assert.equal(previewUrl('/shop/#shop?q=red+pen',2),'/shop/?storeId=2#shop?q=red+pen');
  assert.equal(previewUrl('/shop/services/sublimation?storeId=1',2),'/shop/services/sublimation?storeId=2');
  assert.equal(previewUrl('/shop/products/1/57',2),'/shop/products/1/57');
  assert.equal(previewUrl('/shop/services'),'/shop/services');
});
test('merchandise pictures come from available items at the current branch, with no fake items',async()=>{
  const {shopPhotos}=await vite.ssrLoadModule('/src/shopPhotos.tsx');
  const product=(id,name,category,availability='In Stock')=>({id,name,category,availability,image:'available'});
  const rows=[product(20,'Notebook','Books','Out of Stock'),product(2,'Exercise book','Books'),
    product(3,'Bright highlighter','Stationery'),product(4,'Fabric paint','Arts & Crafts'),product(5,'Stapler','Office')];
  const setup=shopPhotos(2,rows,[],[]);
  assert.equal(setup.supplies.length,3);
  assert.ok(setup.supplies.every(item=>item.src.includes('storeId=2&')));
  assert.equal(new Set(setup.picks.map(p=>p.id)).size,4);
  assert.ok(setup.picks.every(p=>p.id!==20));
  assert.equal(setup.custom,undefined);
  assert.equal(shopPhotos(1,[],[],[]).picks.length,0);
  const shirt={id:7,name:'Blue T-shirt',image:true,config:{shirtType:'TEE',colors:{}},variants:[{id:71,size:'M',color:'Blue'}]};
  const html=render(ShirtCatalog,{shirts:[shirt],storeId:2,shared:true});
  assert.match(html,/storeId=2&amp;kind=shirt&amp;id=7/);
  assert.match(html,/Shirt styles/);
  assert.doesNotMatch(html,/Available shirts|out-of-stock-watermark/);
});
const render=(component,props)=>renderToStaticMarkup(el(component,props));
const products=[{id:7,name:'Graphite pencils',category:'Writing',price:120,canOrder:true,brand:'A & B'}];
const common={products,storeId:1,projects:[],shirts:[],selection:{},money:value=>'$'+value};
const directory=serviceDirectory({});

test('home department collages show three different available products from the selected store',async()=>{
  const {shopPhotos}=await vite.ssrLoadModule('/src/shopPhotos.tsx');
  const groups={
    stationery:['Notebook','Gel pen','Highlighter'],
    'arts-crafts':['Water paint','Paint brush','Modelling clay'],
    school:['Pencil case','Wood ruler','Sharpener'],
    office:['Ring binder','Stapler','Paper clips']
  };
  const rows=Object.values(groups).flat().map((name,id)=>({name,id:id+1,image:'available',availability:'In Stock'}));
  const photos=shopPhotos(2,rows,[],[]);
  for(const [id,names] of Object.entries(groups)){
    assert.deepEqual(photos.collages[id].map(p=>p.name),names);
    assert.ok(photos.collages[id].every(p=>p.src.startsWith('/shop/image?storeId=2&')));
  }
  const props={...common,storeId:2,products:null,hasProducts:false,availableServiceNames:[],photos};
  const html=render(Home,props);
  assert.equal((html.match(/class="department-collage"/g)||[]).length,4);
  assert.equal((html.match(/loading="lazy"/g)||[]).length,12);
  assert.deepEqual(shopPhotos(1,rows,[],[]).collages.school.map(p=>p.name),groups.school);

  const [,stapler,clips]=rows.slice(-3);
  for(const invalid of [{...clips,image:''},{...clips,availability:'Out of Stock'},{...clips,groupId:'shared'}]){
    const sparse=shopPhotos(2,[...rows.slice(0,-2),{...stapler,groupId:'shared'},invalid],[],[]);
    assert.equal(sparse.collages.office,undefined);
    const fallback=render(Home,{...props,photos:sparse});
    assert.doesNotMatch(fallback,/data-department="office"/);
    assert.match(fallback,/office\.jpg/);
    assert.match(fallback,/href="\/shop\/#shop\/department\/office"/);
  }
});

test('large shirt catalogues have cut, colour and size controls with a bounded first page',()=>{
  const config={shirtType:'TEE',neckline:'V',colors:{}};
  const shirts=Array.from({length:15},(_,id)=>({id,name:'Garment '+(id+1),config:id?config:{...config,shirtType:'COLLARED'},
    variants:[{id:51,color:'Blue',size:'XL'},{id:52,color:'White',size:'M'}]}));
  const html=render(ShirtCatalog,{shirts});
  for(const text of ['Find a shirt','Shirt cut','Shirt size','Show more shirts','15 shirts','Collared shirt'])assert.ok(html.includes(text));
  assert.equal((html.match(/<article/g)||[]).length,12);
  assert.doesNotMatch(html,/Garment 13/);
});

test('custom groups link the correct items and display personalised examples',async()=>{
  const {customGroups}=await vite.ssrLoadModule('/src/customGroups.ts');
  const groups=customGroups([{topic:'Sublimation',items:[
    {id:1,name:'Custom mouse pad',itemType:'MOUSE PAD'},{id:2,name:'Custom stamp',itemType:'STAMPS'},
    {id:3,name:'Puzzle'},{id:5,name:'Photo slate (heart)',itemType:'PHOTO SLATE'},
    {id:6,name:'Round Magnetic Phone Holder',itemType:'PHONE HOLDER'},
    {id:4,name:'Regular plaque',variants:[
      {id:31,name:'Diamond',image:true},{id:32,name:'Star',image:true,outOfStock:true}]}
  ]}]);
  assert.deepEqual(groups.find(g=>g.id==='print').items.map(i=>i.id),[1,2]);
  assert.deepEqual(groups.find(g=>g.id==='home').items.map(i=>i.id),[3,5]);
  assert.deepEqual(groups.find(g=>g.id==='accessories').items.map(i=>i.id),[6]);
  assert.ok(!groups.some(g=>g.id==='more'));
  const html=render(Home,{...common,products:null,customGroups:groups,availableServiceNames:[]});
  for(const id of ['accessories','home','awards'])assert.ok(html.includes('custom-'+id+'.jpg'));
  assert.doesNotMatch(html,/kind=plaque/);
});

test('home groups items across services and preserves the quote topic',async()=>{
  const {customGroups}=await vite.ssrLoadModule('/src/customGroups.ts');
  const mug={id:10,name:'Blue ceramic',itemType:'Mugs'};
  const flask={id:11,name:'Steel flask',image:true};
  const groups=customGroups(serviceDirectory({
    sublimationProducts:[mug,{id:12,name:'Keychain'}],laserProducts:[flask],
    unavailableServices:['embroidery'],customItemCategories:[{name:'Embroidery',items:[{id:15,name:'Cap'}]}]
  }).groups);
  assert.deepEqual(groups.map(g=>g.label),['Drinkware','Accessories']);
  assert.deepEqual(groups[0].items,[mug,flask]);
  assert.equal(groups[0].topics.get(flask),'Laser Engraving');
  assert.equal(groups[0].topics.get(mug),'Sublimation');
  assert.match(groups[0].cover,/custom-drinkware\.jpg/);
  assert.match(groups[1].cover,/custom-accessories\.jpg/);
  assert.equal(groups[1].items.length,1);
  const html=render(Home,{...common,products:null,hasProducts:false,availableServiceNames:directory.topics,
    customGroups:groups,campaign:{topic:'3D Printing',headline:'Optional promotion'}});
  assert.match(html,/Shop supplies/);
  assert.match(html,/Custom services/);
  assert.doesNotMatch(html,/Optional promotion<\/h1>/);
  let offset=0;
  for(const path of ['stationery','arts-crafts','school','office'].map(id=>'/shop/#shop/department/'+id)
    .concat(['/shop/services/custom-t-shirts','/shop/#custom/drinkware','/shop/#custom/accessories'])){
    const index=html.indexOf('href="'+path+'"');
    assert.ok(index>offset,path);
    offset=index;
  }
});
test('browsing remains useful with paused services, store-specific items and purchases disabled',()=>{
  const listing=serviceDirectory({unavailableServices:['embroidery','laser-engraving'],
    customItemCategories:[{name:'Custom bags',items:[{id:4,name:'Tote bag'}]}]});
  const html=render(ServicesPage,{...common,groups:listing.directory,browseOnly:true});
  assert.match(html,/Custom bags/);
  assert.match(html,/1 item to explore/);
  assert.match(html,/Find your store/);
  assert.doesNotMatch(html,/Embroidery|Laser Engraving|Get a quote/);
  const header={...common,route:'home',topics:listing.topics,groups:listing.groups,count:2,brandMark:'Deckers',store:'Local shop'};
  const readOnly=render(StoreHeader,{...header,browseOnly:true,accounts:true});
  assert.match(readOnly,/Your account/);
  assert.doesNotMatch(readOnly,/Shopping bag|Get a quote/);
  const enabled=render(StoreHeader,{...header,browseOnly:false,accounts:true});
  assert.match(enabled,/Shopping bag, 2 items/);
  assert.match(enabled,/Get a quote/);
});
test('shop filters remain recoverable when an item is missing at the selected store',()=>{
  const props={...common,card:p=>el('strong',{key:p.id},p.name)};
  const html=render(Shop,{...props,selection:{department:'stationery',brand:'a & b'}});
  assert.match(html,/Graphite pencils/);
  assert.match(html,/1 product/);
  const empty=render(Shop,{...props,selection:{department:'office',brand:'Legacy'}});
  assert.match(empty,/No matching products/);
  assert.match(empty,/Reset search and filters/);
  assert.doesNotMatch(empty,/Graphite pencils/);
});
test('an unpublished branch offers an explicit store change, including on department links',()=>{
  const props={...common,products:[],card:()=>assert.fail('Unexpected product'),store:'Rose Hall',selection:{department:'school'}};
  const html=render(Shop,props);
  assert.match(html,/Rose Hall has no products listed online yet/);
  assert.match(html,/Choose another store/);
  assert.doesNotMatch(html,/Check another department|No matching products/);
  assert.doesNotMatch(render(Shop,{...props,loading:true}),/no products listed online/);
});
test('order review preserves the server total and unavailable items cannot be confirmed',()=>{
  const props={...common,store:{name:'Test store',address:'Test address'},pickupHours:48,lines:[{id:7,quantity:2}]};
  const bag=render(BagPage,props);
  assert.match(bag,/Review your order/);
  assert.doesNotMatch(bag,/Confirm pickup order/);
  const checkout=render(BagPage,{...props,quote:{subtotal:240,discount:10,vat:20,total:250,currency:'GYD'}});
  assert.match(checkout,/Total at pickup/);
  assert.match(checkout,/\$250/);
  assert.match(checkout,/Confirm pickup order/);
  assert.match(render(BagPage,{...props,products:[]}),/disabled=""[^>]*>Review your order/);
});
test('an item enquiry pre-fills the selected product, colour, size and relevant guide',()=>{
  const html=render(CustomQuote,{topic:'Sublimation',store:'Local shop',authenticated:true,
    prefill:{name:'Travel mug',size:'12 oz',color:'Teal'}});
  for(const value of ['Travel mug','12 oz','Teal'])assert.ok(html.includes('value="'+value+'"'));
  assert.match(html,/Photo or design/);
  assert.match(html,/Print placement/);
  assert.doesNotMatch(html,/Engraving placement/);
});

test('the technique links lead the directory, including when there are no listed items',()=>{
  const html=render(ServicesPage,{...common,groups:directory.directory,customGroups:[],browseOnly:true});
  for(const slug of ['embroidery','laser-engraving']){
    const index=html.indexOf('href="/shop/services/'+slug+'"');
    assert.ok(index>0&&index<html.indexOf('Shop by custom item'));
  }
  assert.match(html,/bags and cloth/);
  assert.match(html,/items you bring in/);
});

test('embroidery leads with a mix of colours, keeps the catalogue intact and only suggests known options',async()=>{
  const {embroideryRange,shirtForEnquiry}=await vite.ssrLoadModule('/src/ShirtCatalog.tsx');
  const shirt=(id,color,cut='TEE')=>({id,name:color+' shirt',description:'',config:{shirtType:cut,colors:{}},
    variants:['S','M'].map((size,index)=>({id:id*10+index,color,size}))});
  const shirts=[{...shirt(1,'Pink','COLLARED'),outOfStock:true},shirt(2,'Black'),shirt(3,'Black','COLLARED'),
    shirt(4,'Teal'),shirt(5,'Navy','COLLARED'),shirt(6,'White'),{...shirt(7,'Green'),variants:[]}];
  const original=structuredClone(shirts);
  const choices=embroideryRange(shirts);
  assert.equal(new Set(choices.slice(0,4).map(s=>s.variants[0].color)).size,4);
  assert.equal(choices[0],shirts[2]);
  assert.deepEqual(choices.map(s=>s.id).sort(),[1,2,3,4,5,6]);
  assert.deepEqual(shirts,original);
  const selected=choices[0];
  assert.equal(shirtForEnquiry(selected).size,'');
  assert.equal(shirtForEnquiry(selected).color,'Black');
  assert.equal(shirtForEnquiry(selected,[selected.variants[1]]).size,'M');
  assert.equal(shirtForEnquiry({...selected,variants:[selected.variants[0],shirts[3].variants[1]]}).color,'');
  const html=render(ShirtCatalog,{shirts:choices,storeId:1,embroidery:true});
  assert.match(html,/Ask about embroidery on Black shirt/);
  assert.doesNotMatch(html,/Try your design|confirm sizes and printing/);
  const variants=['10','8','12','6','Large','Small','XL','Medium'].map((size,id)=>({id,size,color:'Blue'}));
  const sorted=render(ShirtCatalog,{shirts:[{...selected,variants}],storeId:1,embroidery:true});
  assert.match(sorted,/Sizes — 6, 8, 10, 12, Small, Medium, Large, XL/);
});

test('pricing uses approved contact schemes, explicitly names alternate branches and skips paused ones',async()=>{
  const {PricingContact}=await vite.ssrLoadModule('/src/PricingContact.tsx');
  const {guideFor}=await vite.ssrLoadModule('/src/serviceGuides.ts');
  const topic='Embroidery',option=guideFor(topic).options[1];
  const catalog={store:{id:2,name:'Rosehall'},branding:{emailLine1:'a@test.invalid?bcc=test@example.org',phoneLine1:'javascript:bad'}};
  const peer={store:{id:1,name:'Skeldon'},branding:{emailLine1:'shop@example.test',phoneLine1:'+592 555-1234'}};
  const markup=(local,peers,allStores=false)=>render(PricingContact,{topic,option,catalog:local,peers,allStores});
  const fallback=markup(catalog,[peer]);
  assert.match(fallback,/preferred store is Rose Hall/);
  assert.match(fallback,/mailto:shop@example.test/);
  assert.match(fallback,/tel:\+5925551234/);
  assert.match(fallback,/Email Skeldon/);
  assert.doesNotMatch(fallback,/Email Rose Hall|javascript:bad|bcc=/);
  const none=markup({...catalog,branding:null},[{...peer,unavailableServices:['embroidery']}]);
  assert.doesNotMatch(none,/mailto:|tel:|Skeldon/);
  assert.match(none,/Copy enquiry/);
  assert.doesNotMatch(markup(catalog,[peer],true),/preferred store is Rose Hall/);
});
