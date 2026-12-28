// Standalone browser fixture. No store, network or account credentials required.
import assert from 'node:assert/strict';
import {createRequire} from 'node:module';
import {fileURLToPath} from 'node:url';

const {chromium}=createRequire(import.meta.url)('playwright');
const browser=await chromium.launch({executablePath:process.env.CHROME_PATH || undefined});
try {
  const page=await browser.newPage();
  page.setDefaultTimeout(4000);
  const alerts=[];
  page.on('dialog',async dialog=>{alerts.push(dialog.message());await dialog.accept();});
  await page.setContent(`<div id="workspace"></div><button id="newCustomOrder"></button>
    <section id="customOrderIntake"><div id="customOrderStep"></div>
    <div id="customOrderMessage"></div><div id="customOrderActions"></div></section>`);
  await page.addScriptTag({path:fileURLToPath(new URL('../src/mobile-web/custom-order-intake.js',import.meta.url))});
  await page.evaluate(()=>{
    initializeCustomOrderIntake({permissions:[],canLookup:false,request:async (_,body)=>{
      switch(body.action) {
        case 'CUSTOMERS':return {customers:[{customerId:12,name:'Trade',phone:'5550101'}]};
        case 'SEARCH':return {items:body.customerId===12?[{id:1,source:'CATALOG',name:'Polo'}]:[]};
        case 'VARIANTS':return {item:{hasVariants:true},variants:body.customerId===12?
          [{id:21,label:'Black',price:10},{id:22,label:'Navy',price:10}]:[]};
        case 'PRINT':return {materials:[],presets:[],placements:[]};
        case 'QUOTE':return body.draft.units.length*10;
        case 'CHECK_ITEMS':return body.draft.units.map(u=>u.variantId===22 || body.draft.customer?.id===12);
        default:throw Error(body.action);
      }
    }});
  });
  const click=async action=>page.locator('[data-intake="'+action+'"]').first().click();
  await click('customer');
  await page.fill('#intakeCustomerQuery','Trade');
  await click('select-customer');
  await page.locator('[data-value="add"]').last().click();
  await page.fill('#intakeQuery','Polo');
  await click('select-item');
  await page.locator('[data-quantity]').first().fill('2');
  await page.locator('[data-quantity]').last().fill('1');
  await click('from-variants');
  await click('apply');
  await click('add-cart');
  await click('customer');
  await click('clear-account');
  await page.locator('[data-value="cart"]').first().click();
  await page.getByText('G$10',{exact:true}).first().waitFor();
  assert.match(alerts.join(' '),/Black/);
  assert.doesNotMatch(alerts.join(' '),/Navy/);
  assert.doesNotMatch(await page.locator('#customOrderStep').innerText(),/Black/);
  console.log('Deckers Orders customer selection, variant removal and totals passed.');
} finally {
  await browser.close();
}
