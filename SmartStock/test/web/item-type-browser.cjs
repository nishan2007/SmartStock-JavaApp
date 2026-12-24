// Local UI acceptance using synthetic API responses; never writes store data.
const assert=require('node:assert/strict'),http=require('node:http'),fs=require('node:fs/promises'),path=require('node:path');
const {chromium}=require(path.join(process.env.CODEX_NODE_MODULES||'C:/Users/decke/.cache/codex-runtimes/codex-primary-runtime/dependencies/node/node_modules','playwright'));
(async()=>{const root=path.resolve(__dirname,'../../src/mobile-web'),allowed=new Set(['index.html','edit-items.html','inventory.html','app.js','app.css','boot.js','spoils.js','edit-items.js','edit-items.css','inventory.js','inventory.css']);const server=http.createServer(async(req,res)=>{const name=new URL(req.url,'http://localhost').pathname.slice(1);if(!allowed.has(name)){res.statusCode=404;res.end();return;}try{res.setHeader('Content-Type',name.endsWith('.js')?'text/javascript':name.endsWith('.css')?'text/css':'text/html');res.end(await fs.readFile(path.join(root,name)));}catch{res.statusCode=404;res.end();}});await new Promise(resolve=>server.listen(0,'127.0.0.1',resolve));const origin='http://127.0.0.1:'+server.address().port;let browser;
try{browser=await chromium.launch({channel:'msedge',headless:true});const page=await browser.newPage({viewport:{width:390,height:844}}),saved=[];const permissions=['NEW_ITEM','EDIT_ITEM','MANAGE_CUSTOM_ORDER_ITEMS','VIEW_INVENTORY'];const metadata={locationId:1,departments:[{id:1,name:'Custom'}],itemTypes:[{id:1,categoryId:1,name:'Awards'}],brands:[{id:1,name:'Deckers'}]};await page.route('**/api/v1/**',async route=>{const endpoint=new URL(route.request().url()).pathname;let data={activated:true,csrfToken:'test',permissions};if(endpoint.endsWith('/bootstrap'))data=metadata;if(endpoint.endsWith('/custom/save')){saved.push(route.request().postDataJSON());data={recordId:11};}if(endpoint.endsWith('/inventory/search'))data={items:[{kind:'variant',id:12,name:'Plaque · Diamond',item_type_name:'Awards',product_type:'INVENTORY',quantity:2,reorder:1,price:100,pricing_type:'FIXED'}],nextOffset:1,hasMore:false,locationId:1,branding:{name:'Test store'}};await route.fulfill({json:{ok:true,data}});});
await page.goto(origin+'/index.html');
await page.evaluate(async metadata=>{
 await boot();
 bootstrap=metadata;
 openEditor('custom',null);
},metadata);
const field=name=>page.locator('#fields [name="'+name+'"]');
await field('name').fill('15 oz tea cup');
await field('pricingType').selectOption('FIXED');
await page.locator('#save').click();
assert.equal(await page.evaluate(()=>document.activeElement.name),'itemType');
assert.match(await page.locator('#error-fixedPrice').innerText(),/price/);
assert.match(await page.locator('#error-brand').innerText(),/brand/);
await field('itemType').fill('Cups');
await field('brand').fill('Deckers');
await field('hasVariants').selectOption('true');
assert.equal(await page.locator('#error-fixedPrice').count(),0);
await field('hasVariants').selectOption('false');
await field('fixedPrice').fill('100');
await field('pricingType').selectOption('AREA');
await field('maxWidth').fill('0');
await page.locator('#saveAndNew').click();
assert.equal(await page.evaluate(()=>document.activeElement.name),'maxWidth');
assert.match(await page.locator('#error-maxLength').innerText(),/length/);
await field('pricingType').selectOption('FIXED');
await field('templateWidth').fill('4');
await page.locator('#saveAndPrint').click();
assert.match(await page.locator('#error-templateHeight').innerText(),/height/);
assert.equal(saved.length,0);
await field('templateWidth').fill('');
assert.equal(await page.locator('.item-field-error').count(),0);
await page.route('**/api/v1/custom/save',route=>route.fulfill({status:409,json:{
 ok:false,error:{code:'CUSTOM_ITEM_NAME_EXISTS',message:'A custom item with this name already exists.'}
}}),{times:1});
await page.locator('#save').click();
await page.locator('#error-name').waitFor({timeout:4000});
assert.equal(await field('name').inputValue(),'15 oz tea cup');
assert.equal(await field('fixedPrice').inputValue(),'100');
assert.equal(await page.evaluate(()=>document.activeElement.name),'name');
await field('fixedPrice').fill('110');
assert.equal(await page.locator('#error-name').count(),1);
await field('name').fill('New cup');
assert.equal(await page.locator('#error-name').count(),0);
await page.route('**/api/v1/custom/save',route=>route.fulfill({status:503,json:{
 ok:false,error:{code:'CUSTOM_ITEM_SAVE_FAILED',message:'Check inventory before retrying. Give support reference abc12345.'}
}}),{times:1});
await page.locator('#save').click();
await page.locator('#message').filter({hasText:'abc12345'}).waitFor({timeout:4000});
assert.equal(await field('fixedPrice').inputValue(),'110');
console.log('Custom item errors identify missing fields, block invalid saves and preserve entries.');
for(const entry of ['index.html','edit-items.html']){await page.goto(origin+'/'+entry);await page.evaluate(async({metadata,permissions:granted,entry})=>{await boot();bootstrap=metadata;permissions=granted;mode=entry==='index.html'?'new':'edit';openEditor('custom',entry==='index.html'?null:{itemId:11,name:'Plaque',categoryId:1,itemType:'Awards',brand:'Deckers',active:true});},{metadata,permissions,entry});await page.locator('[name=itemType]').fill('Awards');await page.locator('[name=name]').fill('Plaque');await page.locator('[name=brand]').fill('Deckers');assert.equal(await page.locator('[name=itemType]').isEditable(),true);await page.locator('#save').click();await page.waitForFunction(()=>document.getElementById('message').textContent.includes('saved'));assert.equal(saved.at(-1).item.itemType,'Awards');console.log(entry+': main Item Type saves');
await page.evaluate(()=>openEditor('variant',{itemId:11,parent:{itemId:11,name:'Plaque',itemType:'Awards'}}));assert.equal(await page.locator('[name=inheritedItemType]').inputValue(),'Awards');assert.equal(await page.locator('[name=inheritedItemType]').isEditable(),false);assert.equal(await page.locator('[name=itemType]').count(),0);console.log(entry+': variant inherits read-only Item Type');}
await page.goto(origin+'/inventory.html');await page.locator('#results .item').first().waitFor();await page.getByText('Item Type: Awards · from main item',{exact:true}).waitFor();await page.locator('#results .item').first().click();await page.getByText('Item Type (from main item)',{exact:true}).waitFor();console.log('Web inventory lists the inherited Item Type and includes it in details.');
}finally{await browser?.close();await new Promise(resolve=>server.close(resolve));}})().catch(e=>{console.error(e);process.exitCode=1});
