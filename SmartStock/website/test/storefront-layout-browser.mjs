// Acceptance test of the compiled storefront against the same synthetic data as the local preview.
// Run after pnpm build. No orders, real accounts, remote assets or existing store servers.
import assert from 'node:assert/strict';
import {before,after,test} from 'node:test';
import {once} from 'node:events';
import {mkdir} from 'node:fs/promises';
import {createRequire} from 'node:module';
import path from 'node:path';
import {server} from './preview-server.mjs';

const require=createRequire(import.meta.url);
const {chromium}=require(process.env.CODEX_NODE_MODULES?path.join(process.env.CODEX_NODE_MODULES,'playwright'):'playwright');
const output=process.env.STOREFRONT_TEST_OUTPUT;
let browser,origin;

before(async()=>{
  if(output)await mkdir(output,{recursive:true});
  server.listen(0,'127.0.0.1');
  await once(server,'listening');
  origin='http://127.0.0.1:'+server.address().port;
  const executablePath=process.env.STOREFRONT_BROWSER;
  browser=await chromium.launch({headless:true,executablePath,
    channel:!executablePath&&process.platform==='win32'?'msedge':undefined});
});
after(async()=>{
  await browser?.close();
  server.close();
});

const departments=['Stationery','Arts & Crafts','School Supplies','Office Supplies'];
const customItems=['T-Shirts','Drinkware','Accessories','Home & Decor'];
const sampleItems=['Spiral notebook set','Watercolour paint set','School backpack','Lever arch filing set'];

async function fixture(t,viewport){
  const page=await browser.newPage({viewport,serviceWorkers:'block'});
  const errors=[];
  t.after(async()=>{
    await page.close();
    assert.deepEqual(errors,[]);
  });
  page.on('pageerror',error=>errors.push(error.message));
  page.setDefaultTimeout(12000);
  await page.route('**/*',route=>{
    if(new URL(route.request().url()).origin===origin)return route.continue();
    errors.push('Unexpected external resource');
    return route.abort();
  });
  return page;
}

async function layout(page){
  await page.evaluate(()=>document.fonts.ready.then(()=>true));
  assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth),true,'Horizontal overflow');
  const title=page.getByRole('heading',{level:1});
  assert.equal(await title.count(),1);
  assert.ok(await title.isVisible());
}

test('Business & Branding sits next to Office Supplies and fits in the navigation at laptop widths',async t=>{
  const page=await fixture(t,{width:1366,height:900});
  await page.goto(origin+'/shop/');
  await page.getByRole('link',{name:'View Spiral notebook set'}).waitFor();
  const nav=page.getByRole('navigation',{name:'Main',exact:true});
  const link=nav.getByRole('link',{name:'Business & Branding',exact:true});
  assert.equal(await link.getAttribute('href'),'/shop/business');
  assert.equal(await link.evaluate(a=>a.previousElementSibling.textContent),'Office Supplies');
  await link.click();
  await page.getByRole('heading',{name:'Business & Branding',level:1}).waitFor();
  assert.equal(await link.getAttribute('aria-current'),'page');
  for(const width of [1024,1070,1100,1101,1180,1181,1250,1251,1280,1366,1536]){
    await page.setViewportSize({width,height:860});
    await layout(page);
    assert.ok(await nav.evaluate(el=>el.scrollWidth<=el.clientWidth+1),'Navigation overflow at '+width);
  }
  for(const width of [960,768,390,320]){
    await page.setViewportSize({width,height:844});
    await layout(page);
  }
  await page.getByRole('button',{name:'Open menu'}).click();
  const drawer=page.getByRole('navigation',{name:'Mobile'});
  await drawer.getByRole('link',{name:'Business & Branding',exact:true}).click();
  assert.equal(await drawer.count(),0);
  await page.locator('.business-banner a[href="#customer-gifts"]').click();
  await page.locator('#gift-items .business-item').first().click();
  await page.getByRole('dialog',{name:'Custom printed mug details'}).waitFor();
  await page.keyboard.press('Escape');
  await page.locator('.business-page .print-options a').first().click();
  await page.getByRole('heading',{name:'Large Format Printing',exact:true}).waitFor();
  await page.locator('.create-page a.back').click();
  await page.locator('.business-banner').waitFor();
  await layout(page);
});

