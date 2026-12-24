import {test} from 'node:test';
import assert from 'node:assert/strict';
import vm from 'node:vm';
import fs from 'node:fs';
const source=fs.readFileSync(new URL('../../src/shared-mobile/app.js',import.meta.url),'utf8');
class Element {
  constructor(){this.dataset={};this.value='';this.children=[];this.classList={toggle(){},remove(){}};}
  addEventListener(name,handler){this['on'+name]=handler;}
  append(...nodes){this.children.push(...nodes);}
  replaceChildren(...nodes){this.children=nodes;}
  setAttribute(name,value){this[name]=value;}
  removeAttribute(name){delete this[name];}
  querySelectorAll(){return [];}
  close(){}
}
const tick=async()=>{for(let i=0;i<12;i++)await new Promise(resolve=>setTimeout(resolve,0));};
test('saved-password submission ignores a second submit while sign-in is pending',async()=>{
  const elements=new Map(),calls=[];let completeLogin;
  const get=id=>{if(!elements.has(id))elements.set(id,new Element());return elements.get(id);};
  const location={pathname:'/employees/mobile-management/',href:'https://deckersapps.deckers.gy/employees/mobile-management/',hash:''};
  const fetch=async(url,options)=>{
    const route=new URL(url,location.href).pathname.split('/').pop(),body=JSON.parse(options.body);calls.push({route,body});
    if(route==='session')return Response.json({ok:false,error:{code:'SESSION_REQUIRED'}},{status:401});
    if(route==='login')return new Promise(resolve=>{completeLogin=()=>resolve(Response.json({ok:true,data:{csrfToken:'signed-in'}}));});
    return Response.json({ok:true,data:route==='state'?{employeeName:'Employee',name:'Phone',apps:[]}: {name:'Employee'}});
  };
  vm.runInNewContext(source,{window:{addEventListener(){}},document:{getElementById:get,addEventListener(){},createElement:()=>new Element()},location,history:{replaceState(){}},fetch,URL,URLSearchParams,AbortController,AbortSignal,DOMException,setTimeout,clearTimeout});
  await tick();
  // Password managers can fill DOM values without firing input/change events.
  get('identifier').value=' employee@example.com ';get('password').value=' saved secret ';
  get('loginForm').onsubmit({preventDefault(){}});get('loginForm').onsubmit({preventDefault(){}});await tick();
  assert.equal(calls.filter(c=>c.route==='login').length,1);
  assert.equal(calls.find(c=>c.route==='login').body.identifier,'employee@example.com');
  assert.equal(calls.find(c=>c.route==='login').body.password,' saved secret ');
  completeLogin();await tick();assert.equal(get('home').hidden,false);assert.equal(get('password').value,'');
});
test('Home switches mounted screens using one employee session and the same CSRF token',async()=>{
  const elements=new Map(),calls=[],mounted=[];let disposals=0;
  const get=id=>{if(!elements.has(id))elements.set(id,new Element());return elements.get(id);};
  const apps=[{key:'ORDERS',name:'Orders',localOnly:false},{key:'INVENTORY',name:'Inventory',localOnly:false}];
  const location={pathname:'/employees/mobile-management/',href:'https://timeclock.deckers.gy/employees/mobile-management/',origin:'https://timeclock.deckers.gy',hash:''};
  const fetch=async(url,options)=>{
    const route=new URL(url,location.href).pathname.split('/').pop(),body=JSON.parse(options.body);calls.push({route,body,headers:options.headers});
    const data=route==='session'?{csrfToken:'one-session',permissions:[],userId:7}:route==='state'?{screens:true,employeeName:'Test Employee',name:'Test Phone',apps}:route==='screen'?{app:body.app,path:'/employees/orders.html'}:{};
    return Response.json({ok:true,data});
  };
  const window={addEventListener(){},DeckersScreens:{mount:async(host,packet,bridge)=>{mounted.push(packet.app);assert.equal((await bridge.session()).csrfToken,'one-session');await bridge.api(packet.app==='ORDERS'?'orders/dashboard':'inventory/search',{});return ()=>disposals++;}}};
  vm.runInNewContext(source,{window,document:{getElementById:get,createElement:()=>new Element(),addEventListener(){}},location,history:{replaceState(){}},fetch,URL,URLSearchParams,AbortController,AbortSignal,DOMException,setTimeout,clearTimeout});
  await tick();
  assert.equal(get('workspaceTitle').textContent,'Your workspace');
  get('apps').children[0].onclick();await tick();
  assert.equal(get('workspaceTitle').textContent,'Orders');
  assert.equal(get('homeTab')['aria-current'],'page');
  assert.equal(get('screenPanel').hidden,false);
  await get('homeTab').onclick();await tick();
  get('apps').children[1].onclick();await tick();
  assert.deepEqual(mounted,['ORDERS','INVENTORY']);assert.equal(disposals,1);
  assert.equal(calls.filter(call=>call.route==='session').length,1);
  assert.equal(calls.filter(call=>call.route==='open'||call.route==='login').length,0);
  assert.equal(calls.filter(call=>call.route==='screen-api').length,2);
  assert.ok(calls.filter(call=>call.route==='screen-api').every(call=>call.headers['X-CSRF-Token']==='one-session'));
  assert.equal(location.pathname,'/employees/mobile-management/');
});

