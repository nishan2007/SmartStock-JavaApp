import test from 'node:test';
import assert from 'node:assert/strict';
import {routeFromLocation} from '../src/routes.mjs';
import {catalogueProducts,departments,departmentSearchKey,filterProducts,inDepartment,shopFromHash,shopUrl,storeLabel,shopIdentity} from '../src/shop.mjs';

test('the shared Deckers mark fills an unbranded Rose Hall listing without overriding store settings',()=>{
  const rose=Object.freeze({id:2,name:'Rosehall'}),skeldon={id:1,name:'Skeldon'};
  const stores=[rose,skeldon];
  assert.equal(storeLabel(rose.name),'Rose Hall');
  assert.equal(storeLabel(skeldon.name),'Skeldon');
  assert.deepEqual(shopIdentity(rose,{name:'SmartStock'},stores),
    {companyName:'Deckers',logo:'/shop/image?storeId=1&kind=logo'});
  assert.deepEqual(shopIdentity(rose,{},[rose]),{companyName:'Deckers',logo:''});
  assert.deepEqual(shopIdentity(rose,{name:'Branch name',logo:'new mark'},stores),
    {companyName:'Branch name',logo:'/shop/image?storeId=2&kind=logo&v=new%20mark'});
  assert.deepEqual(shopIdentity(skeldon,{name:'DECKERS'},stores),{companyName:'DECKERS',logo:''});
});

const products=[
  {name:'Pencil 10',category:'Writing',price:4,brand:'A&B',tags:['Classroom','HB']},
  {name:'Pencil 2',category:'Writing',price:6,brand:'a&b',tags:['Classroom','2B']},
  {name:'A4 copy paper',category:'Office',price:15,brand:'Paper Co',featured:true},
  {name:'Brush set',category:'Art / Craft',price:12,brand:'Colour',tags:['Paint']},
  {name:'Zippered lunch box',category:'Bags',price:25},
  {name:'Travel case',category:'Other',price:8}
];
const names=items=>items.map(item=>item.name);
test('classroom materials and office records are grouped by use even in a general book category',()=>{
  const items=[
    {category:'Books',name:'CSEC past paper (Office Administration)'},
    {category:'Books',name:'Grade 5 Assessment Paper'},
    {category:'Books',name:'Mathematics workbook'},
    {category:'Stationary',name:'Mathematical instruments'},
    {category:'Books',name:'6 Quire Ledger'},
    {category:'Books',name:'Cash receipt duplicate'},
    {category:'Stationary',name:'A3 metallic cardboard'}
  ];
  assert.deepEqual(items.map(p=>departments.filter(d=>inDepartment(p,d)).map(d=>d.id)),[
    ['school'],['school'],['school'],['stationery','school'],['office'],['office'],['stationery','arts-crafts']
  ]);
});
test('legacy category spelling keeps old bookmarks working without changing the original catalogue',()=>{
  const original=Object.freeze({name:'Grey colour pencils',category:'Stationary',price:200});
  const displayed=catalogueProducts([original,...products]);
  assert.equal(original.category,'Stationary');
  assert.equal(displayed[0].category,'Stationery');
  assert.equal(displayed[1],products[0]);
  const selected=shopFromHash('#shop?category=Stationary&q=gray+color');
  assert.equal(selected.category,'Stationery');
  assert.deepEqual(filterProducts(displayed,selected),[displayed[0]]);
  assert.deepEqual(filterProducts(displayed,{query:'stationary pencils'}),[displayed[0]]);
});
test('department search recognises common spelling and punctuation variations',()=>{
  for(const [query,id] of [['stationary','stationery'],['Arts and Crafts','arts-crafts'],['arts & crafts','arts-crafts'],
    ['school-supplies','school'],['office supply','office']]){
    assert.equal(departments.find(item=>departmentSearchKey(item.name)===departmentSearchKey(query)).id,id);
  }
});
test('departments use public categories, tags and names without hiding uncategorised stock',()=>{
  assert.deepEqual(departments.map(dept=>dept.id),['stationery','arts-crafts','school','office']);
  const memberships=products.map(p=>departments.filter(d=>inDepartment(p,d)).map(d=>d.id));
  assert.deepEqual(memberships,[
    ['stationery','school'],['stationery','school'],['stationery','office'],['arts-crafts'],['school'],[]
  ]);
  assert.equal(filterProducts(products,{}).length,products.length);
  assert.deepEqual(names(filterProducts(products,{category:'Other'})),['Travel case']);
  assert.deepEqual(names(filterProducts(products,{department:'school',brand:' A&B ',tags:['2B','HB'],query:'pencil'})),['Pencil 2','Pencil 10']);
  assert.deepEqual(names(filterProducts(products,{department:'arts-crafts',category:'Writing'})),[]);
});
test('sorts prices numerically and names naturally without mutating the store catalogue',()=>{
  const order=names(products);
  assert.equal(filterProducts(products,{})[0].name,'A4 copy paper');
  assert.deepEqual(names(filterProducts(products,{sort:'price-high'})),['Zippered lunch box','A4 copy paper','Brush set','Travel case','Pencil 2','Pencil 10']);
  assert.deepEqual(names(filterProducts(products,{category:'Writing',sort:'price-low'})),['Pencil 10','Pencil 2']);
  assert.deepEqual(names(filterProducts(products,{category:'Writing',sort:'name'})),['Pencil 2','Pencil 10']);
  assert.deepEqual(names(products),order);
});
test('default order surfaces stocked store picks and keeps other sorting explicit',()=>{
  const shelf=[
    {id:2,name:'A',featured:true,availability:'Out of Stock',price:1},
    {id:3,name:'D',featured:true,availability:'In Stock',price:3},
    {id:4,name:'C',availability:'Low Stock',price:4},
    {id:5,name:'B',availability:'In Stock',price:2}
  ];
  assert.deepEqual(names(filterProducts(shelf,{},[shelf[2]])),['D','C','B','A']);
  assert.deepEqual(names(filterProducts(shelf,{sort:'name'},[shelf[2]])),['A','B','C','D']);
  assert.deepEqual(names(filterProducts(shelf,{sort:'price-low'},[shelf[2]])),['A','B','D','C']);
});
test('all shop selections survive opening a link, reloading or restoring history',()=>{
  const empty={department:'',brand:'',query:'',category:'',tags:[],sort:'featured'};
  for(const choice of [{},{query:'blue pen'},{brand:'D&R / A+B?'},{category:'Art / Craft',tags:['A&B','Zürich']},
    {department:'school',brand:'A&B',category:'Bags',query:'Pencil #2?',tags:['HB','Blue'],sort:'price-high'}]){
    const url=new URL(shopUrl(choice),'https://deckers.example');
    assert.equal(routeFromLocation(url.pathname,url.hash),'shop');
    assert.deepEqual(shopFromHash(url.hash),{...empty,...choice});
  }
  assert.equal(shopUrl({brand:'D&R'}),'/shop/#shop/brand/D%26R');
  assert.equal(shopUrl({department:'invalid',brand:'A'}),'/shop/#shop/brand/A');
  assert.deepEqual(shopFromHash('#shop/department/unknown?q=shirt'),empty);
  assert.deepEqual(shopFromHash('#shop/brand/%ZZ'),empty);
  assert.deepEqual(shopFromHash('#shop?tag=Pen&tag=Pen&sort=unknown'),{...empty,tags:['Pen']});
  assert.deepEqual(shopFromHash('#account?q=shirt'),empty);
});