test('business search and branch changes follow the selected store, including services with no photos',async t=>{
  const page=await fixture(t,{width:390,height:844});
  await page.route('**/shop/api/v1/catalog',async route=>{
    const response=await route.fetch();
    const catalog=await response.json();
    if(catalog.locationId===1){
      catalog.customItemCategories=[{name:'Business Stationery',items:[
        {id:304,name:'Carbonless billbook',price:2000,itemType:'Billbook',variants:[{id:321,name:'Duplicate',price:2000}]}
      ]}];
    }
    await route.fulfill({response,json:catalog});
  });
  await page.goto(origin+'/shop/');
  await page.getByRole('link',{name:'View Spiral notebook set'}).waitFor();
  const query=page.getByRole('searchbox',{name:'Search products and services'});
  await query.fill('corporate gifts');
  await query.press('Enter');
  const business=page.getByRole('heading',{name:'Business & Branding',level:1});
  await business.waitFor();
  await page.locator('.print-options').getByRole('link',{name:/^Billbooks /}).click();
  await page.getByRole('button',{name:'View item',exact:true}).click();
  const dialog=page.getByRole('dialog',{name:'Carbonless billbook details'});
  assert.equal(await dialog.locator('.service-detail-gallery').count(),0);
  await dialog.getByRole('button',{name:'Select Duplicate'}).click();
  assert.match(await dialog.innerText(),/2,000/);
  await page.keyboard.press('Escape');
  await page.locator('.create-page a.back').click();
  await page.getByRole('button',{name:/^Change store,/}).click();
  // Test the second branch's local-only fallback when the first store goes
  // offline. An online peer would contribute both shirts and billbooks.
  await page.route('**/shop/api/v1/catalog',route=>route.request().postDataJSON().storeId===1
    ?route.fulfill({status:503,json:{message:'Store offline'}}):route.fallback());
  await page.locator('.store-grid article:not([aria-current])').getByRole('button',{name:'View business services'}).click();
  await page.getByRole('button',{name:/^Change store, .*Second preview store/}).waitFor();
  await business.waitFor();
  assert.equal(await page.locator('.business-directory').getByText('Embroidery').count(),0);
  assert.equal(await page.locator('.business-page .shirt-catalog-preview').count(),0);
  assert.ok(await page.locator('#gift-items img').evaluateAll(items=>items.length>0&&items.every(img=>new URL(img.src).searchParams.get('storeId')==='2')));
  await query.fill('billbooks');
  await query.press('Enter');
  await page.getByRole('heading',{name:'Business Printing',exact:true}).waitFor();
  await layout(page);
});

for(const [width,height,columns] of [[320,702,2],[390,844,2],[768,1024,2],[1024,768,4],[1440,960,4]]){
  test('supplies and custom work are reachable without horizontal scrolling at '+width+'px',async t=>{
    const page=await fixture(t,{width,height});
    await page.goto(origin+'/shop/');
    await page.getByRole('link',{name:'View Spiral notebook set'}).waitFor();
    await layout(page);
    const cards=page.locator('.department-grid,.custom-grid');
    assert.deepEqual(await cards.getByRole('heading').allTextContents(),[...departments,...customItems]);
    assert.equal(await cards.locator('a[href]').count(),8);
    assert.equal(await page.getByRole('navigation',{name:'Main',exact:true}).isVisible(),width>=1024);
    for(const row of await cards.all()){
      const grid=await row.evaluate(el=>getComputedStyle(el).gridTemplateColumns.split(' ').length);
      assert.equal(grid,columns);
    }
    await page.locator('.feature-photo').evaluate(img=>img.decode());
    await cards.locator('img').evaluateAll(images=>Promise.all(images.map(img=>img.decode())));
    const rect=await page.locator('.custom-grid').boundingBox();
    if(output&&(width===390||width===1440)){
      await page.screenshot({path:path.join(output,width===390?'home-mobile.jpg':'home.jpg'),
        quality:93,fullPage:true,clip:{x:0,y:0,width,height:Math.ceil(rect.y+rect.height+32)}});
    }
  });
}

