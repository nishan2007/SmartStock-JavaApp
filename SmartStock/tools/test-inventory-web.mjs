// Synthetic browser acceptance. Never connects to a configured store.
import {createServer} from 'node:http';
import {readFile,mkdir} from 'node:fs/promises';
import {createRequire} from 'node:module';
import assert from 'node:assert/strict';
const require=createRequire(import.meta.url),{chromium}=require('playwright');
const assets=new URL('../src/mobile-web/',import.meta.url),output=new URL('../target/inventory-web-ui/',import.meta.url);
let authorized=true,permissions=['VIEW_INVENTORY'],requests=[];
const items=[
 {kind:'product',id:1,photoCount:2,brand:'Cotton & Co',extra_barcodes:'000023',sales_shelf:'A-3',name:'Classic cotton shirt',sku:'SH-001',barcode:'0012345678905',size:'M',color:'Purple',description:'Soft cotton shirt',price:2500,quantity:12,reorder:3,product_type:'INVENTORY',pricing_type:'FIXED'},
 {kind:'custom',id:2,name:'Custom printed mug',sku:'MUG-01',barcode:'0099',description:'Made for your design',price:1800,quantity:2,reorder:4,product_type:'INVENTORY',pricing_type:'FIXED'},
 {kind:'variant',id:3,name:'Custom polo · Navy',sku:'POLO-N',barcode:'0007',price:0,quantity:0,reorder:0,product_type:'INVENTORY',pricing_type:'VARIABLE'},
 {kind:'custom',id:4,name:'Logo design',sku:'DESIGN',price:0,quantity:0,reorder:0,product_type:'SERVICE',pricing_type:'VARIABLE'}
];
const server=createServer(async(req,res)=>{try{
 const path=new URL(req.url,'http://localhost').pathname;res.setHeader('Cache-Control','no-store');
 if(path==='/workspace'){res.setHeader('Content-Type','text/html');return res.end('<main id="host"></main>')}
 if(path==='/module.js'){
  res.setHeader('Content-Type','application/javascript');
  return res.end('export function mount({window,document,navigator,location,history,fetch}){\n'+await readFile(new URL('inventory.js',assets),'utf8')+'\n}');
 }
 if(path.includes('/api/v1/')){
  let text='';for await(const chunk of req)text+=chunk;const b=JSON.parse(text||'{}'),route=path.split('/api/v1/')[1];
  res.setHeader('Content-Type','application/json');const send=data=>res.end(JSON.stringify({ok:true,data}));
  if(route==='auth/login'){authorized=true;return send({})}
  if(route==='auth/logout'){authorized=false;return send({})}
  if(!authorized){res.statusCode=401;return res.end(JSON.stringify({ok:false,error:{message:'Sign in again.'}}))}
  if(route==='auth/session')return send({csrfToken:'test-csrf',permissions});
  assert.equal(req.headers['x-csrf-token'],'test-csrf');if(b.photoId){
   assert.equal(b.photoId,1);assert.equal(b.kind,'product');
   const bytes=await readFile(new URL('inventory-icon-192.png',assets));
   return send({photo:'data:image/png;base64,'+bytes.toString('base64')});
  }
  requests.push(b);
  const matches=items.filter(i=>(!b.query||[i.name,i.sku,i.barcode].some(v=>v?.toLowerCase().includes(b.query.toLowerCase())))&&(!b.kind||(b.kind==='product'?i.kind==='product':i.kind!=='product'))&&(!b.stock||(i.product_type==='INVENTORY'&&(b.stock==='out'?i.quantity<=0:b.stock==='low'?i.quantity>0&&i.quantity<=i.reorder:i.quantity>0))));
  return send({items:b.offset?matches.slice(2):matches.slice(0,2),hasMore:!b.offset&&matches.length>2,nextOffset:b.offset?matches.length:2,locationId:1,branding:{name:'DECKERS',motto:'Your ideas, made real',address:'Georgetown, Guyana'}});
 }
 if(path==='/employees/health'){res.setHeader('Content-Type','application/json');return res.end(JSON.stringify({ok:true}));}
 if(path==='/employees/branding'){res.setHeader('Content-Type','application/json');return res.end(JSON.stringify({ok:true,data:{name:'DECKERS'}}));}
 const file=path.split('/').pop();if(!/^(inventory\.(html|js|css|webmanifest)|inventory-icon(-\d+\.png|\.svg)|orders-barcode\.js)$/.test(file)){res.statusCode=404;return res.end()}
 res.setHeader('Content-Type',file.endsWith('.js')?'application/javascript':file.endsWith('.css')?'text/css':file.endsWith('.png')?'image/png':file.endsWith('.svg')?'image/svg+xml':'text/html');res.end(await readFile(new URL(file,assets)));
 }catch(e){res.statusCode=500;res.end(String(e));}});
