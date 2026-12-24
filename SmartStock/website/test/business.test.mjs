import assert from 'node:assert/strict';
import {after,before,test} from 'node:test';
import {createElement as el} from 'react';
import {renderToStaticMarkup as render} from 'react-dom/server';
import {createServer} from 'vite';
import {serviceDirectory} from '../src/serviceDirectory.mjs';
import {searchCustomItems} from '../src/search.mjs';

let vite,features,BusinessPage;
before(async()=>{
  vite=await createServer({server:{middlewareMode:true,hmr:false,watch:null},optimizeDeps:{noDiscovery:true}});
  features=await vite.ssrLoadModule('/src/business.ts');
  ({BusinessPage}=await vite.ssrLoadModule('/src/BusinessPage.tsx'));
});
after(async()=>{await vite?.close();});

const custom=(id,name,options={})=>({id,name,image:true,price:1700,...options});
const product=(id,name,fields={})=>({id,name,category:'Supplies',image:'available',availability:'In Stock',...fields});
const stationery={name:'Business Stationery',items:[
  custom(15,'Billbook Carbon',{image:false}),custom(18,'BILLBOOK CARBONLESS'),custom(87,'Branded calendar',{outOfStock:true})
]};
const mug=custom(37,'Coffee mug');
const mouse=custom(41,'Custom mouse pad');
const samples=[custom(8,'Pillow'),custom(14,'Name tags'),custom(3,'Baby mug'),custom(4,'Heart notebook'),mouse,
  custom(5,'Coffee mug',{outOfStock:true}),mug,custom(60,'Personal notebook'),custom(26,'Flask',{size:'20 oz'})];