test('custom item groups open a filtered catalogue and survive refresh',async t=>{
  const page=await fixture(t,{width:390,height:844});
  await page.goto(origin+'/shop/');
  await page.locator('.custom-grid').getByRole('link',{name:/Drinkware/}).click();
  await page.getByRole('heading',{level:1,name:'Drinkware'}).waitFor();
  await page.reload();
  await page.getByRole('button',{name:'View Custom printed mug'}).waitFor();
  await layout(page);
  assert.equal(await page.locator('.service-card-open').count(),1);
  await page.getByRole('button',{name:'View Custom printed mug'}).click();
  await page.getByRole('dialog').waitFor();
});

test('shared products stay on screen when switching branch and only sell out across all stores',async t=>{
  const page=await fixture(t,{width:390,height:844});
  const stores=[{id:1,name:'Skeldon'},{id:2,name:'Rosehall'}];
  await page.route('**/shop/api/v1/stores',route=>route.fulfill({json:{stores}}));
  const writes=[];
  let offline=false;
  page.on('request',req=>{
    if(req.method()!=='GET'&&!/\/api\/v1\/(?:stores|catalog)$/.test(req.url()))writes.push(req.url());
  });
  await page.route('**/shop/api/v1/catalog',async route=>{
    const response=await route.fetch();
    const catalog=await response.json();
    const rose=catalog.locationId===2;
    if(!rose&&offline)return route.fulfill({status:503,json:{message:'Unavailable'}});
    catalog.store=stores[catalog.locationId-1];
    catalog.browseOnly=true;
    catalog.branding.emailLine1=rose?'rose@example.test':'skeldon@example.test';
    if(rose){
      catalog.products=[];
      catalog.stockForListings={1:{products:{1:'Out of Stock',2:'Low Stock',7:'Out of Stock'}}};
    }else{
      catalog.products.find(p=>p.id===2).availability='Out of Stock';
    }
    const mug=catalog.sublimationProducts[0];
    mug.id=rose?591:501;
    mug.image=!rose;
    mug.photoCount=rose?0:1;
    mug.outOfStock=rose;
    mug.variants.forEach((variant,index)=>{
      variant.outOfStock=rose||index===1;
      if(rose){variant.id+=30;variant.image=false;variant.photoCount=0;}
    });
    await route.fulfill({response,json:catalog});
  });
  await page.goto(origin+'/shop/?storeId=2#shop');
  const notebook=page.locator('.shop-product').filter({hasText:'Spiral notebook set'});
  await notebook.getByText('Available at Skeldon',{exact:true}).waitFor();
  assert.match(await notebook.innerText(),/Out of stock at Rose Hall/);
  assert.equal(await notebook.locator('.out-of-stock-watermark').count(),0);
  assert.equal(new URL(await notebook.locator('img').getAttribute('src'),origin).searchParams.get('storeId'),'1');
  const sold=page.locator('.shop-product').filter({hasText:'Acrylic paint'});
  await sold.getByText('Out of stock at all stores').waitFor();
  assert.equal(await sold.locator('.out-of-stock-watermark').count(),1);
  await notebook.getByRole('button',{name:'Quick view'}).click();
  const quick=page.getByRole('dialog');
  offline=true;
  await page.evaluate(()=>window.dispatchEvent(new Event('focus')));
  await quick.locator('.detail-price + p').getByText('Check stock at Skeldon',{exact:true}).waitFor();
  assert.equal(await quick.locator('.transfer-enquiry').count(),0);
  offline=false;
  await page.evaluate(()=>window.dispatchEvent(new Event('focus')));
  await quick.locator('.detail-price + p').getByText('Available at Skeldon',{exact:true}).waitFor();
  await quick.locator('summary').click();
  assert.match(await quick.locator('.transfer-message').innerText(),/Spiral notebook set.*pickup at Rose Hall.*Skeldon/);
  assert.match(await quick.locator('.transfer-enquiry a').getAttribute('href'),/^mailto:rose@example\.test/);
  await quick.getByRole('button',{name:'View full product page'}).click();
  assert.match(page.url(),/\/products\/1\/1\?viewStore=2$/);
  await page.reload();
  const line=page.locator('.standalone-product .product-availability');
  await line.getByText('Available at Skeldon').waitFor();
  await page.getByRole('button',{name:'Change store, Rose Hall'}).click();
  await page.getByRole('button',{name:'Shop all stores'}).click();
  await line.getByText('Available at Skeldon').waitFor();
  assert.doesNotMatch(await line.innerText(),/Out of stock/);
  assert.match(page.url(),/\/products\/1\/1\?viewStore=all$/);
  await page.getByRole('button',{name:/^Change store,/}).click();
  await page.locator('.store-grid article').filter({hasText:'Skeldon'}).getByRole('button').click();
  await line.getByText('In stock at Skeldon').waitFor();
  await page.getByRole('heading',{name:'Spiral notebook set',level:1}).waitFor();
  assert.equal(await page.locator('.standalone-product .transfer-enquiry').count(),0);
  await page.goto(origin+'/shop/products/1/2');
  await line.getByText('Available at Rose Hall').waitFor();
  assert.match(await line.innerText(),/Out of stock at Skeldon/);
  await layout(page);

  await page.goto(origin+'/shop/?storeId=2#shop');
  await notebook.waitFor();
  const search=page.getByRole('searchbox',{name:'Search products and services'});
  await search.fill('mug teal');
  const hit=page.locator('.suggestions button').filter({hasText:'Custom printed mug'});
  await hit.getByText('Available at Skeldon').waitFor();
  await hit.click();
  const dialog=page.getByRole('dialog',{name:'Custom printed mug details'});
  await dialog.locator('.service-detail-description').getByText('Available at Skeldon').waitFor();
  await dialog.locator('.transfer-enquiry summary').click();
  assert.match(await dialog.locator('.transfer-message').innerText(),/Teal/);
  await dialog.getByLabel('Colour',{exact:true}).selectOption('Pink');
  await dialog.locator('.service-detail-description').getByText('Out of stock at all stores').waitFor();
  assert.equal(await dialog.locator('.transfer-enquiry').count(),0);
  assert.equal(await dialog.locator('.service-detail-main-photo .out-of-stock-watermark').count(),1);
  assert.deepEqual(writes,[]);
  await layout(page);
});

