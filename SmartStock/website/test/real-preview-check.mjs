// Optional browser acceptance for an already-running loopback review. Only the
// two read operations and the local asset routes are allowed in this test.
import assert from 'node:assert/strict';
import {mkdir} from 'node:fs/promises';
import {createRequire} from 'node:module';
import path from 'node:path';

const require=createRequire(import.meta.url);
const {chromium}=require(process.env.CODEX_NODE_MODULES?path.join(process.env.CODEX_NODE_MODULES,'playwright'):'playwright');
const port=Number(process.env.STOREFRONT_PREVIEW_PORT||5194);
assert.ok(Number.isInteger(port)&&port>1023&&port<65536);
const origin='http://127.0.0.1:'+port;
const output=process.env.STOREFRONT_TEST_OUTPUT;
if(output)await mkdir(output,{recursive:true});
const executablePath=process.env.STOREFRONT_BROWSER;
const browser=await chromium.launch({headless:true,executablePath,channel:!executablePath&&process.platform==='win32'?'msedge':undefined});
const context=await browser.newContext({viewport:{width:1350,height:920},serviceWorkers:'block',reducedMotion:'reduce'});
const issues=[];
await context.route('**/*',async route=>{
  const request=route.request(),url=new URL(request.url());
  if(url.origin===origin&&(request.method()==='GET'&&!url.pathname.includes('/api/')||
    request.method()==='POST'&&/^\/shop\/api\/v1\/(stores|catalog)$/.test(url.pathname))){
    return route.continue();
  }
  issues.push('Unexpected '+request.method()+' request '+url.pathname.slice(0,60));
  return route.abort();
});
context.on('response',response=>{
  if(response.status()>=400)issues.push('HTTP '+response.status()+' on '+new URL(response.url()).pathname);
});
context.on('page',page=>{
  page.setDefaultTimeout(18000);
  page.on('pageerror',error=>issues.push(error.message.slice(0,130)));
});
const branch=(page,name)=>page.getByRole('button',{name:'Change store, '+name,exact:true});
async function ready(page,name){
  await branch(page,name).waitFor();
  await page.locator('.utility-bar').getByText(/preview/i).waitFor();
  await page.evaluate(()=>document.fonts.ready.then(()=>true));
  assert.ok(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth),'Page overflow at '+page.viewportSize().width);
  assert.equal(await page.locator('.bag-link,[aria-label="Your account"],.custom-quote').count(),0);
}
async function pictures(page,selector,minimum=1){
  const images=page.locator(selector);
  assert.ok(await images.count()>=minimum,'Missing '+selector);
  await images.evaluateAll(imgs=>Promise.all(imgs.map(img=>{
    img.loading='eager';
    return img.decode();
  })));
  assert.equal(await images.evaluateAll(imgs=>imgs.every(i=>i.naturalWidth>0&&i.src.includes('/shop/image?storeId='))),true);
}
async function save(page,name,selector,fullPage=false){
  if(!output)return;
  const target=selector?page.locator(selector):page;
  await target.screenshot({path:path.join(output,name+'.jpg'),quality:92,...(selector?{}:{fullPage})});
}
async function captureTop(page,name,height){
  if(!output)return;
  const box=await page.evaluate(()=>({width:innerWidth,height:document.documentElement.scrollHeight}));
  await page.screenshot({path:path.join(output,name+'.jpg'),quality:92,fullPage:true,
    clip:{x:0,y:0,width:box.width,height:Math.min(height,box.height)}});
}
async function reviewHome(page,id,name){
  await page.goto(origin+'/shop/?storeId='+id);
  await ready(page,name);
  await page.locator('.shop-product .branch-stock').first().waitFor();
  await pictures(page,'.catalog-scene img',3);
  await pictures(page,'.department-collage img',12);
  const covers=page.locator('.custom-grid a img');
  assert.equal(await covers.count(),await page.locator('.custom-grid a').count());
  await covers.evaluateAll(images=>Promise.all(images.map(img=>{img.loading='eager';return img.decode()})));
  assert.ok(await covers.evaluateAll(images=>images.every(img=>img.naturalWidth>0&&img.src.includes('/assets/custom-'))));
  const collages=await page.locator('.department-grid a').evaluateAll(links=>links.map(link=>
    [...link.querySelectorAll('.department-collage img')].map(img=>img.src)));
  assert.equal(collages.length,4);
  for(const images of collages){
    assert.equal(images.length,3);
    assert.equal(new Set(images).size,3);
    // A shared product keeps the image URL of the store that published it.
    assert.ok(images.every(src=>['1','2'].includes(new URL(src).searchParams.get('storeId'))));
  }
  await pictures(page,'.shop-product img',4);
  assert.equal(await page.locator('.shop-product .out-of-stock-watermark').count(),0);
  assert.ok(await page.locator('.shop-product .product-open').evaluateAll((links,id)=>links.every(a=>{
    const u=new URL(a.href),match=/^\/shop\/products\/([12])\/(\d+)$/.exec(u.pathname);
    return match&&Number(u.searchParams.get('viewStore')||match[1])===id;
  }),id));
  assert.ok(await page.locator('.custom-grid a,.department-grid a').evaluateAll((links,id)=>links.every(a=>new URL(a.href).searchParams.get('storeId')===String(id)),id));
  const scene=await page.locator('.catalog-scene').getAttribute('aria-label');
  console.log(name+' photos and department links verified · '+scene);
  await save(page,'home-'+id,null,true);
  await page.getByRole('button',{name:'Next slide'}).click();
  await pictures(page,'.catalog-scene img',3);
  await save(page,'custom-banner-'+id,'.main-feature');
  await page.getByRole('button',{name:'Previous slide'}).click();
  const original=page.viewportSize();
  for(const width of [320,390,768,1024,1350]){
    await page.setViewportSize({width,height:width<740?844:920});
    await ready(page,name);
    await pictures(page,'.catalog-scene img',3);
    if(width===390||width===1350)await save(page,'home-'+id+'-'+width,null,true);
  }
  await page.setViewportSize(original);
  return {scene,collages};
}
try{
  const sk=await context.newPage(),rh=await context.newPage();
  const first=await reviewHome(sk,1,'Skeldon');
  await rh.setViewportSize({width:390,height:844});
  const second=await reviewHome(rh,2,'Rose Hall');
  assert.equal(first.scene,second.scene,'Both stores should feature the shared range');
  // Only compare URLs when the same branch supplies every image. A local
  // photo of an equivalent product can have a different numeric identifier.
  if(second.collages.flat().every(src=>new URL(src).searchParams.get('storeId')==='1')){
    assert.deepEqual(first.collages,second.collages,'Both stores should use the shared department selections');
  }
  // Both tabs now share localStorage. Their pinned store links must still work.
  await sk.locator('.department-grid a').first().click();
  await sk.locator('.store-catalog .shop-product').first().waitFor();
  await ready(sk,'Skeldon');
  await sk.reload();
  await ready(sk,'Skeldon');
  await pictures(sk,'.store-catalog .shop-product:nth-child(-n+4) img',4);
  await save(sk,'skeldon-stationery');
  console.log(await sk.locator('.catalog-status [role="status"]').innerText());
  await sk.locator('.shop-product .product-open').first().click();
  await sk.locator('.standalone-product').waitFor();
  assert.ok(new URL(sk.url()).pathname.startsWith('/shop/products/1/'));
  await pictures(sk,'.standalone-product-image img');
  await save(sk,'product');
  const title=await sk.locator('.standalone-product h1').innerText();
  await branch(sk,'Skeldon').click();
  await sk.locator('.store-grid article').filter({hasText:'Rose Hall'}).getByRole('button',{name:'View this product'}).click();
  await ready(sk,'Rose Hall');
  await sk.locator('.standalone-product .branch-stock').first().waitFor();
  assert.equal(await sk.locator('.standalone-product h1').innerText(),title);
  assert.equal(new URL(sk.url()).searchParams.get('viewStore'),'2');
  await pictures(sk,'.standalone-product-image img');
  await save(sk,'rose-hall-product');
  await sk.goBack();
  await ready(sk,'Skeldon');
  await sk.goBack();
  await ready(sk,'Skeldon');
  await sk.locator('.standalone-product').waitFor();
  await pictures(sk,'.standalone-product-image img');
  await rh.reload();
  await ready(rh,'Rose Hall');
  console.log('Store picker, history, shared tabs, reload and product detail passed.');
  for(const [page,name] of [[sk,'Skeldon'],[rh,'Rose Hall']]){
    const id=name==='Skeldon'?1:2;
    const go=async slug=>{
      await page.goto(origin+'/shop/services/'+slug+'?storeId='+id);
      await ready(page,name);
      assert.ok(await page.locator('.service-heading h1').isVisible());
    };
    await go('custom-t-shirts');
    await page.locator('.shirt-catalog-preview img').first().waitFor();
    await pictures(page,'.shirt-catalog-preview img',8);
    const shirtCards=page.locator('.shirt-browser .product-card');
    await shirtCards.locator('.branch-stock').first().waitFor();
    assert.ok(await shirtCards.evaluateAll(cards=>cards.every(card=>
      !card.querySelector('.out-of-stock-watermark')||card.querySelector('.branch-stock[data-state="out"]'))));
    await captureTop(page,'shirts-'+id,1290);
    await page.getByRole('searchbox',{name:'Find a shirt'}).fill('polo');
    await page.locator('.shirt-browser .product-open').first().click();
    await page.locator('.shirt-designer').waitFor();
    await ready(page,name);
    await go('sublimation');
    await page.getByRole('searchbox',{name:'Find a custom item'}).or(page.locator('.service-catalog input[type=search]')).first().fill('cup');
    await pictures(page,'.service-product-photo img',2);
    await captureTop(page,'sublimation-'+id,1190);
    await page.locator('.service-card-open').first().click();
    await page.locator('.service-item-dialog').waitFor();
    await pictures(page,'.service-detail-main-photo img');
    await page.getByRole('button',{name:'Close item details'}).click();
    await go('laser-engraving');
    await page.locator('.plaque-variant-photo img').first().waitFor();
    await pictures(page,'.plaque-variant-photo img',1);
    await captureTop(page,'laser-'+id,1190);
    await go('embroidery');
    await page.locator('.shirt-catalog-preview img').first().waitFor();
    await pictures(page,'.shirt-catalog-preview img',4);
    await page.locator('.service-heading img').evaluateAll(images=>Promise.all(images.map(photo=>photo.decode())));
    assert.ok(await page.locator('.store-enquiry').isVisible());
    await page.getByRole('searchbox',{name:'Search products and services'}).fill('coffee mug');
    await page.locator('#search-options button').filter({hasText:/coffee mug/i}).first().click();
    await pictures(page,'.service-detail-main-photo img');
    assert.ok(await page.locator('.service-item-dialog').isVisible());
    await page.getByRole('button',{name:'Close item details'}).click();
    await page.goto(origin+'/shop/?storeId='+id+'#made');
    await ready(page,name);
    if(await page.locator('.custom-examples').count()){
      await pictures(page,'.custom-examples img');
      await save(page,'custom-items-'+id,null,true);
      await page.locator('.custom-examples button').first().click();
      await page.locator('.service-item-dialog').waitFor();
      await pictures(page,'.service-detail-main-photo img');
    }
    console.log(name+' shirt photos, designer, sublimation, gallery, laser plaques, embroidery and search passed.');
  }
  assert.deepEqual(issues,[]);
}finally{
  if(issues.length)console.error(issues.slice(0,8));
  await browser.close();
}