for(const companyApproval of [false,true])test(`workspace and temporary store selections route multiple apps (company approval ${companyApproval})`,async()=>{
  const skeldon={id:1,name:'Skeldon'},rosehall={id:2,name:'Rosehall'},assigned=[skeldon,rosehall];
  const apps=[{key:'ORDERS',name:'Orders',localOnly:false},{key:'INVENTORY',name:'Inventory',localOnly:false},
    {key:'RECEIVING',name:'Receiving',localOnly:true}];
  const elements=new Map(),calls=[],mounts=[];let rosehallOffline=true;
  const get=id=>{if(!elements.has(id))elements.set(id,new Element());return elements.get(id);};
  const location={pathname:'/employees/mobile-management/',href:'https://deckersapps.deckers.gy/employees/mobile-management/',hash:''};
  const fetch=async(input,options)=>{
    const url=new URL(input,location.href),route=url.pathname.split('/').pop(),body=JSON.parse(options.body);
    const remote=url.hostname==='store-2-web.deckers.gy'||url.pathname.startsWith('/employees/stores/2/'),store=remote?rosehall:skeldon;
    calls.push({url,route,body,options});
    if(remote&&rosehallOffline)throw new TypeError('Failed to fetch');
    const data=route==='session'?{csrfToken:`csrf-${store.id}`,locationId:store.id,employeeKey:'same-employee'}:
      route==='state'?{screens:true,employeeName:'Employee',name:'Phone',apps,store:{...store,assigned}}:
      route==='screen'?{app:body.app,path:'/employees/orders.html'}:
      route==='network-challenge'?{challenge:`proof-${store.id}`,probeUrl:`https://store-${store.id}-lan.deckers.gy/mobile-management/network-probe`}:{};
    return Response.json({ok:true,data});
  };
  const window={addEventListener(){},DeckersScreens:{mount:async(host,packet,bridge)=>{
    mounts.push([packet.app,(await bridge.session()).locationId]);
    const routes={ORDERS:'orders/dashboard',INVENTORY:'inventory/search',RECEIVING:'mobile/receiving/search'};
    await bridge.api(routes[packet.app],{});return ()=>{};
  }}};
  vm.runInNewContext(source,{window,document:{getElementById:get,createElement:()=>new Element(),addEventListener(){},
    querySelector:()=>companyApproval?{}:null},location,history:{replaceState(){}},fetch,URL,URLSearchParams,AbortController,AbortSignal,DOMException,setTimeout,clearTimeout});
  await tick();
  assert.equal(get('workspaceStore').value,'1');
  get('nextStore').value='2';get('apps').children[0].onclick();await tick();
  assert.match(get('status').textContent,/Could not connect to Rosehall/);
  assert.equal(calls.filter(entry=>entry.route==='screen').length,0,'A failed Rosehall selection must never open the Skeldon app');
  rosehallOffline=false;get('apps').children[0].onclick();await tick();
  assert.equal(get('screenStore').textContent,'Rosehall');
  await get('homeTab').onclick();await tick();
  assert.equal(get('workspaceStore').value,'1');assert.equal(get('nextStore').value,'');
  get('apps').children[1].onclick();await tick();
  await get('homeTab').onclick();await tick();
  get('workspaceStore').value='2';await get('workspaceStore').onchange();await tick();
  get('apps').children[2].onclick();await tick();
  await get('homeTab').onclick();await tick();
  assert.equal(get('workspaceStore').value,'2');
  assert.deepEqual(mounts,[['ORDERS',2],['INVENTORY',1],['RECEIVING',2]]);
  const operations=calls.filter(entry=>entry.route==='screen-api');
  const target=companyApproval?'https://deckersapps.deckers.gy/employees/stores/2':'https://store-2-web.deckers.gy';
  assert.equal(calls.filter(entry=>entry.url.href===target+'/employees/api/v1/auth/session').length,2);
  assert.ok(calls.every(entry=>entry.route!=='login'&&entry.route!=='verify'));
  const operationPath='/employees/mobile-management/screen-api';
  assert.deepEqual(operations.map(entry=>entry.url.href),[target+operationPath,'https://deckersapps.deckers.gy'+operationPath,target+operationPath]);
  assert.equal(operations[0].options.headers['X-CSRF-Token'],'csrf-2');
  assert.equal(operations[1].options.headers['X-CSRF-Token'],'csrf-1');
  assert.equal(operations[0].options.credentials,'include');
  assert.equal(operations[2].body.challenge,'proof-2');
  assert.ok(calls.some(entry=>entry.route==='network-probe'&&entry.url.hostname==='store-2-lan.deckers.gy'&&entry.options.credentials==='omit'));
  assert.equal(location.href,'https://deckersapps.deckers.gy/employees/mobile-management/');
});

