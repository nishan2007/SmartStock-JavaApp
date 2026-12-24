// Run with Playwright and Chrome. All requests are intercepted, including saves.
const {test}=require('node:test');
const assert=require('node:assert/strict');
const path=require('node:path');
const {chromium,webkit,devices}=require('playwright');
const iphone=process.env.SMARTSTOCK_TEST_WEBKIT==='1';

test('record spoil shows validation, respects cancellation and retries the same report when storage is full',async t=>{
 const browser=await (iphone?webkit.launch():chromium.launch({channel:'chrome'}));
 t.after(()=>browser.close());
 const page=await browser.newPage({viewport:{width:390,height:760}});
 page.setDefaultTimeout(5000);
 const order={number:'TEST',orderId:12,status:'OPEN',customer:'Demo'};
 const requests=[],errors=[];
 page.on('pageerror',error=>errors.push(error.message));
 await page.addInitScript(()=>{
  const original=Storage.prototype.setItem;
  Storage.prototype.setItem=function(key,value){
   if(key==='smartstockPendingSpoil')throw new DOMException('Full','QuotaExceededError');
   return original.call(this,key,value);
  };
 });
 await page.route('**/*',route=>{
  const request=route.request(),url=new URL(request.url());
  if(url.protocol==='blob:')return route.continue();
  if(url.pathname==='/api/v1/spoils/submit'){
   requests.push({body:request.postDataJSON(),key:request.headers()['idempotency-key']});
   if(requests.length===1)return route.fulfill({status:503,json:{ok:false,error:{message:'Store unavailable'}}});
   return route.fulfill({json:{ok:true,data:{shortage:false}}});
  }
  if(url.pathname.startsWith('/api/v1/')){
   const data={permissions:['RECORD_CUSTOM_ORDER_SPOILS'],orders:[order],order,reports:[],
    lines:[{lineId:7,item:'Shirt',production:'IN_PROGRESS',eligible:true,productType:'INVENTORY',stock:3}]};
   return route.fulfill({json:{ok:true,data}});
  }
  if(url.pathname==='/mobile-management/reconnect.js')return route.fulfill({body:''});
  const file=url.pathname.slice(1)||'index.html';
  if(!['index.html','app.css','app.js','boot.js','spoils.js'].includes(file))return route.abort();
  return route.fulfill({path:path.resolve(__dirname,'../../src/mobile-web',file)});
 });
 await page.goto('https://test.invalid/?spoils=1');
 await page.click('#spoilOrders button');
 await page.fill('#spoilReason','Smudged print');
 await page.click('#spoilSubmit');
 const status=page.locator('#spoilStatus');
 assert.match(await status.innerText(),/choose a spoil photo/);
 assert.ok(await status.evaluate(node=>node.getBoundingClientRect().top>=0&&node.getBoundingClientRect().bottom<=innerHeight));
 await page.setInputFiles('#spoilPhotos',{name:'photo.png',mimeType:'image/png',buffer:await page.screenshot()});
 await page.waitForSelector('#spoilPreviews img');
 await page.click('#spoilSubmit');
 await page.getByRole('button',{name:'Cancel',exact:true}).click();
 assert.equal(requests.length,0);
 await page.click('#spoilSubmit');
 await page.click('#spoilConfirm');
 await page.waitForSelector('#spoilStatus:has-text("Store unavailable")');
 assert.equal(await page.isDisabled('#spoilReason'),true);
 await page.click('#spoilSubmit');
 await page.waitForSelector('#spoilStatus:has-text("Spoil recorded")');
 assert.equal(requests.length,2);
 assert.deepEqual(requests[0],requests[1]);
 const {body,key}=requests[0];
 assert.ok(key);
 assert.equal(key,body.reportId);
 assert.equal(body.orderId,12);
 assert.equal(body.lineId,7);
 assert.equal(body.reason,'Smudged print');
 assert.equal(body.photos.length,1);
 assert.equal(await page.inputValue('#spoilReason'),'');
 assert.equal(await page.locator('#spoilPreviews img').count(),0);
 assert.deepEqual(errors,[]);
});