function business(catalog,storeId=1){
  const {topics,groups,directory}=serviceDirectory(catalog);
  return render(el(BusinessPage,{storeId,items:groups,print:features.printLinks(topics,groups),groups:directory,
    products:catalog.products||[],card:item=>el('span',{key:item.id},item.name),shirts:catalog.shirts||[],
    projects:[],browseOnly:true}));
}
test('print destinations follow the active service directory and use actual billbook options',()=>{
  const {topics,groups}=serviceDirectory({customItemCategories:[stationery,{name:'Stickers & Labels',items:[custom(2,'Adhesive label')]}]});
  const print=features.printLinks(topics,groups);
  assert.deepEqual(print.map(row=>row.topic),['Large Format Printing','Business Stationery','Business Cards','Stickers & Labels']);
  assert.match(print[1].detail,/carbon or carbonless/);
  const few=serviceDirectory({customItemCategories:[{...stationery,items:[custom(45,'Bill book carbonless',{outOfStock:true})]}]});
  const inquiry=features.printLinks(few.topics,few.groups).find(link=>link.art==='billbook');
  assert.equal(inquiry.topic,'Business Printing');
  assert.match(inquiry.detail,/Ask about billbooks/);
  assert.doesNotMatch(inquiry.detail,/carbonless/);
});
test('the curated selection favours useful, distinct work items with available photos',()=>{
  const {gifts,workplace}=features.businessItems([{topic:'Sublimation',items:samples},
    {topic:'Laser Engraving',items:[custom(55,'Custom stamp'),custom(56,'Regular plaque')]}],1);
  assert.deepEqual(gifts.map(row=>row.item.id),[37,41,60,26]);
  assert.deepEqual(workplace.map(row=>row.item.id),[14,55,56]);
  assert.equal(workplace[1].topic,'Laser Engraving');
});
test('the featured flask is the standard 20 oz item with the selected store’s photo and price',async()=>{
  const {shopPhotos}=await vite.ssrLoadModule('/src/shopPhotos.tsx');
  for(const storeId of [1,2]){
    const standard=custom(100+storeId,'Flask',{size:storeId===1?'20 oz':'20oz',color:'White',price:5000+storeId});
    const items=[custom(70,'20oz Speaker flask',{size:'20oz'}),custom(71,'30oz two tone flask',{size:'30oz'}),
      custom(72,'Flask',{size:'30 oz'}),custom(73,'20 oz two tone flask',{size:'20 oz'}),standard,mug,mouse];
    const groups=[{topic:'Sublimation',items}];
    const selected=features.businessItems(groups,storeId).gifts;
    assert.deepEqual(selected.map(row=>row.item),[mug,mouse,standard]);
    const html=business({sublimationProducts:items},storeId);
    assert.match(html,/>20 oz flask</i);
    assert.ok(html.includes('storeId='+storeId+'&amp;kind=custom-item&amp;id='+standard.id+'"'));
    assert.ok(html.includes('$5,00'+storeId));
    assert.doesNotMatch(html,/two tone|speaker flask|30oz/i);
    const photos=shopPhotos(storeId,[],groups,[{id:97,name:'Black polo',image:true}]);
    assert.equal(photos.custom[1].id,standard.id);
    assert.equal(standard.name,'Flask');
  }
});
test('the gift section skips unavailable standard flasks without substituting another style',()=>{
  const items=[custom(61,'30oz two tone flask',{size:'30 oz'}),custom(62,'20oz Speaker flask'),
    custom(63,'Flask',{size:'20 oz',outOfStock:true}),custom(64,'Flask',{size:'20oz',image:false})];
  const gifts=()=>features.businessItems([{topic:'Sublimation',items}],2).gifts;
  assert.equal(gifts().length,0);
  items.push(custom(65,'20oz flask'));
  assert.deepEqual(gifts().map(entry=>entry.item.id),[65]);
});
test('search finds the standard flask with or without a space in the capacity',()=>{
  const standard=custom(90,'Flask',{size:'20 oz',color:'White'});
  const large=custom(91,'30oz two tone flask',{size:'30oz'});
  const {groups}=serviceDirectory({sublimationProducts:[large,standard]});
  for(const term of ['20oz flask','20 oz flask','20-oz flask','20 ounce flask','flask 20oz white']){
    assert.deepEqual(searchCustomItems(term,groups,[]).map(hit=>hit.item),[standard]);
  }
  assert.deepEqual(searchCustomItems('30 oz flask',groups,[]).map(hit=>hit.item),[large]);
});
test('a missing or sold-out variant photo cannot stand in for a different available variant',()=>{
  const variants=[{id:12,name:'Black',image:true,outOfStock:true},{id:13,name:'Blue',image:false}];
  const source=()=>[{topic:'Sublimation',items:[custom(85,'Flask',{size:'20 oz',image:false,variants})]}];
  assert.equal(features.businessItems(source(),1).gifts.length,0);
  variants[1].image=true;
  const html=business({sublimationProducts:source()[0].items},2);
  assert.match(html,/storeId=2&amp;kind=custom-item&amp;id=85&amp;variantId=13/);
  assert.doesNotMatch(html,/variantId=12|storeId=1/);
  variants[1].outOfStock=true;
  assert.equal(features.businessItems(source(),2).gifts.length,0);
});
test('the office selection prefers in-stock items, skips duplicates and ignores non-office merchandise',()=>{
  const rows=[product(1,'School calculator'),product(2,'Desktop calculator',{availability:'Low Stock'}),
    product(3,'Desktop calculator'),product(4,'Cash receipt book',{groupId:'books'}),product(5,'Ledger',{groupId:'books'}),
    product(6,'Desk organizer',{availability:'Out of Stock'}),product(7,'Stamp pad',{image:''}),
    product(8,'3 ring binder'),product(9,'Fruit punch'),product(10,'Full strip stapler')];
  assert.deepEqual(features.officePicks(rows).map(item=>item.id),[3,4,8,10]);
  assert.deepEqual(features.officePicks([rows[0],rows[5],rows[6],rows[8]]),[]);
});
test('only available clothing styles are chosen for the team designer',()=>{
  const shirt=(name,shirtType,stock)=>({name,config:{shirtType},variants:[{id:12,outOfStock:!stock}]});
  const blue=shirt('Navy T-shirt','TEE',true),black=shirt('Black polo','COLLARED',true),sold=shirt('White polo','COLLARED',false);
  assert.equal(features.staffShirt([blue,sold,black]),black);
  assert.equal(features.staffShirt([sold,blue]),blue);
  assert.equal(features.staffShirt([sold]),undefined);
});
test('a sparse store keeps enquiries without making up products or showing paused services',()=>{
  const html=business({unavailableServices:['custom-t-shirts','embroidery','large-format-printing','laser-engraving','sublimation'],
    laserProducts:[custom(9,'Custom stamp')],sublimationProducts:[mug]},2);
  assert.match(html,/Business &amp; Branding|Business <span>&amp; Branding/);
  assert.match(html,/shop\/services\/business-printing/);
  assert.match(html,/Find your store/);
  assert.doesNotMatch(html,/Embroidery|Large Format Printing|Customer appreciation|Coffee mug|Custom stamp|Get a quote|Office essentials|Try your logo|href="#customer-gifts"/);
});
test('the business page keeps branch-specific pricing, print links and product photos',()=>{
  const html=business({sublimationProducts:[{...mug,price:973},mouse],customItemCategories:[stationery]},2);
  assert.match(html,/href="\/shop\/#create\/Business%20Stationery"/);
  assert.match(html,/href="\/shop\/services\/large-format-printing"/);
  assert.match(html,/href="#customer-gifts"/);
  assert.match(html,/\$973/);
  assert.match(html,/storeId=2&amp;kind=custom-item&amp;id=37/);
  assert.doesNotMatch(html,/storeId=1|Branded calendar|Get a quote/);
});
test('common spelling variants find billbooks and mouse pads without renaming the products',()=>{
  const {groups}=serviceDirectory({sublimationProducts:[mouse,mug],customItemCategories:[stationery]});
  for(const query of ['billbooks','bill books','bill-book'])assert.deepEqual(searchCustomItems(query,groups,[]).map(hit=>hit.item.id),[15,18]);
  for(const query of ['mousepad','mouse pads','mouse-pad'])assert.equal(searchCustomItems(query,groups,[])[0].item,mouse);
  assert.equal(searchCustomItems('coffee mugs',groups,[])[0].item,mug);
});