test('Payroll switches the actual paying store, preserving the period and failing closed offline',async()=>{
  const payroll=fs.readFileSync(new URL('../../src/employee-web/payroll.js',import.meta.url),'utf8');
  const stores=[{id:1,name:'Skeldon'},{id:2,name:'Rosehall'}],elements=new Map(),payments=[];
  const get=id=>{if(!elements.has(id))elements.set(id,new Element());return elements.get(id);};
  const location={pathname:'/employees/mobile-management/',href:'https://deckersapps.deckers.gy/employees/mobile-management/',hash:''};
  const period='2026-12-01:2026-12-15';
  let offline=true,screen;
  const fetch=async(input,options)=>{
    const url=new URL(input,location.href),route=url.pathname.split('/').pop(),body=JSON.parse(options.body);
    const id=url.pathname.startsWith('/employees/stores/2/')?2:1;
    if(id===2&&offline)throw new TypeError('Offline');
    let data;
    if(route==='session')data={csrfToken:'csrf-'+id,locationId:id,employeeKey:'manager'};
    if(route==='state')data={screens:true,employeeName:'Manager',name:'Phone',apps:[{key:'PAYROLL',name:'Payroll',localOnly:false}],store:{...stores[0],assigned:stores}};
    if(route==='screen')data={app:body.app,path:'/employees/payroll.html'};
    if(body.route==='payroll/dashboard'){
      if(id===2)assert.equal(body.payload.period,period);
      data={currentStore:id,defaultStore:id,stores,today:'2026-12-16',periods:[period],selectedPeriod:period,
        rows:[{userId:9,name:'Test Employee',stores:[1,2],start:'2026-12-01',end:'2026-12-15',paid:0,total:200,balance:200,hours:2}]};
    }
    if(body.route==='payroll/pay'){
      payments.push([id,body.payload.storeId,options.headers['X-CSRF-Token'],body.payload.amount]);
      data={recorded:true};
    }
    return Response.json({ok:true,data});
  };
  const window={addEventListener(){},DeckersScreens:{mount:async(host,packet,bridge)=>{
    const nodes=new Map();
    screen=id=>{if(!nodes.has(id))nodes.set(id,new Element());return nodes.get(id);};
    vm.runInNewContext(payroll,{document:{getElementById:screen,createElement:()=>new Element()},
      window:{addEventListener(){},location:new URL(packet.path,location.href),switchPayrollStore:bridge.switchPayrollStore},
      crypto,URLSearchParams,fetch:async(path,options)=>Response.json({ok:true,data:await bridge.api(path.split('/v1/')[1],JSON.parse(options.body))})});
    return ()=>{};
  }}};
  vm.runInNewContext(source,{window,document:{getElementById:get,createElement:()=>new Element(),addEventListener(){},querySelector:()=>({})},
    location,history:{replaceState(){}},fetch,URL,URLSearchParams,AbortController,AbortSignal,DOMException,setTimeout,clearTimeout});
  await tick();await get('apps').children[0].onclick();await tick();
  const choose=async value=>{screen('payrollStore').value=value;await screen('payrollStore').onchange();await tick();};
  await choose('0');
  screen('payrollEmployees').children[0].children[0].onclick();
  assert.equal(screen('payrollEmployees').children[0].children.at(-1).onsubmit,undefined);
  await choose('2');
  assert.equal(screen('payrollEmployees').children.length,0);
  assert.deepEqual(payments,[]);
  offline=false;await choose('2');
  assert.equal(get('screenStore').textContent,'Rosehall');
  const form=screen('payrollEmployees').children[0].children.at(-1);
  assert.equal(form.children[1].textContent,'Save payment at Rosehall');
  await form.onsubmit({preventDefault(){}});
  assert.deepEqual(payments,[[2,2,'csrf-2',200]]);
  await choose('1');
  assert.equal(get('screenStore').textContent,'Skeldon');
});