test('each department URL lists relevant products and uses the correct navigation',async t=>{
  const page=await fixture(t,{width:1280,height:850});
  for(const [i,slug] of ['stationery','arts-crafts','school','office'].entries()){
    await page.goto(origin+'/shop/#shop/department/'+slug);
    await page.getByRole('link',{name:'View '+sampleItems[i],exact:true}).waitFor();
    await layout(page);
    assert.equal(await page.getByRole('heading',{level:1}).textContent(),departments[i]);
    assert.equal(await page.getByRole('navigation',{name:'Departments',exact:true}).isVisible(),false);
    const active=page.getByRole('navigation',{name:'Main'}).getByRole('link',{name:departments[i]});
    assert.equal(await active.getAttribute('aria-current'),'page');
    const tabs=page.getByRole('navigation',{name:'Departments',exact:true});
    await page.setViewportSize({width:768,height:1024});
    assert.equal(await tabs.isVisible(),true);
    await layout(page);
    await page.setViewportSize({width:1280,height:850});
  }
});

test('older bookmarks work and each service has a distinct destination on a phone',async t=>{
  const page=await fixture(t,{width:390,height:844});
  await page.goto(origin+'/shop/#shop?category=Stationary&brand=Studmark&sort=price-low');
  await page.getByRole('link',{name:'View Everyday notebook'}).waitFor();
  const titles=page.locator('.shop-product h3');
  assert.deepEqual(await titles.allTextContents(),['Everyday notebook','Spiral notebook set']);
  await layout(page);
  await page.goto(origin+'/shop/services');
  const items=page.getByRole('region',{name:'Shop by custom item'});
  await items.getByRole('heading',{name:'Drinkware'}).waitFor();
  assert.deepEqual(await items.getByRole('heading',{level:3}).allTextContents(),customItems);
  const techniques=page.getByRole('region',{name:'Browse by technique'});
  const destinations=await techniques.getByRole('link').evaluateAll(links=>links.map(a=>a.pathname));
  for(const slug of ['embroidery','laser-engraving','sublimation']){
    assert.ok(destinations.includes('/shop/services/'+slug));
  }
  await items.getByRole('link',{name:/Drinkware/}).click();
  await page.getByRole('button',{name:'View Custom printed mug'}).waitFor();
  await page.getByRole('link',{name:/Back to custom services/}).click();
  await items.waitFor();
  await layout(page);
});