await new Promise(resolve=>server.listen(0,'127.0.0.1',resolve));await mkdir(output,{recursive:true});
const browser=await chromium.launch({headless:true,...(process.env.SMARTSTOCK_TEST_BROWSER_CHANNEL?{channel:process.env.SMARTSTOCK_TEST_BROWSER_CHANNEL}:{})});
try{
 const page=await browser.newPage({viewport:{width:390,height:844}}),errors=[];page.on('pageerror',e=>errors.push(e.message));
 await page.goto('http://127.0.0.1:'+server.address().port+'/employees/inventory.html');await page.locator('.item').first().waitFor();
 assert.equal(await page.locator('#company').textContent(),'DECKERS');assert.equal(await page.locator('.item').count(),2);
 await page.locator('.thumb img').waitFor();
 await page.locator('.item').nth(1).click();assert.match(await page.locator('.gallery').textContent(),/No photo/);
 await page.locator('#closeDetail').click();
 await page.locator('#more').click();await page.waitForFunction(()=>document.querySelectorAll('.item').length===4);assert.match(await page.locator('#results').textContent(),/Not tracked/);
 await page.locator('#query').fill('0012345678905');await page.waitForFunction(()=>document.querySelectorAll('.item').length===1);assert.equal(requests.at(-1).query,'0012345678905');
 await page.locator('.item').click();await page.locator('#detail').waitFor({state:'visible'});assert.match(await page.locator('#detailBody').textContent(),/0012345678905/);
 for(const value of ['Cotton & Co','000023','A-3'])assert((await page.locator('#detailBody').textContent()).includes(value));
 await page.getByText('Next',{exact:true}).click();
 await page.locator('.gallery a').waitFor();
 assert.match(await page.locator('.gallery').textContent(),/2 \/ 2/);
 assert(await page.locator('#detail').evaluate(d=>d.scrollWidth<=d.clientWidth));
 const download=page.waitForEvent('download');await page.locator('.gallery a').click();
 assert.equal((await download).suggestedFilename(),'SH-001-2.png');
 await page.evaluate(()=>Object.defineProperty(navigator,'clipboard',{value:{write:async ([entry])=>{
  const blob=await entry.getType('image/png');if(!blob.size)throw new Error('Empty photo');
 }}}));
 await page.getByText('Copy photo',{exact:true}).click();await page.getByText('Photo copied.').waitFor();
 await page.locator('#closeDetail').click();
 await page.locator('.gallery').waitFor({state:'detached'});
 await page.locator('#query').fill('');await page.locator('[data-kind="custom"]').click();await page.locator('#stock').selectOption('low');await page.waitForFunction(()=>document.querySelectorAll('.item').length===1);assert.match(await page.locator('#results').textContent(),/Custom printed mug/);
 await page.locator('#query').fill('<script>');await page.locator('#searchForm').evaluate(f=>f.requestSubmit());await page.locator('.empty').waitFor();assert.equal(await page.locator('#results script').count(),0);
 await page.locator('#query').fill('');await page.locator('#stock').selectOption('');await page.locator('[data-kind=""]').click();await page.locator('.item').first().waitFor();
 assert(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth),'Phone layout overflow');
 await page.screenshot({path:new URL('phone.png',output).pathname.replace(/^\/([A-Za-z]:)/,'$1'),fullPage:true});
 await page.setViewportSize({width:1280,height:900});await page.screenshot({path:new URL('desktop.png',output).pathname.replace(/^\/([A-Za-z]:)/,'$1'),fullPage:true});
 await page.locator('#scan').click();await page.locator('#scanner').waitFor({state:'visible'});await page.locator('#closeScan').click();assert(await page.locator('#scanner').isHidden());
 authorized=false;await page.locator('#refresh').click();await page.locator('#auth').waitFor({state:'visible'});assert.equal(await page.locator('.item').count(),0);
 authorized=true;permissions=['ACCESS_EMPLOYEE_WEB'];await page.reload();await page.waitForFunction(()=>document.getElementById('notice').textContent.includes('View Inventory'));assert(await page.locator('#workspace').isHidden());
 // Mount the same inventory controller through the Deckers shadow DOM and session bridge.
 permissions=['VIEW_INVENTORY'];
 await page.goto('http://127.0.0.1:'+server.address().port+'/workspace');
 await page.addScriptTag({content:await readFile(new URL('../src/shared-mobile/screens.js',import.meta.url),'utf8')});
 await page.evaluate(async html=>{
  const body=new DOMParser().parseFromString(html,'text/html').body.innerHTML;
  window.dispose=await window.DeckersScreens.mount(document.querySelector('#host'),{
   app:'INVENTORY',body,bodyAttributes:'',path:'/employees/inventory.html',
   styles:['mobile-web/inventory.css'],libraries:[],module:'/module.js'
  },{
   session:async()=>({permissions:['VIEW_INVENTORY'],csrfToken:'test-csrf'}),
   api:async(route,payload)=>(await (await fetch('/employees/api/v1/'+route,{
    method:'POST',headers:{'X-CSRF-Token':'test-csrf'},body:JSON.stringify(payload)
   })).json()).data,
   error:error=>{throw error}
  });
 },await readFile(new URL('inventory.html',assets),'utf8'));
 await page.locator('.thumb img').click();
 await page.locator('.gallery a').waitFor();
 await page.evaluate(()=>window.dispose());
 assert.equal(await page.locator('.gallery').count(),0);
 assert.deepEqual(errors,[]);console.log('Inventory browser checks passed: combined list, pagination, typed/barcode search, custom/stock filters, gallery, copy/save, workspace, details, escaping, phone/desktop layout, scanner close, session expiry, permission denial.');
}finally{await browser.close();await new Promise(resolve=>server.close(resolve));}