test('discovers an assigned store on another network and switches only after confirmation',async()=>{
  const skeldon={id:1,name:'Skeldon'},rosehall={id:2,name:'Rosehall'};
  const elements=new Map(),calls=[];
  function get(id){
    if(!elements.has(id))elements.set(id,new Element());
    return elements.get(id);
  }
  get('networkDialog').showModal=()=>{get('networkDialog').open=true;};
  get('networkDialog').close=()=>{get('networkDialog').open=false;};
  get('networkStoreSwitch').remove=()=>elements.delete('networkStoreSwitch');
  get('networkMessage').after=button=>elements.set(button.id,button);
  const location={pathname:'/employees/mobile-management/',href:'https://deckersapps.deckers.gy/employees/mobile-management/',hash:''};
  const fetch=async(input,options)=>{
    const url=new URL(input,location.href),route=url.pathname.split('/').pop();
    calls.push({url,route,options});
    if(route==='network-location'){
      assert.equal(url.port,'8444');
      assert.equal(options.credentials,'omit');
      assert.equal(options.redirect,'error');
      assert.equal(options.body,undefined);
      // A stale DNS entry points at Rosehall under Skeldon's name.
      return Response.json({storeId:2});
    }
    if(route==='network-probe')throw new TypeError('Skeldon is unreachable');
    const store=url.hostname==='store-2-web.deckers.gy'?rosehall:skeldon;
    const data=route==='session'?{csrfToken:`csrf-${store.id}`,locationId:store.id,employeeKey:'same-employee'}:
      route==='state'?{screens:true,employeeName:'Employee',name:'Phone',store:{...store,assigned:[skeldon,rosehall]},
        apps:[{key:'RECEIVING',name:'Receiving',localOnly:true}]}:
      route==='network-challenge'?{challenge:'skeldon-proof',probeUrl:'https://store-1-lan.deckers.gy:8444/mobile-management/network-probe'}:{};
    return Response.json({ok:true,data});
  };
  const document={getElementById:id=>id==='networkStoreSwitch'?elements.get(id):get(id),createElement:()=>new Element(),addEventListener(){}};
  vm.runInNewContext(source,{window:{addEventListener(){}},document,location,history:{replaceState(){}},fetch,URL,URLSearchParams,
    AbortController,AbortSignal,DOMException,setTimeout:(fn,ms)=>setTimeout(fn,ms===250?0:ms),clearTimeout});
  await tick();
  assert.equal(get('connectionText').textContent,'Rosehall network reached');
  assert.equal(get('workspaceStore').value,'1');
  assert.ok(calls.every(entry=>entry.url.hostname!=='store-2-web.deckers.gy'));
  get('apps').children[0].onclick();await tick();
  assert.equal(get('networkStoreSwitch').textContent,'Switch to Rosehall');
  assert.ok(calls.every(entry=>entry.route!=='screen'&&entry.url.hostname!=='store-2-web.deckers.gy'));
  await get('networkStoreSwitch').onclick();await tick();
  assert.equal(get('workspaceStore').value,'2');
  assert.ok(calls.some(entry=>entry.route==='state'&&entry.url.hostname==='store-2-web.deckers.gy'
    &&entry.options.headers['X-Deckers-Workspace-Store']==='2'));
});