// Exercise the public contact flow without launching another app or using the system clipboard.
async function browseServices(page){
  await page.addInitScript(()=>{
    Object.defineProperty(navigator,'clipboard',{value:{writeText:async text=>{window.copiedMessage=text;}}});
  });
  await page.route('**/shop/api/v1/catalog',async route=>{
    const response=await route.fetch(),catalog=await response.json();
    catalog.browseOnly=true;
    if(catalog.locationId===1)catalog.branding.emailLine1='team@example.test';
    await route.fulfill({response,json:catalog});
  });
  const writes=[];
  page.on('request',req=>{
    if(req.method()==='POST'&&!/\/(stores|catalog)$/.test(req.url()))writes.push(req.url());
  });
  return writes;
}

test('embroidery opens on real shirt choices and preserves the selected colour and size in an embroidery quote',async t=>{
  const page=await fixture(t,{width:1366,height:900});
  await page.goto(origin+'/shop/services?storeId=1');
  const techniques=page.getByRole('region',{name:'Browse by technique'});
  await techniques.getByRole('link',{name:/Embroidery/}).click();
  const shirts=page.getByRole('region',{name:'Explore our shirts'});
  await shirts.getByRole('button',{name:'Ask about embroidery on Team polo'}).waitFor();
  assert.equal(await page.locator('.shirt-designer').count(),0);
  assert.ok(await shirts.locator('.product-grid').evaluate(node=>node.getBoundingClientRect().top<innerHeight));
  const ourShirts=page.getByRole('button',{name:'Our shirts',exact:true});
  assert.equal(await ourShirts.getAttribute('aria-pressed'),'true');
  await ourShirts.press('Enter');
  await page.getByText(/turn it into a stitch pattern/).waitFor();
  assert.equal(await page.locator('.project-instructions li').count(),3);
  await page.getByRole('button',{name:/How it works/}).click();
  await shirts.getByLabel('Shirt cut').selectOption({label:'Collared shirt'});
  await shirts.getByLabel('Shirt size').selectOption({label:'M'});
  await shirts.getByLabel('Find a shirt').fill('teal');
  assert.equal(await shirts.locator('article').count(),1);
  await shirts.getByRole('button',{name:'Ask about this shirt'}).click();
  const form=page.locator('form.custom-quote');
  assert.equal(await form.getByLabel('Garment or item').inputValue(),'Team polo');
  assert.equal(await form.getByLabel('Preferred colour').inputValue(),'Teal');
  assert.equal(await form.getByLabel('Approximate size').inputValue(),'M');
  await form.getByLabel('Describe your project').fill('A small crest');
  await form.getByLabel('Embroidery placement').fill('Left chest');
  const posting=page.waitForRequest('**/shop/api/v1/custom-quote');
  await form.getByRole('button',{name:'Request a quote'}).click();
  const body=(await posting).postDataJSON();
  assert.equal(body.topic,'Embroidery');
  assert.equal(body.storeId,1);
  assert.match(body.description,/shirts supplied by Deckers/);
  assert.match(body.description,/Garment or item: Team polo/);
  assert.match(body.description,/Embroidery placement: Left chest/);
  assert.ok(!body.shirtDesign);
  await page.getByText('Request received.').waitFor();
});

