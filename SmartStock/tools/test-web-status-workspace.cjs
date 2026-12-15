// Offline fixture for the real Deckers screen host. Requires Playwright and Chrome.
const {chromium}=require('playwright');
const assert=require('node:assert/strict'), fs=require('node:fs'), path=require('node:path');
const read=name=>fs.readFileSync(path.join(__dirname,'../src',name),'utf8');
const packet={app:'WEB_STATUS',path:'/employees/web-status.html',bodyAttributes:'',
  body:read('employee-web/web-status.html').split('<body>')[1].split('</body>')[0],
  styles:['employee-web/web-status.css'],libraries:[],module:'web-status.js'};
(async()=>{
  const browser=await chromium.launch({channel:'chrome',headless:true});
  try {
    const page=await browser.newPage({viewport:{width:390,height:844}});
    const errors=[];
    page.on('pageerror',e=>errors.push(e.message));
    page.setDefaultTimeout(4000);
    await page.route('**/*',route=>{
      const file=new URL(route.request().url()).pathname.split('/').pop();
      if(!file)return route.fulfill({contentType:'text/html',body:'<link rel="stylesheet" href="app.css"><main><div id="screenHost"></div></main>'});
      if(file==='web-status.js')return route.fulfill({contentType:'text/javascript',body:'export function mount({document,window,fetch,setInterval}){'+read('employee-web/web-status.js')+'\n}'});
      if(file==='app.css'||file==='web-status.css')return route.fulfill({contentType:'text/css',body:read((file==='app.css'?'shared-mobile/':'employee-web/')+file)});
      return route.abort();
    });
    await page.goto('http://localhost/');
    await page.addScriptTag({content:read('shared-mobile/screens.js')});
    await page.evaluate(async packet=>{
      window.calls=[];
      window.dispose=await window.DeckersScreens.mount(document.getElementById('screenHost'),packet,{
        error:()=>{},api:async route=>{
          window.calls.push(route);
          if(window.offline)throw Error('Store unreachable');
          return {store:2,role:'PRIMARY',checkedAt:Date.now(),usage:{uptimeMs:123456789,cpuPercent:2.1,threads:45,heapUsed:184549376},
            services:[
              {id:'employee',group:'Deckers Web App',name:'Employee workspace',running:true,note:'Port 8450',metrics:{available:true,requests:10,responseBytes:1050,errors:1,lastErrorCode:503,lastErrorAt:Date.now()}},
              {id:'scheduler',group:'Deckers Web App',name:'Scheduler web app',running:true},
              {id:'mobile',group:'Deckers Web App',name:'Mobile web tools',running:true},
              {id:'managedStaff',group:'Deckers Web App',name:'Staff web connection',running:true},
              {id:'managedNetworkTunnel',group:'Deckers Web App',name:'SmartStock connector',running:false,error:'Connector task missing. Check automatic network setup.'},
              {id:'website',group:'Customer Website',name:'Storefront',running:true},
              {id:'managedStorefrontTunnel',group:'Customer Website',name:'Managed storefront connector',running:true},
              {id:'pics',group:'PICS Web App',name:'PICS upload page',running:false,error:'The public address did not return the PICS upload page.'},
              {id:'picsUploads',group:'PICS Web App',name:'Photo uploads',running:true},
              {id:'lan',group:'Store Infrastructure',name:'Register & SmartStudio API',running:true}
            ]};
        }
      });
    },packet);
    await page.getByText('Issues (3)').waitFor();
    assert.deepEqual(await page.locator('h2').allTextContents(),['Deckers Web App','Customer Website','PICS Web App','Store Infrastructure']);
    await page.getByText(/Last HTTP 503/).waitFor();
    await page.getByText('Employee workspace').click();
    await page.getByText('Port 8450').waitFor();
    for(const width of [320,390,768]){
      await page.setViewportSize({width,height:844});
      assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth>innerWidth),false);
      if(process.env.WEB_STATUS_PREVIEW)await page.screenshot({path:path.join(process.env.WEB_STATUS_PREVIEW,'status-'+width+'.png'),fullPage:true});
    }
    await page.getByText('Issues (3)').click();
    assert.equal(await page.locator('article').count(),3);
    assert.deepEqual(await page.locator('h2').allTextContents(),['Deckers Web App','PICS Web App']);
    assert.equal(await page.locator('[data-service="picsUploads"]').count(),0);
    await page.getByText(/did not return the PICS/).waitFor();
    await page.evaluate(()=>window.offline=true);
    await page.getByText('Refresh',{exact:true}).click();
    await page.getByText(/Store unreachable/).waitFor();
    assert.equal(await page.locator('#snapshot').isVisible(),false);
    await page.evaluate(()=>window.offline=false);
    await page.getByText('Refresh',{exact:true}).click();
    await page.getByText('Port 8450').waitFor();
    assert.deepEqual(await page.evaluate(()=>window.calls),Array(3).fill('web/status'));
    await page.evaluate(()=>window.dispose());
    assert.deepEqual(errors,[]);
    console.log('Web Status workspace checks passed');
  }finally{await browser.close();}
})().catch(error=>{console.error(error);process.exitCode=1;});