for(const remembered of [false,true])test('closing workspace revokes only temporary sessions: '+remembered,async()=>{
  const elements=new Map(),events={},calls=[];
  const get=id=>{if(!elements.has(id))elements.set(id,new Element());return elements.get(id);};
  const location={pathname:'/employees/mobile-management/',href:'https://timeclock.deckers.gy/employees/mobile-management/',hash:''};
  const fetch=async(url,options)=>{
    const route=new URL(url,location.href).pathname.split('/').pop();calls.push({route,options});
    return Response.json({ok:true,data:route==='session'?{csrfToken:'exit-csrf',rememberDevice:remembered}:route==='state'?{employeeName:'Employee',name:'Device',apps:[]}: {}});
  };
  const window={addEventListener(name,fn){events[name]=fn;}};
  vm.runInNewContext(source,{window,document:{getElementById:get,addEventListener(){}},location,history:{replaceState(){}},fetch,URL,URLSearchParams,AbortController,AbortSignal,DOMException,setTimeout,clearTimeout});
  await tick();events.pagehide();await tick();
  const logouts=calls.filter(c=>c.route==='logout');assert.equal(logouts.length,remembered?0:1);
  if(!remembered){assert.equal(logouts[0].options.keepalive,true);assert.equal(logouts[0].options.headers['X-CSRF-Token'],'exit-csrf');assert.equal(get('apps').children.length,0);}
});

test('login never sends an employee persistence preference and uses the server MFA policy',async()=>{
  const elements=new Map(),calls=[];
  const get=id=>{if(!elements.has(id)){const el=new Element();el.focus=()=>{};elements.set(id,el);}return elements.get(id);};
  const location={pathname:'/employees/mobile-management/',href:'https://timeclock.deckers.gy/employees/mobile-management/',hash:''};
  const fetch=async(url,options)=>{
    const route=new URL(url,location.href).pathname.split('/').pop(),body=JSON.parse(options.body);calls.push({route,body});
    if(route==='session')return Response.json({ok:false,error:{code:'SESSION_REQUIRED'}},{status:401});
    return Response.json({ok:true,data:route==='login'?{mfaRequired:true,preauth:'challenge'}:route==='verify'?{csrfToken:'verified',rememberDevice:true}:{employeeName:'Employee',name:'Phone',apps:[]}});
  };
  vm.runInNewContext(source,{window:{addEventListener(){}},document:{getElementById:get,addEventListener(){}},location,history:{replaceState(){}},fetch,URL,URLSearchParams,AbortController,AbortSignal,DOMException,setTimeout,clearTimeout});
  await tick();get('identifier').value='employee';get('password').value='password';
  get('loginForm').onsubmit({preventDefault(){}});await tick();
  assert.equal(calls.find(c=>c.route==='login').body.rememberDevice,undefined);
  get('code').value='123456';get('mfaForm').onsubmit({preventDefault(){}});await tick();
  const verification=calls.find(c=>c.route==='verify').body;assert.equal(verification.preauth,'challenge');assert.equal(verification.rememberDevice,undefined);assert.equal(get('home').hidden,false);
});

