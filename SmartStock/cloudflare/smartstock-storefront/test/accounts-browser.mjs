// Packaged website + gateway + a synthetic store pair. All origin fetches are intercepted in process.
import assert from 'node:assert/strict';
import {createRequire} from 'node:module';
import {mkdir,readFile} from 'node:fs/promises';
import path from 'node:path';
import worker from '../src/index.js';
import {fixture} from './document-fixture.mjs';
import {instanceId} from './origin-fixture.mjs';
const require=createRequire(import.meta.url);
const {chromium}=require(process.env.CODEX_NODE_MODULES?path.join(process.env.CODEX_NODE_MODULES,'playwright'):'playwright');
const output=process.env.STOREFRONT_TEST_OUTPUT||path.resolve(import.meta.dirname,'../../../../output/document-qa');
const bundle=path.resolve(import.meta.dirname,'../../../src/storefront-web');
await mkdir(output,{recursive:true});
const browser=await chromium.launch({executablePath:process.env.STOREFRONT_BROWSER||undefined,headless:true});
const originalFetch=globalThis.fetch;
try{
  for(const mobile of [false,true]){
    const {env}=fixture(),identityKey='2'.repeat(64);
    const page=await browser.newPage({viewport:mobile?{width:390,height:844}:{width:1400,height:960},isMobile:mobile,hasTouch:mobile});
    const errors=[];page.on('pageerror',e=>errors.push(e.message));page.setDefaultTimeout(7000);
    await env.STORES.get('customer-identities').obj.state.storage.put('identity:'+identityKey,{revision:1});
    const session={identityKey,identityRevision:1,id:crypto.randomUUID(),name:'Anita Singh',email:'anita@example.test',
      phone:'+5926000000',csrf:'demo-only',issuedAt:Date.now(),expires:Math.floor(Date.now()/1000)+3600};
    globalThis.fetch=async (url,options)=>{
      const u=new URL(url),id=Number(/^store-(\d+)\.example\.invalid$/.exec(u.hostname)?.[1]);
      if(!id)throw Error('No external requests');
      const route=u.pathname.split('/v1/')[1];
      const store={id,name:id===1?'Skeldon':'Rose Hall',address:'Berbice',timezone:'America/Guyana'};
      const capturedAt=new Date().toISOString();
      if(u.pathname==='/shop/health')return Response.json({ok:true,locationId:id,instanceId:instanceId(id),version:1,customerAuthVersion:2,customerDashboard:true,snapshots:{}});
      if(route==='catalog')return Response.json({locationId:id,capturedAt,branding:{name:'Deckers'},store,products:[],settings:{enabled:true,currency:'GYD',pickup_hours:48}});
      if(route==='auth/login')return Response.json(session,{headers:{'Set-Cookie':'__Host-deckers=synthetic; Path=/; Secure; HttpOnly; SameSite=Lax'}});
      if(!options.headers.get('Cookie')?.includes('__Host-deckers=synthetic'))return Response.json({message:'Sign in.'},{status:401});
      if(route==='auth/session')return Response.json(session);
      if(route==='auth/profile'||route==='auth/profile-confirm'||route==='auth/password'||route==='auth/logout'){
        assert.equal(options.headers.get('X-CSRF-Token'),session.csrf);
        const data=JSON.parse(options.body);
        if(route==='auth/profile')assert.equal(data.displayName,'Anita D');
        if(route==='auth/profile-confirm'){assert.equal(data.code,'395432');session.displayName='Anita D';}
        if(route==='auth/password'){
          assert.ok(data.password.length>=12);
          session.csrf='demo-renewed';session.issuedAt=Date.now();
          return Response.json(session);
        }
        return Response.json({ok:true});
      }
      if(route==='account'){
        assert.equal(JSON.parse(options.body).storeId,id);
        assert.equal(options.headers.get('X-CSRF-Token'),session.csrf);
        const older=JSON.parse(options.body).beforeReceipt;
        if(older){assert.equal(id,1);assert.equal(older,1);}
        return Response.json({dashboardVersion:1,customer:session,capturedAt,orders:[],stores:[{...store,locationId:id,currency:'GYD',balance:0,capturedAt,beforeReceipt:!older&&id===1?1:undefined}],
          rewards:{points:325,pendingPoints:12,value:325,reservedPoints:0,history:[{kind:'EARNED',at:capturedAt,points:25}]},
          receipts:[{id:older?21:id,locationId:id,storeName:store.name,number:older?'HISTORY-21':'RCPT-'+id,date:capturedAt,total:1500,status:'Paid',method:'Cash',lines:[{name:'Notebook',quantity:1,price:1500}]}]});
      }
      throw Error('Unexpected request '+route);
    };
    await page.route('**/*',async route=>{
      const r=route.request(),url=new URL(r.url());
      if(!['www.deckers.gy','upload.deckers.gy'].includes(url.hostname))return route.abort();
      if(url.hostname==='www.deckers.gy'&&!url.pathname.startsWith('/shop/api/v1/')){
        const name=url.pathname==='/shop/'?'index.html':url.pathname.slice('/shop/'.length);
        if(!/^(index\.html|assets\/[\w.-]+\.(js|css|jpg)|fonts\/[\w.-]+\.ttf)$/.test(name))return route.abort();
        const type={'.js':'text/javascript','.css':'text/css','.jpg':'image/jpeg','.ttf':'font/ttf','.html':'text/html'}[path.extname(name)];
        await route.fulfill({contentType:type,body:await readFile(path.join(bundle,name))});return;
      }
      const request=new Request(r.url(),{method:r.method(),headers:await r.allHeaders(),body:r.postDataBuffer()||undefined});
      const result=await worker.fetch(request,env);
      await route.fulfill({status:result.status,headers:Object.fromEntries(result.headers),body:Buffer.from(await result.arrayBuffer())});
    });
    try{
      if(mobile){
        await page.goto('https://upload.deckers.gy/');
        await page.getByRole('link',{name:'Sign in to Deckers'}).click();
      }else await page.goto('https://www.deckers.gy/shop/#login');
      await page.getByLabel('Email address').fill(session.email);
      await page.locator('input[type=password]').fill('test passphrase');
      await page.locator('form.auth-card button[type=submit],form.auth-card button.primary').first().click();
      if(mobile){
        await page.locator('#workspace').waitFor({state:'visible'});
        await page.goto('https://www.deckers.gy/shop/#account');
      }
      await page.getByText('325 points',{exact:true}).waitFor();
      assert.equal(await page.getByRole('button',{name:/^Shopping bag,/}).count(),0);
      assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth),true);
      await page.screenshot({path:path.join(output,mobile?'account-mobile.png':'account.png'),fullPage:true});
      const nav=page.getByRole('navigation',{name:'Account sections'});
      await nav.getByText('Purchases').click();
      await page.getByText('RCPT-1').click();await page.locator('details[open]').getByText('Notebook',{exact:false}).waitFor();
      await page.getByText('RCPT-2').waitFor();
      const more=page.getByRole('button',{name:'Load older receipts from Skeldon'});
      await more.click();await page.getByText('HISTORY-21').waitFor();
      assert.equal(await more.count(),0);await page.getByText('RCPT-2').waitFor();
      await nav.getByText('Rewards').click();await page.getByText('Points history').waitFor();
      await nav.getByText('Account',{exact:true}).click();await page.getByLabel('Preferred name').waitFor();
      await page.getByLabel('Preferred name').fill('Anita D');
      await page.getByLabel('Current password').fill('test passphrase');
      await page.getByRole('button',{name:'Send verification code'}).click();
      await page.getByLabel('Verification code').fill('395432');
      await page.getByRole('button',{name:'Confirm changes'}).click();
      await page.getByText('Your contact preferences have been saved.').waitFor();
      await page.getByRole('button',{name:'Change password'}).click();
      await page.getByLabel('Current password').fill('test passphrase');
      await page.getByLabel('New password').fill('new test passphrase');
      await page.getByRole('button',{name:'Update password'}).click();
      await page.getByText('Password changed.',{exact:false}).waitFor();
      await nav.getByText('Uploads').click();await page.getByText('No uploads yet.').waitFor();
      await page.getByRole('button',{name:'Upload documents'}).click();
      await page.locator('#workspace').waitFor({state:'visible'});
      assert.equal(await page.getByRole('radio').count(),2);
      await page.getByRole('radio').last().check();
      await page.locator('#pick').setInputFiles({name:'Letter-private.txt',mimeType:'text/plain',buffer:Buffer.from('Letter')});
      await page.locator('#notes').fill('A private note.');
      await page.locator('#submit').click();await page.locator('#success').waitFor();
      const reference=await page.locator('#reference').textContent();
      await page.getByRole('link',{name:'Return to my account'}).click();
      await nav.getByText('Uploads').click();
      await page.getByText(reference,{exact:false}).waitFor();
      await page.getByText('Expires',{exact:false}).waitFor();
      assert.doesNotMatch(await page.locator('body').innerText(),/Letter-private|A private note|In progress|Archived/);
      assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth),true);
      await page.goto('https://www.deckers.gy/shop/?upload=1#login');
      await page.locator('#workspace').waitFor({state:'visible'});
      assert.deepEqual(errors,[]);
    }catch(e){
      console.error(errors,(await page.locator('body').innerText()).slice(0,650));throw e;
    }finally{await page.close();}
  }
  console.log('Packaged accounts, settings, receipt paging, rewards, upload handoff and private receipt history passed.');
}finally{globalThis.fetch=originalFetch;await browser.close();}
