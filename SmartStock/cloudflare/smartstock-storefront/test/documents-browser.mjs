// Local, synthetic browser exercise. No request leaves this process.
import {createRequire} from 'node:module';
import {mkdir} from 'node:fs/promises';
import path from 'node:path';
import assert from 'node:assert/strict';
import worker from '../src/index.js';
import {customerUpload} from '../src/document-routes.js';
import {fixture} from './document-fixture.mjs';
const require=createRequire(import.meta.url);
const {chromium}=require(process.env.CODEX_NODE_MODULES?path.join(process.env.CODEX_NODE_MODULES,'playwright'):'playwright');
const output=path.resolve(import.meta.dirname,'../../../../output/document-qa');
await mkdir(output,{recursive:true});
const browser=await chromium.launch({executablePath:process.env.STOREFRONT_BROWSER||undefined,headless:true});
try{
  for(const guest of [true,false]){
    const {env,qr,internal}=fixture();
    const page=await browser.newPage({viewport:guest?{width:390,height:844}:{width:1380,height:950},isMobile:guest,hasTouch:guest});
    const errors=[];
    page.on('pageerror',e=>errors.push(e.message));
    page.setDefaultTimeout(7000);
    const identityKey='1'.repeat(64);
    await env.STORES.get('customer-identities').obj.state.storage.put('identity:'+identityKey,{revision:1});
    const session={identityKey,identityRevision:1,id:crypto.randomUUID(),name:'Kiran Singh',expires:Date.now()/1000+3600};
    const pass=guest?await qr(2):(await (await customerUpload(env,session,false)).json()).pass;
    let interrupt=!guest;
    await page.route('**/*',async route=>{
      const r=route.request(),url=new URL(r.url());
      if(url.hostname!=='upload.deckers.gy')return route.abort();
      if(interrupt&&url.pathname==='/submit')return route.fulfill({status:503,json:{message:'Simulated interruption'}});
      const request=new Request(r.url(),{method:r.method(),headers:await r.allHeaders(),body:r.postDataBuffer()||undefined});
      const response=await worker.fetch(request,env);
      await route.fulfill({status:response.status,headers:Object.fromEntries(response.headers),body:Buffer.from(await response.arrayBuffer())});
    });
    await page.goto('https://upload.deckers.gy/#pass='+pass);
    await page.locator('#workspace').waitFor({state:'visible'});
    assert.equal(await page.getByRole('radio').count(),guest?1:2);
    await page.getByRole('radio').first().check();
    if(guest)await page.locator('#name').fill('Guest Example');
    const files=[{name:'banner.png',mimeType:'image/png',buffer:Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVQIW2P4b+jwHwAGPgLBc4gz/wAAAABJRU5ErkJggg==','base64')},
      {name:'invitation.pdf',mimeType:'application/pdf',buffer:Buffer.from('%PDF-1.7 synthetic')}];
    await page.locator('#pick').setInputFiles(files);
    await page.locator('#notes').fill('Please print two copies on A4.');
    assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth),true);
    await page.screenshot({path:path.join(output,guest?'guest.png':'customer.png'),fullPage:true});
    await page.locator('#submit').click();
    if(interrupt){
      await page.getByText('Simulated interruption').waitFor();
      interrupt=false;
      await page.reload();
      await page.locator('#resume').waitFor();
      await page.locator('#pick').setInputFiles(files);
      await page.locator('#submit').click();
    }
    await page.locator('#success').waitFor();
    assert.equal(await page.locator('#receipt dd').nth(1).textContent(),'2');
    const id=await page.locator('#reference').textContent();
    const manifest=await (await internal(guest?2:1,{action:'manifest',id})).json();
    assert.equal(manifest.notes,'Please print two copies on A4.');
    assert.deepEqual(errors,[]);
    await page.screenshot({path:path.join(output,guest?'mobile-receipt.png':'desktop-receipt.png'),fullPage:true});
    await page.close();
  }
  console.log('Customer and guest flows passed. Screenshots in '+output);
}finally{await browser.close();}