test('Deckers workspace releases the form after camera and gallery photo processing',async t=>{
 const fs=require('node:fs');
 const source=file=>fs.readFileSync(path.resolve(__dirname,'../../src',file),'utf8');
 const browser=await (iphone?webkit.launch():chromium.launch({channel:'chrome'}));
 t.after(()=>browser.close());
 const page=await browser.newPage(iphone?devices['iPhone 13']:{viewport:{width:390,height:760},hasTouch:true,isMobile:true});
 page.setDefaultTimeout(5000);
 const errors=[];
 page.on('pageerror',error=>errors.push(error.message));
 const moduleSource='export function mount({document,window,location,history,fetch,navigator}){\n'+
  ['boot.js','app.js','spoils.js'].map(file=>source('mobile-web/'+file)).join('\n;\n')+'\n}';
 const assets={
  '/':'<meta name="viewport" content="width=device-width,initial-scale=1"><div id="host"></div><script src="screens.js"></script>',
  '/screens.js':source('shared-mobile/screens.js'),
  '/screen-modules/CUSTOM_ORDER_SPOILS.js':moduleSource,
  '/screen-assets/mobile-web/app.css':source('mobile-web/app.css')
 };
 await page.route('**/*',route=>{
  if(route.request().url().startsWith('blob:'))return route.continue();
  const file=new URL(route.request().url()).pathname;
  if(!Object.hasOwn(assets,file))return route.abort();
  return route.fulfill({body:assets[file],contentType:file==='/'?'text/html':file.endsWith('.js')?'application/javascript':'text/css'});
 });
 await page.goto('https://test.invalid/');
 const body=source('mobile-web/index.html').match(/<body[^>]*>([\s\S]+)<\/body>/i)[1].replace(/<script\b[^>]*>[\s\S]*?<\/script>/gi,'');
 await page.evaluate(async body=>{
  const order={orderId:12,number:'TEST',customer:'Demo',status:'DELIVERED'};
  window.saved=[];
  await window.DeckersScreens.mount(document.querySelector('#host'),{
   app:'CUSTOM_ORDER_SPOILS',body,bodyAttributes:'',path:'/?spoils=1',styles:['mobile-web/app.css'],
   libraries:[],module:'screen-modules/CUSTOM_ORDER_SPOILS.js'
  },{
   session:async()=>({permissions:['RECORD_CUSTOM_ORDER_SPOILS']}),
   api:async(route,payload,key)=>{
    if(route==='mobile/spoils/submit')window.saved.push([payload.photos.length,key===payload.reportId]);
    return {orders:[order],order,lines:[{lineId:7,item:'Shirt',eligible:true,delivery:'DELIVERED',productType:'INVENTORY'},{lineId:8,item:'Cap',eligible:false,delivery:'DELIVERED',returned:'FULL'}],reports:[]};
   }
  });
 },body);
 await page.tap('#spoilOrders button');
 await page.selectOption('#spoilLine','8');
 assert.equal(await page.isDisabled('#spoilSubmit'),true);
 assert.match(await page.innerText('#spoilSubmit'),/fully returned/);
 await page.selectOption('#spoilLine','7');
 for(const input of ['#spoilCamera','#spoilPhotos']){
  await page.setInputFiles(input,{name:'photo.png',mimeType:'image/png',buffer:await page.screenshot()});
  await page.waitForSelector('#spoilPreviews img');
  assert.equal(await page.isEnabled('#spoilSubmit'),true);
  assert.equal(await page.inputValue(input),'');
  await page.tap('#spoilSubmit');
  assert.match(await page.innerText('#spoilStatus'),/Enter the spoil reason/);
  await page.fill('#spoilReason','Smudged print');
  await page.tap('#spoilSubmit');
  assert.equal(await page.isVisible('#spoilConfirmation'),true);
  assert.match(await page.innerText('#spoilConfirmation'),/One replacement will be deducted.*stay delivered.*No refund/);
  await page.tap('#spoilConfirm');
  await page.waitForSelector('#spoilStatus:has-text("Spoil recorded")');
 }
 assert.deepEqual(await page.evaluate(()=>window.saved),[[1,true],[1,true]]);
 assert.deepEqual(errors,[]);
});
