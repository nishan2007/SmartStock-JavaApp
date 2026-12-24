// Synthetic browser acceptance only. Never connects to a configured store or Supabase.
import {createServer} from 'node:http';
import {readFile,mkdir} from 'node:fs/promises';
import {createRequire} from 'node:module';
import assert from 'node:assert/strict';
const require=createRequire(import.meta.url),{chromium}=require('playwright');
const assets=new URL('../src/employee-web/',import.meta.url),output=new URL('../target/balance-sheet-web-ui/',import.meta.url);
let revision=1,authenticated=true,historyAllowed=true,mutations=0,nextEvent=1,dropNextMutation=false,activations=0;
const paidEntries=[];
const drafts=new Map(),events=[],replies=new Map(),sharedFields={};
let defaultFrom='2026-10-26',defaultTo='2026-10-28',activeFrom=defaultFrom,activeTo=defaultTo;
const opens=[];
const sheet={balanceBf:0,cashInHand:0,totalIncome:100,totalReceivables:0,totalExpenses:0,totalPayables:0,balanceCf:100,
 income:[{label:'SALE CASH',amount:100}],receivables:[],expenses:[],payables:[],drawerCash:[],deviceSales:[],deviceOrders:[],devicePayments:[],accountPayments:[],bankTransactions:[],pendingCheques:[],drawerChecks:[],overseasCash:{broughtForward:0,received:0,expenses:0,carriedForward:0,lines:[]}};
