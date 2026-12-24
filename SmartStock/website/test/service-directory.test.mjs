import test from 'node:test';
import assert from 'node:assert/strict';
import {serviceDirectory} from '../src/serviceDirectory.mjs';
import {matchCustomItem,searchCatalog,searchCustomItems} from '../src/search.mjs';
import {questionsFor,descriptionWithAnswers,repeatDraft} from '../src/quoteGuide.mjs';

const mug={id:1,name:'Travel mug',itemType:'Tumblers',variants:[
  {id:11,name:'Small cup',color:'Blue',size:'8oz'},
  {id:12,name:'Large cup',color:'Green',size:'12oz'}
]};
const shirt={id:2,name:'Team polo',variants:[{id:21,name:'Sports polo',color:'Blue',size:'XL'}]};
test('shirt search keeps exact garment sizes, cuts and colour spellings together',()=>{
  const tee={...shirt,name:'Team T-shirt',config:{shirtType:'TEE',neckline:'V'},variants:[
    {id:41,color:'Gray',size:'2XL'},
    {id:42,color:'Gray',size:'XL'},
    {id:43,color:'Blue',size:'M'}
  ]};
  const find=query=>searchCustomItems(query,[],[tee]);
  assert.equal(find('M')[0].variantId,43);
  assert.equal(find('grey XL V-neck tshirt')[0].variantId,42);
  assert.equal(find('2XL gray v neck tee')[0].variantId,41);
  assert.deepEqual(find('gray L'),[]);
  assert.deepEqual(find('blue XL'),[]);
  assert.deepEqual(find('Team S'),[]);
  assert.deepEqual(find('round neck'),[]);
});
const catalog={
  sublimationProducts:[mug],laserProducts:[{id:3,name:'Coaster'}],shirts:[shirt],
  customItemCategories:[
    {name:'Sublimation',items:[mug,{id:4,name:'Key ring'}]},
    {name:'Embroidery',items:[{id:5,name:'Cap'}]},
    {name:'Greeting cards',items:[{id:6,name:'Birthday invitation'}]},
    {name:'Unpublished',items:[]}
  ]
};
test('the four signature services come first, with a single destination for each published topic',()=>{
  const {topics,directory,groups}=serviceDirectory(catalog);
  assert.deepEqual(topics.slice(0,4),['Custom T-Shirts','Embroidery','Laser Engraving','Sublimation']);
  assert.equal(new Set(topics).size,topics.length);
  assert.ok(topics.includes('Greeting cards')&&topics.includes('3D Printing'));
  assert.ok(!topics.includes('Unpublished'));
  assert.deepEqual(directory.slice(0,4).map(row=>row.count),[1,1,1,2]);
  assert.deepEqual(groups.find(group=>group.topic==='Sublimation').items.map(item=>item.id),[1,4]);
  assert.equal(catalog.sublimationProducts.length,1);
  assert.ok(serviceDirectory(null).topics.includes('Custom T-Shirts'));
});
test('paused services stay out of both editorial and store-supplied entries',()=>{
  const {topics,groups,directory}=serviceDirectory({...catalog,unavailableServices:['embroidery','laser-engraving','custom-t-shirts']});
  for(const name of ['Embroidery','Laser Engraving','Custom T-Shirts']){
    assert.ok(!topics.includes(name));
    assert.ok(!groups.some(group=>group.topic===name));
    assert.ok(!directory.some(row=>row.topic===name));
  }
  assert.deepEqual(searchCustomItems('coaster',groups,[]),[]);
});
test('global search finds published items, shirt colours, brand names and printer services',()=>{
  const {groups}=serviceDirectory(catalog);
  assert.deepEqual(searchCustomItems('cup BLUE',groups,[shirt]),[{topic:'Sublimation',item:mug,variantId:11}]);
  assert.deepEqual(searchCustomItems('green 8oz',groups,[shirt]),[]);
  assert.equal(matchCustomItem({...mug,color:'Blue'},['blue','12oz']),null);
  assert.deepEqual(searchCustomItems('Blue XL',groups,[shirt]),[{topic:'Custom T-Shirts',shirt,variantId:21}]);
  assert.deepEqual(searchCustomItems('invitation',groups,[]).map(r=>r.topic),['Greeting cards']);
  assert.deepEqual(searchCustomItems(' ',groups,[shirt]),[]);
  assert.ok(matchCustomItem(mug,['mug','12oz']));
  assert.equal(searchCatalog('BIC pen',[{name:'Blue pen',brand:'Bic'}]).products.length,1);
  assert.equal(searchCatalog('t-shirt printing',[]).services[0].name,'Custom T-Shirts');
  assert.equal(searchCatalog('engraved wood',[]).services[0].name,'Laser Engraving');
  for(const words of ['embroidered bags','embroidery on cloth','your own shirts','embroidering on my own shirt','embroidered towels']){
    assert.ok(searchCatalog(words,[]).services.some(row=>row.name==='Embroidery'),words);
  }
  for(const words of ['laser stamps','engraved tags','laser engraving on my own item']){
    assert.ok(searchCatalog(words,[]).services.some(row=>row.name==='Laser Engraving'),words);
  }
});
test('custom requests collect the relevant details and can be repeated',()=>{
  for(const [topic,key] of [['Laser Engraving','engraving'],['Sublimation','design'],['Embroidery','garment'],['Custom T-Shirts','sizes']]){
    const questions=questionsFor(topic),answers={[key]:'Sample details',placement:'Front'};
    const saved=descriptionWithAnswers('A gift',answers,questions);
    assert.deepEqual(repeatDraft(saved,questions),{description:'A gift',answers,modelUnits:''});
  }
});