test('personal shirts, bags, cloth and other published items have separate mobile guidance and draft enquiries',async t=>{
  const page=await fixture(t,{width:390,height:844});
  const writes=await browseServices(page);
  await page.goto(origin+'/shop/services/embroidery?storeId=1');
  const choices=page.locator('.project-choices');
  await choices.waitFor();
  const first=page.locator('.shirt-browser .product-open').first();
  assert.ok(await first.evaluate(node=>node.getBoundingClientRect().top<innerHeight));
  await page.getByRole('button',{name:'Filters',exact:true}).click();
  await page.getByLabel('Find a shirt').fill('polo teal');
  await first.click();
  const contact=page.locator('.pricing-contact');
  const mail=contact.locator('a[href^="mailto:"]');
  const draft=async()=>new URL(await mail.getAttribute('href')).searchParams.get('body');
  assert.match(await draft(),/Team polo · Teal/);
  await contact.getByLabel('Add details to your enquiry').fill('Small logo');
  await contact.getByRole('button',{name:'Back to options'}).press('Enter');
  assert.equal(await page.locator(':focus').getAttribute('aria-label'),'Our shirts');
  assert.equal(await page.getByLabel('Find a shirt').inputValue(),'polo teal');
  await page.getByLabel('Shirt size').selectOption({label:'XL'});
  await first.click();
  assert.match(await draft(),/Team polo · XL · Teal/);
  assert.match(await draft(),/Small logo/);
  await contact.getByRole('button',{name:'Remove selected item'}).click();
  assert.doesNotMatch(await draft(),/Team polo/);
  assert.match(await draft(),/Small logo/);
  await choices.getByRole('button',{name:'Your own shirts'}).click();
  await page.getByText(/stretch, seams and pockets/).waitFor();
  assert.equal(await page.locator('.shirt-browser').count(),0);
  assert.match(await draft(),/shirts I’ll supply/);
  await choices.getByRole('button',{name:'Bags & more'}).click();
  await page.getByText(/space for the embroidery hoop/).waitFor();
  await page.getByRole('button',{name:'Ask about pricing'}).click();
  await page.waitForFunction(()=>document.activeElement?.classList.contains('pricing-contact'));
  const note='2 bags, 8 × 6 cm. A & B + logo? #1';
  await contact.getByLabel('Add details to your enquiry').fill(note);
  const message=await draft();
  assert.match(message,/embroidery on fabric or another item/);
  assert.doesNotMatch(message,/Team polo|Small logo|shirts I’ll supply/);
  assert.ok(message.endsWith(note));
  await contact.getByRole('button',{name:'Copy enquiry'}).click();
  await contact.getByText('Enquiry copied').waitFor();
  assert.equal(await page.evaluate(()=>window.copiedMessage),message);
  await page.getByRole('button',{name:'View Personalised cap'}).click();
  await page.getByRole('button',{name:'Discuss this item'}).click();
  assert.match(await draft(),/Personalised cap/);
  assert.equal(await page.locator('.custom-quote').count(),0);
  await layout(page);
  assert.deepEqual(writes,[]);
});

test('laser keeps the product gallery and supports supplied pieces and new ideas without signing in',async t=>{
  const page=await fixture(t,{width:320,height:680});
  const writes=await browseServices(page);
  await page.goto(origin+'/shop/?storeId=1');
  await page.getByRole('button',{name:'Open menu'}).click();
  const mobile=page.getByRole('navigation',{name:'Mobile'});
  await mobile.getByRole('link',{name:'Laser Engraving',exact:true}).click();
  const choices=page.locator('.project-choices');
  await choices.getByRole('button',{name:'Our items'}).click();
  await page.getByText(/fit your artwork to the engraving area/).waitFor();
  const coasters=page.getByRole('button',{name:'View Engraved wood coasters'});
  await coasters.locator('.service-product-photo img').waitFor();
  assert.equal(await coasters.getByRole('img').count(),0,'The product name is already on the button');
  await coasters.click();
  await page.getByRole('button',{name:'Discuss this item'}).click();
  const contact=page.locator('.pricing-contact');
  await contact.getByText('Engraved wood coasters').waitFor();
  const email=contact.locator('a[href^="mailto:"]');
  for(const [name,help,request] of [
    ['Your own item',/material, coating and shape/,/an item I’ll supply/],
    ['Custom ideas',/suggest a material and shape/,/custom laser engraving project/]
  ]){
    await choices.getByRole('button',{name}).click();
    await page.getByText(help).waitFor();
    assert.equal(await page.locator('.service-catalog').count(),0);
    const href=new URL(await email.getAttribute('href'));
    assert.equal(href.pathname,'team@example.test');
    assert.match(href.searchParams.get('body'),request);
    assert.doesNotMatch(href.searchParams.get('body'),/coasters/);
    for(const width of [320,390,768,1024,1440]){
      await page.setViewportSize({width,height:840});
      await layout(page);
    }
  }
  await page.goto(origin+'/shop/services/laser-engraving?storeId=2');
  await page.getByText('Unavailable at this store').waitFor();
  assert.equal(await page.locator('.project-choices,.pricing-contact,.service-catalog').count(),0);
  await page.goto(origin+'/shop/services/embroidery?storeId=2');
  await page.getByText('Unavailable at this store').waitFor();
  assert.equal(await page.locator('.project-choices,.pricing-contact,.shirt-browser').count(),0);
  assert.deepEqual(writes,[]);
});