test('iPhone autofill waits for the initial session probe and keeps credentials committed after submit',async()=>{
  const elements=new Map(),calls=[];let completeProbe;
  const get=id=>{if(!elements.has(id))elements.set(id,new Element());return elements.get(id);};
  const location={pathname:'/employees/mobile-management/',href:'https://deckersapps.deckers.gy/employees/mobile-management/',hash:''};
  const fetch=async(url,options)=>{
    const route=new URL(url,location.href).pathname.split('/').pop(),body=JSON.parse(options.body);calls.push({route,body});
    if(route==='session')return new Promise(resolve=>{completeProbe=()=>resolve(Response.json({ok:false,error:{code:'SESSION_REQUIRED'}},{status:401}));});
    return Response.json({ok:true,data:route==='login'?{csrfToken:'signed-in'}:route==='state'?{employeeName:'Employee',name:'Phone',apps:[]}:{name:'Employee'}});
  };
  vm.runInNewContext(source,{window:{addEventListener(){}},document:{getElementById:get,addEventListener(){},createElement:()=>new Element()},location,history:{replaceState(){}},fetch,URL,URLSearchParams,AbortController,AbortSignal,DOMException,setTimeout,clearTimeout});
  get('loginForm').onsubmit({preventDefault(){}});
  // Safari commits these without input/change, after dispatching submit.
  get('identifier').value=' employee@example.com ';get('password').value=' saved password ';
  await tick();assert.equal(calls.filter(c=>c.route==='login').length,0);
  completeProbe();await tick();
  const logins=calls.filter(c=>c.route==='login');assert.equal(logins.length,1);
  assert.equal(logins[0].body.identifier,'employee@example.com');assert.equal(logins[0].body.password,' saved password ');
  assert.equal(get('home').hidden,false);assert.equal(get('password').value,'');
});

test('an incomplete autofill sends no auth request and allows a completed manual retry',async()=>{
  const elements=new Map(),calls=[];
  const get=id=>{if(!elements.has(id))elements.set(id,new Element());return elements.get(id);};
  const location={pathname:'/employees/mobile-management/',href:'https://deckersapps.deckers.gy/employees/mobile-management/',hash:''};
  const fetch=async(url,options)=>{
    const route=new URL(url,location.href).pathname.split('/').pop();calls.push(route);
    if(route==='session')return Response.json({ok:false,error:{code:'SESSION_REQUIRED'}},{status:401});
    return Response.json({ok:true,data:route==='login'?{csrfToken:'signed-in'}:route==='state'?{employeeName:'Employee',name:'Phone',apps:[]}:{name:'Employee'}});
  };
  vm.runInNewContext(source,{window:{addEventListener(){}},document:{getElementById:get,addEventListener(){},createElement:()=>new Element()},location,history:{replaceState(){}},fetch,URL,URLSearchParams,AbortController,AbortSignal,DOMException,setTimeout,clearTimeout});
  await tick();get('identifier').value='employee';get('loginForm').onsubmit({preventDefault(){}});await tick();
  assert.equal(calls.filter(c=>c==='login').length,0);assert.match(get('status').textContent,/tap Sign in/);
  get('password').value='saved password';get('loginForm').onsubmit({preventDefault(){}});await tick();
  assert.equal(calls.filter(c=>c==='login').length,1);assert.equal(get('home').hidden,false);
});
