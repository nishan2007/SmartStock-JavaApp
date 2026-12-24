import test from 'node:test';
import assert from 'node:assert/strict';
import {publicPage,validate,dispatch} from './bridge.mjs';
const request={branch:1,query:'mug'};
const now=Date.now();
const data={capturedAt:new Date(now).toISOString(),locationId:1,store:{id:1},settings:{currency:'GYD'},
  servingBackup:false,products:[{id:1,name:'Mug',cost:35,price:50,availability:'In Stock',image:'available'}],
  unavailableServices:[],sublimationProducts:[{id:2,name:'Mug',outOfStock:false,variants:[{id:3,color:'red',outOfStock:true}]}]};
test('separate custom variants and retail availability',()=>{
  const r=publicPage(data,request,now);
  assert.equal(r.items.length,2);
  assert.equal(r.items[0].status,'in');
  assert.equal(r.items[1].status,'out');
  assert.equal(r.items[0].cost,undefined);
  assert.equal(publicPage(data,{...request,stock:'in'},now).items.length,1);
  assert.equal(publicPage({...data,products:[],sublimationProducts:[]},request,now).coverage,'no listings');
});
test('reject stale data, other stores and fallback servers',()=>{
  for(const patch of [{locationId:2},{store:{id:2}},{servingBackup:true},{capturedAt:'bad'},
    {capturedAt:new Date(now-610000).toISOString()}])assert.throws(()=>publicPage({...data,...patch},request,now));
});
test('no arbitrary commands, URLs, staff enumeration or branch overrides',()=>{
  assert.throws(()=>validate('catalog_search',{...request,url:'https://example.org/'}));
  assert.throws(()=>validate('employee_status',{branch:1,alias:'other'}));
  assert.doesNotThrow(()=>validate('employee_status',{branch:1,alias:'harry',platform:'Instagram'}));
  assert.throws(()=>validate('employee_status',{branch:1,alias:'harry',platform:'all'}));
  assert.throws(()=>validate('item_photo',{branch:2,photoId:-1,kind:'custom'}));
  assert.throws(()=>validate('catalog_search',{branch:3,query:''}));
  assert.throws(()=>validate('edit',request));
});
test('MCP exposes only read operations',async()=>{
  const r=await dispatch({id:1,method:'tools/list'});
  assert.equal(r.result.tools.length,4);
  assert.ok(r.result.tools.every(t=>t.annotations.readOnlyHint));
  assert.equal((await dispatch({id:2,method:'tools/call',params:{name:'delete'}})).result.isError,true);
});