const snapshot=()=>structuredClone({sheet,from:'2026-10-25',to:'2026-10-25',drafts:[...drafts.values()]});
const append=(type,details={})=>{events.unshift({eventId:nextEvent++,revision,eventType:type,employee:'Fixture Employee',device:'Fixture browser',capturedAt:details.capturedAt,receivedAt:new Date().toISOString(),details,after:snapshot(),before:events[0]?.after||null});};
const server=createServer(async(req,res)=>{try{
 const path=new URL(req.url,'http://localhost').pathname;res.setHeader('Cache-Control','no-store');
 if(path.startsWith('/employees/api/v1/')){
  let text='';for await(const chunk of req)text+=chunk;const b=JSON.parse(text||'{}'),route=path.slice('/employees/api/v1/'.length);
  res.setHeader('Content-Type','application/json');const send=data=>res.end(JSON.stringify({ok:true,data}));const fail=(status,message)=>{res.statusCode=status;res.end(JSON.stringify({ok:false,error:{code:status===409?'BALANCE_SHEET_CONFLICT':'SESSION_EXPIRED',message}}));};
  if(route==='activate'){assert.equal(b.token,'fixture-activation-token-1234567890');activations++;return send({activated:true});}
  if(route==='auth/login'){authenticated=true;return send({});}
  if(!authenticated)return fail(401,'Sign in again.');
  if(route==='auth/session')return send({csrfToken:'fixture',userId:12,permissions:['BALANCE_SHEET','BALANCE_DRAWER','EDIT_BALANCE_SHEET',...(historyAllowed?['VIEW_BALANCE_SHEET_HISTORY']:[])]});
  assert.equal(req.headers['x-csrf-token'],'fixture');
  if(route==='auth/logout'){authenticated=false;return send({});}
  assert.equal(route,'balance-sheet');
  if(b.action==='OPEN'){opens.push(b);activeFrom=b.from??defaultFrom;activeTo=b.to??defaultTo;}
  if(b.action==='OPEN'||b.action==='POLL')return send({workspaceId:'00000000-0000-0000-0000-000000000001',revision,storeZoneId:'America/Guyana',isAdmin:true,from:activeFrom,to:activeTo,sheet,drafts:[...drafts.values()],sharedFields});
  if(b.action==='CAPTURE'){
   if(replies.has(b.eventKey))return send(replies.get(b.eventKey));
   const old=drafts.get(b.formId);
   if(b.content.kind==='SHARED_SHEET')Object.assign(sharedFields,b.content.values);
   else {
    if((old?.revision||0)!==b.formRevision)return fail(409,'Entry changed in another window.');
    drafts.set(b.formId,{formId:b.formId,revision:b.formRevision+1,content:b.content});
   }
   revision++;append(b.eventType,b);const result={revision,formRevision:b.formRevision+1};replies.set(b.eventKey,result);return send(result);
  }
  if(b.action==='MUTATE'){
   if(replies.has(b.eventKey))return send(replies.get(b.eventKey));
   if(b.expectedRevision!==revision)return fail(409,'The sheet changed.');mutations++;revision++;
   if(b.change==='ADD_EXPENSE'){
    const expense=b.payload.expense;
    assert(expense.expenseDate>=activeFrom&&expense.expenseDate<=activeTo);
    const paid=expense.status==='PAID';
    if(paid)paidEntries.push({...expense,expenseId:mutations});
    sheet[paid?'expenses':'payables'].push({label:expense.category+' - '+expense.payee,amount:expense.amount});
    sheet[paid?'totalExpenses':'totalPayables']+=Number(expense.amount);
   }
   if(drafts.has(b.formId))drafts.get(b.formId).content.status='posted';
   append(b.change,b);const result={updated:true,revision,submissionId:42,expenseId:mutations};replies.set(b.eventKey,result);if(dropNextMutation){dropNextMutation=false;res.destroy();return;}return send(result);
  }
  if(b.action==='HISTORY')return send({events:events.filter(e=>!b.before||e.eventId<b.before),hasMore:false});
  if(b.action==='EVENT'){const e=events.find(e=>e.eventId===b.eventId);return send({after:e.after,before:e.before});}
  if(b.action==='READ'){
   if(b.query==='EXPENSES')return send({rows:paidEntries.filter(r=>r.expenseDate>=activeFrom&&r.expenseDate<=activeTo)});
   if(b.query==='PAYABLES')return send({rows:[{expenseId:34,payee:'Paper Plus',amount:7000}]});
   if(b.query==='CHEQUES')return send({rows:[{sourceId:12,sourceType:'SALE',amount:4000}]});
   if(b.query==='DRAW_RANGES')return send({rows:[{sessionId:87,label:'Register 1',openedDate:activeFrom,closedDate:activeTo,status:'Closed'}]});
   if(b.query==='WORKSPACES')return send({rows:[{workspaceId:'00000000-0000-0000-0000-000000000001',from:'2026-10-25',to:'2026-10-25',cashDrawerSessionIds:[]}]});
   if(b.query==='EDIT_CONTEXT')return send({context:{submissionId:42,periodStart:'2026-10-25',periodEnd:'2026-10-25',notes:'Saved notes',eligibility:{editable:true,currentRevision:0},expenses:[],otherIncome:[],auditHistory:[]}});
   if(b.query==='SUBMISSIONS')return send({rows:[{submissionId:42,periodStart:'2026-10-25',periodEnd:'2026-10-25',submittedByName:'Fixture',revisionNo:0,balanceCf:100}]});
   if(b.query==='SUBMISSION')return send({sheet});
   return send({rows:[]});
  }
  throw Error('Unknown fixture action '+b.action);
 }
 const resource=new Map([['logo.png','Images/Deckers.png'],['BALANCE_SHEET.png','shared-mobile/icons/BALANCE_SHEET.png'],['icons.ttf','mobile-web/minutes-icons.ttf'],['screens.js','shared-mobile/screens.js'],['app.css','shared-mobile/app.css']]).get(path.split('/').at(-1));
 if(resource){
  res.setHeader('Content-Type',resource.endsWith('.png')?'image/png':resource.endsWith('.js')?'application/javascript':'text/css');
  return res.end(await readFile(new URL('../'+resource,assets)));
 }
 if(path==='/mounted.js'){
  res.setHeader('Content-Type','application/javascript');
  return res.end('export function mount({document,window,location,history,fetch,setInterval,setTimeout,clearTimeout}){\n'+await readFile(new URL('balance-sheet.js',assets),'utf8')+'\n}');
 }
 const file=path.split('/').at(-1);if(!['balance-sheet.html','balance-sheet.js','balance-sheet.css'].includes(file)){res.statusCode=404;return res.end();}
 res.setHeader('Content-Type',file.endsWith('.js')?'application/javascript':file.endsWith('.css')?'text/css':'text/html');res.end(await readFile(new URL(file,assets)));
}catch(e){res.statusCode=500;res.end(String(e.stack));}});
await new Promise(resolve=>server.listen(0,'127.0.0.1',resolve));await mkdir(output,{recursive:true});
const browser=await chromium.launch({headless:true,...(process.env.PLAYWRIGHT_CHANNEL?{channel:process.env.PLAYWRIGHT_CHANNEL}:{})});
try{
 const context=await browser.newContext({viewport:{width:1440,height:1000}}),page=await context.newPage(),errors=[];
 page.on('pageerror',e=>errors.push(e.message));
 await page.goto('http://127.0.0.1:'+server.address().port+'/employees/balance-sheet.html');await page.locator('#workspace').waitFor({state:'visible'});
 await page.waitForFunction(()=>document.getElementById('to').value==='2026-10-28');
 assert.equal(await page.locator('#from').inputValue(),'2026-10-26');
 assert.equal(await page.locator('#actions [data-change="RECOVER_LEGACY_CASH"]').count(),0);
 assert.equal(await page.locator('#actions [data-change="SET_BALANCE_BF"]').count(),1);
 assert.equal(opens.length,1);
 assert.equal(opens[0].from,undefined);
 assert.equal(opens[0].to,undefined);
 await page.locator('#from').fill('2026-10-27');
 await Promise.all([page.waitForResponse(response=>response.request().postDataJSON()?.action==='OPEN'),page.locator('#apply').click()]);
 assert.equal(opens.at(-1).from,'2026-10-27');
 assert.equal(opens.at(-1).to,'2026-10-28');
 await page.locator('#sheetDraft [name="notes"]').fill('Counted by the morning shift');
 await page.locator('#sheetDraft [name="cf_1000"]').fill('3');
 await page.locator('#actions button[data-change="ADD_OTHER_INCOME"]').click();
 await page.locator('#entry [name="source"]').fill('Afternoon delivery');
 await page.locator('#keepEntry').click();
 await page.locator('#editor').waitFor({state:'hidden'});

 const coworker=await browser.newContext(), coworkerPage=await coworker.newPage();
 await coworkerPage.goto('http://127.0.0.1:'+server.address().port+'/employees/balance-sheet.html');
 await coworkerPage.locator('#sheetDraft [name="cf_1000"]').waitFor();
 assert.equal(await coworkerPage.locator('#sheetDraft [name="cf_1000"]').inputValue(),'3');
 assert.equal(await coworkerPage.locator('#sheetDraft [name="notes"]').inputValue(),'Counted by the morning shift');
 await coworkerPage.locator('#sheetDraft [name="cf_500"]').fill('2');
 await coworkerPage.getByRole('button',{name:'Resume Log Other cash income'}).click();
 assert.equal(await coworkerPage.locator('#entry [name="source"]').inputValue(),'Afternoon delivery');
 await coworkerPage.locator('#cancelEntry').click();
 await coworkerPage.locator('#editor').waitFor({state:'hidden'});
 await coworker.close();
 await page.waitForFunction(()=>document.querySelector('[name="cf_500"]').value==='2');
 assert.equal(await page.locator('#sheetDraft [name="cf_1000"]').inputValue(),'3');
 await page.locator('#actions button[data-change="ADD_EXPENSE"]').click();
 await page.locator('#entry [name="amount"]').fill('12x');await page.waitForTimeout(750);
 assert(events.some(e=>e.eventType==='INPUT'&&e.details.content.values.amount==='12x'),'Incomplete typing must be recorded');
 await page.locator('#entry [name="amount"]').fill('500');await page.locator('#entry [name="category"]').fill('Other');await page.locator('#entry [name="payee"]').fill('Supplies');await page.locator('#saveEntry').click();await page.locator('#editor').waitFor({state:'hidden'});
 assert.equal(mutations,1);assert.equal(sheet.totalExpenses,500);
 await page.locator('#actions button[data-change="ADD_EXPENSE"]').click();await page.locator('#entry [name="amount"]').fill('50');await page.locator('#entry [name="category"]').fill('Other');await page.locator('#entry [name="payee"]').fill('One-time save');dropNextMutation=true;await page.locator('#saveEntry').click();await page.waitForTimeout(700);assert.equal(mutations,2);if(await page.locator('#editor').isVisible())await page.locator('#saveEntry').click();await page.locator('#editor').waitFor({state:'hidden'});assert.equal(mutations,2,'Retry after a lost response must not post money twice');

 await page.locator('#actions button[data-change="ADD_OTHER_INCOME"]').click();await page.locator('#entry [name="source"]').fill('Cancelled source');await page.locator('#cancelEntry').click();await page.locator('#editor').waitFor({state:'hidden'});
 assert(events.some(e=>e.eventType==='CANCEL'&&e.details.content.values.source==='Cancelled source'));assert.equal(mutations,2);
 await page.locator('#sheetDraft [name="notes"]').fill('Keep my note while totals update');sheet.totalIncome=900;revision++;
 await page.waitForTimeout(2600);assert.equal(await page.locator('#sheetDraft [name="notes"]').inputValue(),'Keep my note while totals update');assert.match(await page.locator('#totals').textContent(),/900/);
 await context.setOffline(true);await page.locator('#sheetDraft [name="notes"]').fill('Offline draft');await page.waitForTimeout(800);assert.match(await page.locator('#connection').textContent(),/Disconnected|Unsaved/);
 await context.setOffline(false);await page.waitForTimeout(2600);assert(events.some(e=>e.details.content?.values?.notes==='Offline draft'),'Reconnection must drain queued input');
 await page.locator('[data-tab="saved"]').click();await page.getByRole('button',{name:'Edit latest',exact:true}).click();await page.locator('#addExpenseRow').click();await page.locator('[data-row-kind="expenses"] [data-field="amount"]').fill('77');await page.waitForTimeout(650);await page.locator('[data-row-kind="expenses"] button').click();await page.locator('#cancelEntry').click();await page.locator('#editor').waitFor({state:'hidden'});
 assert(events.some(e=>e.eventType==='REMOVE'&&e.details.content.rows.expenses.length===0),'Removed revision rows must be recorded');
 await page.locator('[data-tab="history"]').click();await page.locator('#timeline .event').first().waitFor();await page.locator('#timeline .event button').first().click();await page.locator('#viewer').waitFor({state:'visible'});assert.match(await page.locator('#viewerContent').textContent(),/Complete snapshot/);await page.locator('#closeViewer').click();
 await page.locator('#timeline input').nth(0).check();await page.locator('#timeline input').nth(1).check();await page.locator('#compare').click();await page.locator('#viewer').waitFor({state:'visible'});await page.locator('#closeViewer').click();
 await page.screenshot({path:new URL('desktop.png',output).pathname.replace(/^\/([A-Za-z]:)/,'$1'),fullPage:true});
 Object.assign(sheet,{balanceBf:50000,totalIncome:185000,totalExpenses:25000,balanceCf:210000,
  expenses:[{label:'Utilities - Guyana Power & Light',amount:10000},{label:'Transport / Delivery - City Taxi',amount:5000},{label:'Inventory / Supplies - Paper Plus',amount:7000},{label:'Cleaning - CleanWorks',amount:3000}]});
 await page.setViewportSize({width:390,height:844});
 await page.getByRole('button',{name:'Current Balance Sheet',exact:true}).click();
 await page.locator('#current').waitFor({state:'visible'});
 assert.equal(await page.locator('#from').inputValue(),defaultFrom);
 assert.equal(await page.locator('#to').inputValue(),defaultTo);
 assert.equal(opens.at(-1).from,undefined);
 assert.equal(opens.at(-1).to,undefined);
 assert.deepEqual(opens.at(-1).cashDrawerSessionIds,[]);
 assert(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth),'Phone page must not overflow horizontally');
 await page.locator('#ledger .line').first().waitFor();
 assert.equal(await page.locator('#ledger .line').count(),4);
 await page.screenshot({path:new URL('mobile-ledger.png',output).pathname.replace(/^\/([A-Za-z]:)/,'$1')});
 await page.locator('#quickEntry').click();
 await page.locator('#entry [name="payee"]').fill('City Taxi');
 await page.locator('#entry [name="amount"]').fill('3500');
 const categories=page.locator('.categoryInput select');
 const categorySource=await readFile(new URL('../services/ExpenseCategories.java',assets),'utf8');
 const expected=[...categorySource.split('List.of(')[1].split(');')[0].matchAll(/"([^"]+)"/g)].map(match=>match[1]);
 assert.deepEqual((await categories.locator('option').allTextContents()).slice(1),expected);
 for(const name of expected){
  await categories.selectOption(name);
  assert.equal(await page.locator('#entry [name="category"]').inputValue(),name);
 }
 await page.locator('#entry [name="category"]').fill('Custom delivery');
 await page.locator('#entry [name="category"]').fill('Transport / Delivery');
 for(const status of ['UNPAID','PAID'])await page.locator('#entry [name="status"]').selectOption(status);
 for(const method of ['CARD','CHEQUE','MMG','BANK','OTHER','CASH'])await page.locator('#entry [name="method"]').selectOption(method);
 await page.screenshot({path:new URL('mobile-entry.png',output).pathname.replace(/^\/([A-Za-z]:)/,'$1')});
 await page.locator('#cancelEntry').click();
 await page.locator('#editor').waitFor({state:'hidden'});
 await page.locator('#sectionPicker').selectOption('drawerChecks');
 assert.equal(await page.locator('#ledger h2').textContent(),'Drawer checks');
 await page.locator('[data-section="income"]').click();
 assert.match(await page.locator('#quickEntry').textContent(),/income/);
 await page.locator('[data-section="payables"]').click();
 assert.match(await page.locator('#quickEntry').textContent(),/payable/);
 await page.locator('[data-section="expenses"]').click();
 await page.screenshot({path:new URL('phone.png',output).pathname.replace(/^\/([A-Za-z]:)/,'$1'),fullPage:true});
 assert.deepEqual(errors,[]);
 await page.locator('#moreTools').click();authenticated=false;await page.locator('#toolItems').getByText('Refresh',{exact:true}).click();await page.locator('#auth').waitFor({state:'visible'});assert(await page.locator('#workspace').isHidden());await context.close();
 authenticated=true;
 // Exercise the Deckers shadow DOM bridge as well as the standalone page.
 const mobile=await browser.newPage({viewport:{width:390,height:844}});
 mobile.on('pageerror',error=>errors.push(error.message));
 await mobile.goto('http://127.0.0.1:'+server.address().port+'/employees/app.css');
 await mobile.setContent('<link rel="stylesheet" href="/app.css"><header class="masthead"><div class="header-inner"><img class="brand" src="/logo.png"><h1 class="workspace-title long-title">Balance Sheet</h1></div></header><main><section id="screenPanel" data-app="BALANCE_SHEET"><div class="screen-heading"><button class="screen-back">Home</button></div><div id="screenHost"></div></section></main><nav class="navigation"></nav>');
 await mobile.addScriptTag({url:'/screens.js'});
 await mobile.evaluate(async()=>{
  const path='/employees/balance-sheet.html';
  const body=new DOMParser().parseFromString(await (await fetch(path)).text(),'text/html').body.innerHTML;
  const api=async(route,payload)=>(await (await fetch('/employees/api/v1/'+route,{method:'POST',headers:{'X-CSRF-Token':'fixture'},body:JSON.stringify(payload)})).json()).data;
  await window.DeckersScreens.mount(document.querySelector('#screenHost'),{app:'BALANCE_SHEET',path,body,bodyAttributes:'',styles:['employee-web/balance-sheet.css'],libraries:[],module:'/mounted.js'},
   {session:()=>api('auth/session',{}),api,error:e=>{throw e;}});
 });
 await mobile.locator('#ledger .line').first().waitFor({timeout:5000});
 assert(await mobile.locator('.navigation').isHidden());
 await mobile.screenshot({path:new URL('deckers-mobile.png',output).pathname.replace(/^\/([A-Za-z]:)/,'$1')});
 await mobile.locator('#quickEntry').click();
 await mobile.locator('.categoryInput select').selectOption('Fuel');
 assert.equal(await mobile.locator('[name="category"]').inputValue(),'Fuel');
 await mobile.locator('[name=amount]').fill('50000');
 await mobile.locator('[name=payee]').fill('Bank payment test');
 await mobile.locator('[name=method]').selectOption('BANK');
 await mobile.locator('[name=status]').selectOption('PAID');
 const dateField=mobile.locator('#entry [name=date]');
 assert.equal(await dateField.inputValue(),defaultTo);
 await dateField.fill('2026-10-29');
 await mobile.locator('#saveEntry').click();
 assert(await mobile.locator('#editor').isVisible());
 assert.equal(mutations,2);
 await dateField.fill(defaultTo);
 await mobile.locator('#saveEntry').click();
 await mobile.locator('#editor').waitFor({state:'hidden'});
 await mobile.locator('#notice').filter({hasText:'#3'}).waitFor({timeout:5000});
 assert.match(await mobile.locator('#ledger').textContent(),/Bank payment test.*50,000/);
 assert.equal(paidEntries.at(-1).paymentMethod,'BANK');
 await mobile.locator('#moreTools').click();
 await mobile.getByText('View paid expense entries',{exact:true}).click();
 await mobile.locator('#viewer').waitFor();
 assert.match(await mobile.locator('#viewerContent').textContent(),/Bank payment test.*50,000.*#3/);
 await mobile.locator('#closeViewer').click();
 await mobile.locator('#quickEntry').click();
 await mobile.locator('[name=amount]').fill('800');
 await mobile.locator('[name=category]').fill('Other');
 await mobile.locator('[name=payee]').fill('Deferred payment');
 await mobile.locator('[name=status]').selectOption('UNPAID');
 await mobile.locator('#saveEntry').click();
 await mobile.locator('#ledger').filter({hasText:'Deferred payment'}).waitFor({timeout:5000});
 assert.equal(await mobile.locator('[data-section=payables]').getAttribute('aria-pressed'),'true');
 for(const [label,value] of [['Pay account payable','expense:34'],['Mark cheque deposited','SALE:12'],['Match drawer sessions',null]]){
  await mobile.locator('#moreTools').click();
  await mobile.locator('#toolItems').getByText(label,{exact:true}).click();
  if(value)await mobile.locator('#entry [name=row]').selectOption(value,{timeout:4000});
  else await mobile.locator('#entry [name=drawer_87]').check();
  await mobile.locator('#cancelEntry').click();
  await mobile.locator('#editor').waitFor({state:'hidden'});
 }
 await mobile.locator('#earlier').click();
 await mobile.waitForFunction(()=>document.querySelector('#screenHost').shadowRoot.querySelector('#from').value==='2026-10-23',{},{timeout:4000});
 await mobile.locator('#later').click();
 await mobile.locator('#period').click();
 assert(await mobile.locator('#dateControls').isVisible());
 await mobile.locator('#period').click();
 await mobile.setViewportSize({width:320,height:640});
 assert(await mobile.evaluate(()=>document.documentElement.scrollWidth<=innerWidth));
 await mobile.close();
 assert.deepEqual(errors,[]);
 historyAllowed=false;const limited=await browser.newContext(),limitedPage=await limited.newPage();await limitedPage.goto('http://127.0.0.1:'+server.address().port+'/employees/balance-sheet.html');await limitedPage.locator('#workspace').waitFor({state:'visible'});assert(await limitedPage.locator('#historyTab').isHidden());await limited.close();
 authenticated=false;const fresh=await browser.newContext(),activationPage=await fresh.newPage();await activationPage.goto('http://127.0.0.1:'+server.address().port+'/employees/balance-sheet.html');await activationPage.locator('#auth').waitFor({state:'visible'});await activationPage.locator('#activation summary').click();await activationPage.locator('#activationLink').fill('https://evil.example/#activate=fixture-activation-token-1234567890');await activationPage.locator('#activateBrowser button').click();assert.equal(activations,0);await activationPage.locator('#activationLink').fill('https://timeclock.deckers.gy/employees/#activate=fixture-activation-token-1234567890');await activationPage.locator('#activateBrowser button').click();await activationPage.waitForFunction(()=>document.getElementById('notice').textContent.includes('Browser activated'));assert.equal(activations,1);assert.equal(await activationPage.locator('#activationLink').inputValue(),'');assert.match(activationPage.url(),/127.0.0.1/);await fresh.close();
console.log('Balance sheet browser checks passed: typing, posting, cancellation, reconnect, live updates, row removal, snapshots, comparison, phone layout.');
}finally{await browser.close();await new Promise(resolve=>server.close(resolve));}