test('an empty range still offers project guidance and a manual copy when the clipboard is unavailable',async t=>{
  const page=await fixture(t,{width:360,height:760});
  await page.addInitScript(()=>Object.defineProperty(navigator,'clipboard',{value:undefined}));
  await page.route('**/shop/api/v1/catalog',async route=>{
    const response=await route.fetch();
    const catalog={...await response.json(),browseOnly:true,branding:{},shirts:[],laserProducts:[],customItemCategories:[]};
    await route.fulfill({response,json:catalog});
  });
  for(const [slug,expected] of [['embroidery',/shirts supplied by Deckers/],['laser-engraving',/an item supplied by Deckers/]]){
    await page.goto(origin+'/shop/services/'+slug+'?storeId=1');
    await page.getByText(/Contact us for the current selection/).waitFor();
    assert.equal(await page.locator('.shirt-browser,.service-catalog,.guide-toggle').count(),0);
    await page.getByRole('button',{name:'Ask about pricing'}).press('Enter');
    const contact=page.locator('.pricing-contact');
    await page.waitForFunction(()=>document.activeElement?.classList.contains('pricing-contact'));
    assert.equal(await contact.locator('a').count(),0);
    await contact.getByLabel('Add details to your enquiry').fill('Four pieces for Saturday');
    await contact.getByRole('button',{name:'Copy enquiry'}).press('Space');
    const text=contact.getByLabel('Enquiry to copy');
    assert.match(await text.inputValue(),expected);
    assert.match(await text.inputValue(),/Four pieces for Saturday/);
    await page.waitForFunction(()=>document.activeElement?.selectionEnd===document.activeElement?.value?.length&&document.activeElement?.selectionStart===0);
    await layout(page);
  }
});

test('a shopper can sign in from a supplied-item enquiry and send it under Laser Engraving',async t=>{
  const page=await fixture(t,{width:820,height:900});
  await page.route('**/shop/api/v1/auth/session',route=>route.fulfill({status:401,json:{}}));
  await page.goto(origin+'/shop/services/laser-engraving?storeId=1');
  await page.getByRole('button',{name:'Your own item'}).press('Space');
  await page.getByRole('button',{name:'Ask about pricing'}).press('Enter');
  await page.getByRole('button',{name:'Sign in to start'}).click();
  const login=page.locator('.auth-card');
  await login.getByLabel('Email address').fill('preview@example.test');
  await login.getByLabel('Password',{exact:true}).fill('test-only');
  await login.getByRole('button',{name:'Sign in',exact:true}).click();
  const form=page.locator('form.custom-quote');
  await form.waitFor();
  assert.equal(new URL(page.url()).pathname,'/shop/services/laser-engraving');
  assert.equal(await page.getByRole('button',{name:'Your own item'}).getAttribute('aria-pressed'),'true');
  await form.getByLabel('Describe your project').fill('A wedding gift');
  await form.getByLabel('Item to engrave').fill('Keepsake box');
  await form.getByLabel('Text or artwork to engrave').fill('A & B');
  const posting=page.waitForRequest('**/shop/api/v1/custom-quote');
  await form.getByRole('button',{name:'Request a quote'}).click();
  const body=(await posting).postDataJSON();
  assert.equal(body.topic,'Laser Engraving');
  assert.match(body.description,/laser engraving on an item I’ll supply/);
  assert.match(body.description,/Item to engrave: Keepsake box/);
  assert.match(body.description,/Text or artwork to engrave: A & B/);
  await page.getByText('Request received.').waitFor();
});
