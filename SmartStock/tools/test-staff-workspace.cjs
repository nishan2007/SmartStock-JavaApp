// Run with Playwright and a local Chrome installation. No store or network required.
const {chromium}=require('playwright');
const fs=require('node:fs'), path=require('node:path'),assert=require('node:assert/strict');
const read=file=>fs.readFileSync(path.join(__dirname,'../src',file),'utf8');
const shell=read('shared-mobile/index.html');
const packet={app:'EMPLOYEES',path:'/employees/staff.html',bodyAttributes:'',
  body:read('employee-web/staff.html').split('<body>')[1].split('</body>')[0],
  styles:['employee-web/staff.css'],libraries:[],module:'staff.js'};
const employees=['Maya Singh','Andre Lewis','Alicia James','Ravi Persaud','Naomi King','Joel Adams'].map((name,i)=>({
  name,role:['Cashier','Manager','Sales','Stock Clerk','Cashier','Stock Clerk'][i],username:'user'+i,userId:i+1,active:i!==5,locations:[i%2+1]
}));
const data={employees,roles:['Cashier','Manager','Sales','Stock Clerk'],stores:[{locationId:1,name:'Regent St'},{locationId:2,name:'Main St'}],
  today:'2026-12-12',store:1,applications:employees.slice(0,3).map((e,i)=>({id:String(i+1),firstName:e.name.split(' ')[0],lastName:'Test',status:'PENDING',email:'sample@example.org',submittedAt:'2026-12-11'}))};
const detail={employee:{...employees[0],firstName:'Maya',lastName:'Singh',fullName:'Maya Singh',hireDate:data.today,compensationType:'HOURLY',salary:100,email:'maya@example.org'},
  stores:[{...data.stores[0],assigned:true},data.stores[1]],payroll:{current:{workHourLimit:80,periodType:'SEMI_MONTHLY',effectiveFrom:data.today}}};
(async()=>{
 const browser=await chromium.launch({channel:'chrome',headless:true});
 try{
  const page=await browser.newPage({viewport:{width:390,height:844}}),errors=[];
  page.setDefaultTimeout(4000);
  page.on('pageerror',e=>errors.push(e.message));
  await page.route('**/*',route=>{
    const file=new URL(route.request().url()).pathname.split('/').pop();
    if(file==='staff.js')return route.fulfill({contentType:'text/javascript',body:'export function mount({document,window,fetch,navigator,setTimeout,clearTimeout}){\n'+read('employee-web/staff.js')+'\n}'});
    if(file==='staff.css'||file==='app.css')return route.fulfill({contentType:'text/css',body:read(file==='staff.css'?'employee-web/staff.css':'shared-mobile/app.css')});
    if(file==='logo.png'||file==='icons.ttf')return route.fulfill({path:path.join(__dirname,'../src',file==='logo.png'?'Images/Deckers.png':'mobile-web/minutes-icons.ttf')});
    if(!file)return route.fulfill({contentType:'text/html',body:'<meta name="viewport" content="width=device-width"><link rel="stylesheet" href="app.css">'+
      shell.match(/<header.*?<\/header>/)[0].replace(' hidden></button>','>JD</button>')+'<main>'+shell.match(/<section id="screenPanel".*?<\/section>/)[0].replace(' hidden',' data-app="EMPLOYEES"')+'</main>'+shell.match(/<nav id="navigation".*?<\/nav>/)[0].replace(' hidden','')});
    return route.abort();
  });
  await page.goto('http://localhost/');
  await page.addScriptTag({content:read('shared-mobile/screens.js')});
  await page.evaluate(async({packet,data,detail})=>{
    window.calls=[];
    const responses={LIST:data,DETAIL:detail,APPLICATION:{form:{name:'Example'},attachments:[],history:[]},BADGE:{template:0,templates:['Standard'],expiry:'2027-12-12'}};
    await window.DeckersScreens.mount(document.getElementById('screenHost'),packet,{
      api:async(route,b)=>{if(route!=='staff')throw Error(route);window.calls.push(b);return responses[b.action]||{};},error:e=>{throw e;}
    });
  },{packet,data,detail});
  const click=cmd=>page.locator('[data-cmd="'+cmd+'"]').first().click();
  const shot=async name=>{
    await page.waitForTimeout(100);
    assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth>innerWidth),false,name);
    if(process.env.STAFF_PREVIEW)await page.screenshot({path:path.join(process.env.STAFF_PREVIEW,name+'.png')});
  };
  await page.locator('.row').first().waitFor();
  for(const width of [320,430,768,390]){
    await page.setViewportSize({width,height:844});await shot('directory-'+width);
  }
  await page.fill('#query','Maya');assert.equal(await page.locator('.row').count(),1);
  await page.fill('#query','');await click('filter');await page.selectOption('#status','false');
  assert.equal(await page.locator('.row').count(),1);await click('reset');
  await click('profile');await shot('profile');await click('pay');await shot('pay');
  await page.fill('#salary','125');await page.click('#employee button[type=submit]');
  assert.equal(await page.evaluate(()=>calls.find(c=>c.action==='UPDATE').employee.salary),'125');
  await click('profile');await click('badge');await page.locator('#side').waitFor();
  await click('profile');await click('list');await click('applications');await shot('applications');
  await click('application');await click('review');await page.fill('#message','Please contact the store.');
  await page.click('#review button[type=submit]');await click('application');await click('hire');await shot('hire');
  await click('application');await click('list');await click('add');await shot('add');
  await page.fill('#firstName','Jade');await page.fill('#lastName','James');
  assert.equal(await page.inputValue('#username'),'J-James');await page.fill('#email','jade@example.org');
  await page.fill('#phone','5550123');await page.fill('#password','sample-12345');
  await page.selectOption('#role','Sales');await page.fill('#salary','150');
  await page.selectOption('#compensationType','DAILY');
  await page.click('#employee button[type=submit]');
  const created=await page.evaluate(()=>calls.find(c=>c.action==='CREATE').employee);
  assert.deepEqual(created.locationIds,[1]);assert.equal(created.payrollPeriodType,'SEMI_MONTHLY');
  assert.equal(created.compensationType,'DAILY');
  assert.deepEqual(errors,[]);
  console.log('Employees workspace browser checks passed');
 }finally{await browser.close();}
})().catch(error=>{console.error(error);process.exitCode=1;});
