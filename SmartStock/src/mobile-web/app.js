const API=`${location.origin}/api/v1`;let csrf='',permissions=[],mode='',kind='',editing=null,imageRef='',imageFile=null,bootstrap=null,customState=null;
const $=s=>document.querySelector(s),$$=s=>[...document.querySelectorAll(s)];const screens=['activation','login','home','kind','search','editor','spoils'];
function show(id){screens.forEach(x=>$('#'+x).classList.toggle('hidden',x!==id));$('#logout').classList.toggle('hidden',!csrf)}
function note(text,error=false){const n=$('#message');n.textContent=text;n.className='message'+(error?' error':'');n.classList.toggle('hidden',!text)}
async function call(path,body={},mutate=false,key=null){if(path==='/custom/save'&&body?.item){const form=new FormData($('#itemForm'));body.item.templateWidth=val(form,'templateWidth')?num(form,'templateWidth'):null;body.item.templateHeight=val(form,'templateHeight')?num(form,'templateHeight'):null;body.item.templateUnit=body.item.templateWidth?val(form,'templateUnit'):(body.action==='SAVE_ITEM'?'IN':null);if(body.action==='SAVE_ITEM'){body.item.sellInPos=val(form,'sellInPos')==='true';body.item.templateUsesOrderArea=val(form,'templateUsesOrderArea')==='true'}}if(path==='/custom/save'&&body?.variant){const form=new FormData($('#itemForm'));body.variant.templateWidth=val(form,'templateWidth')?num(form,'templateWidth'):null;body.variant.templateHeight=val(form,'templateHeight')?num(form,'templateHeight'):null;body.variant.templateUnit=body.variant.templateWidth?val(form,'templateUnit'):null;body.variant.templateUsesOrderArea=val(form,'templateUsesOrderArea')==='inherit'?null:val(form,'templateUsesOrderArea')==='true'}return request(path,body,mutate,key)}
// Retain the key for uncertain saves so retries cannot create duplicate items.
const pendingSaves=new Map();
async function request(path,body,mutate,key){
 const payload=JSON.stringify(body),save=!!key,fingerprint=path+'\n'+payload;
 if(save){key=pendingSaves.get(fingerprint)||key;pendingSaves.set(fingerprint,key)}
 const headers={'Content-Type':'application/json'};
 if(mutate&&csrf)headers['X-CSRF-Token']=csrf;
 if(key)headers['Idempotency-Key']=key;
 const timeoutMs=path==='/images/upload'?90000:mutate?60000:15000;
 for(let attempt=0;attempt<(save?2:1);attempt++){
  const controller=new AbortController(),timer=setTimeout(()=>controller.abort(),timeoutMs);
  let response,json;
  try{
   response=await fetch(API+path,{method:'POST',credentials:'include',headers,body:payload,signal:controller.signal});
   json=await response.json();
  }catch(error){
   if(save&&attempt===0)continue;
   throw new Error(controller.signal.aborted
    ?'The register took too long to respond. Your form is still here; try again.'
    :'The connection to the register was interrupted. Stay on the store Wi-Fi and try again. Your form is still here.');
  }finally{clearTimeout(timer)}
  if(!response.ok||!json.ok){
   if(save)pendingSaves.delete(fingerprint);
   const error=new Error(json.error?.message||`Request failed (${response.status})`);
   error.code=json.error?.code;error.status=response.status;throw error;
  }
  if(save)pendingSaves.delete(fingerprint);
  return json.data;
 }
}
function can(...p){return p.some(x=>permissions.includes(x))}function requiredLabel(label,required){return `${esc(label)}${required?' <span class="required-marker" aria-hidden="true">*</span>':''}`}function input(name,label,type='text',value='',extra=''){const required=/(^|\s)required(\s|$)/.test(extra);return `<label>${requiredLabel(label,required)}<input name="${name}" type="${type}" value="${esc(value??'')}" ${extra}></label>`}function area(name,label,value=''){return `<label>${esc(label)}<textarea name="${name}">${esc(value??'')}</textarea></label>`}function select(name,label,values,current='',required=false){return `<label>${requiredLabel(label,required)}<select name="${name}" ${required?'required':''}>${values.map(v=>`<option value="${esc(v.value??v)}" ${(v.value??v)==current?'selected':''}>${esc(v.name??v)}</option>`).join('')}</select></label>`}function lookupOption(value){const name=String(value?.name??value??'').trim();return name?`<option value="${esc(name)}" label="${esc(name)}">${esc(name)}</option>`:''}function lookup(name,label,values,current='',required=false){return `<label>${requiredLabel(label,required)}<span class="lookup-field" style="display:grid;grid-template-columns:minmax(0,1fr) auto;gap:7px"><input name="${name}" list="${name}Options" value="${esc(current??'')}" autocomplete="off" style="min-width:0" ${required?'required':''}><button type="button" class="lookup-options secondary" data-target="${name}" aria-label="Show existing ${esc(label)} options" style="padding:10px 13px;border-radius:10px">▼</button></span><datalist id="${name}Options">${values.map(lookupOption).join('')}</datalist></label>`}function esc(v){return String(v).replace(/[&<>"']/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]))}function val(fd,k){return String(fd.get(k)||'').trim()}function num(fd,k,def=0){const v=val(fd,k);return v===''?def:Number(v)}function lines(v){return String(v||'').split(/\r?\n/).map(x=>x.trim()).filter(Boolean)}function lookupId(rows,name,label){const text=String(name||'').trim();if(!text)return null;const found=(rows||[]).find(x=>String(x.name||'').trim().toLowerCase()===text.toLowerCase());if(!found)throw new Error(`Select an existing ${label} from the list.`);return Number(found.id)}function selectedCategoryId(value){return value??bootstrap?.departments?.[0]?.id??''}function itemTypesFor(categoryId){return (bootstrap?.itemTypes||[]).filter(x=>String(x.category_id??x.categoryId)===String(categoryId))}function refreshItemTypes(){const category=$('#itemForm [name="categoryId"]'),list=$('#itemTypeNameOptions, #itemTypeOptions');if(!category||!list)return;list.innerHTML=itemTypesFor(category.value).map(lookupOption).join('')}function cachedBootstrap(){try{return JSON.parse(sessionStorage.getItem('smartstock.itemBootstrap')||'null')}catch{return null}}function rememberBootstrap(value){bootstrap=value;try{sessionStorage.setItem('smartstock.itemBootstrap',JSON.stringify(value))}catch{}return value}async function loadBootstrap(){return rememberBootstrap(await call('/bootstrap'))}function addLookup(list,name,extra={}){name=String(name||'').trim();if(!name||list.some(x=>String(x.name||'').trim().toLowerCase()===name.toLowerCase()&&(!extra.categoryId||String(x.categoryId??x.category_id)===String(extra.categoryId))))return;list.push({id:null,name,...extra});list.sort((a,b)=>String(a.name).localeCompare(String(b.name)))}function rememberSavedLookups(f){const categoryId=Number(val(f,'categoryId'));if(kind==='product'){addLookup(bootstrap.itemTypes,val(f,'itemTypeName'),{categoryId});addLookup(bootstrap.brands,val(f,'brandName'));addLookup(bootstrap.shelves,val(f,'shelfName'));addLookup(bootstrap.shelves,val(f,'storageShelfName'))}else if(kind==='custom'){addLookup(bootstrap.itemTypes,val(f,'itemType'),{categoryId});addLookup(bootstrap.brands,val(f,'brand'))}rememberBootstrap(bootstrap)}
function barcodeInput(name,label,value=''){return `<div class="barcode-field"><label>${label}<input name="${name}" value="${esc(value??'')}" inputmode="numeric"></label><button type="button" class="secondary scan-barcode" data-target="${name}">Scan</button></div>`}function barcodeArea(name,label,value=[]){return `<div class="barcode-field barcode-field-wide"><label>${label}<textarea name="${name}">${esc((value||[]).join('\n'))}</textarea></label><button type="button" class="secondary scan-barcode" data-target="${name}" data-append="true">Scan</button></div>`}
const LAST_PRODUCT_DETAILS_KEY='smartstock.lastSavedProductDetails';
function lastSavedProductDetails(){try{return JSON.parse(localStorage.getItem(LAST_PRODUCT_DETAILS_KEY)||'null')}catch{return null}}
function rememberLastSavedProductDetails(f){const details={categoryId:Number(val(f,'categoryId')),itemTypeName:val(f,'itemTypeName'),brandName:val(f,'brandName'),shelfName:val(f,'shelfName')};try{localStorage.setItem(LAST_PRODUCT_DETAILS_KEY,JSON.stringify(details))}catch{}}
function applyLastSavedProductDetails(){const details=lastSavedProductDetails();if(!details||kind!=='product'||editing)return;const category=$('#itemForm [name="categoryId"]'),itemType=$('#itemForm [name="itemTypeName"]'),brand=$('#itemForm [name="brandName"]'),shelf=$('#itemForm [name="shelfName"]');if(!category||!itemType||!brand||!shelf)return;const departmentExists=(bootstrap?.departments||[]).some(x=>String(x.id)===String(details.categoryId));if(!departmentExists){note('The department from the last saved item is no longer available.',true);return}category.value=String(details.categoryId);refreshItemTypes();itemType.value=details.itemTypeName||'';brand.value=details.brandName||'';shelf.value=details.shelfName||'';note('Department, item type, brand, and sales shelf were filled from the last saved item.')}
function designReturn(){if(sessionStorage.getItem('smartstockOrders')){sessionStorage.removeItem('smartstockOrders');location.assign('/orders.html');return true}if(sessionStorage.getItem('smartstockSpoils')){sessionStorage.removeItem('smartstockSpoils');openSpoils();return true}const id=sessionStorage.getItem('smartstockDesignOrder');if(id&&/^[0-9]+$/.test(id)){sessionStorage.removeItem('smartstockDesignOrder');location.assign(`/design.html?orderId=${encodeURIComponent(id)}`);return true}return false}
async function activate(){const params=new URLSearchParams(location.search),token=params.get('activate'),designOrder=params.get('designOrder');if(params.get('orders')==='1')sessionStorage.setItem('smartstockOrders','1');if(params.get('spoils')==='1')sessionStorage.setItem('smartstockSpoils','1');if(designOrder&&/^[0-9]+$/.test(designOrder))sessionStorage.setItem('smartstockDesignOrder',designOrder);if(!token)return false;await call('/activate',{token});history.replaceState({},'',location.pathname);return true}
async function resume(){try{const s=await call('/session');csrf=s.csrfToken;permissions=s.permissions||[];const cached=cachedBootstrap();if(cached){bootstrap=cached;filterChoices();show('home');loadBootstrap().then(filterChoices).catch(()=>{});return 'home'}await loadBootstrap();filterChoices();show('home');return 'home'}catch(e){if(['LOGIN_REQUIRED','SESSION_INVALID','SESSION_EXPIRED'].includes(e.code))return 'login';if(['ACTIVATION_REQUIRED','DEVICE_REQUIRED','DEVICE_REVOKED'].includes(e.code))return 'activation';throw e}}
function filterChoices(){
 const apps=bootstrap?.deviceApps;
 const allowed=key=>!Array.isArray(apps)||apps.includes(key);
 const canManageCustom=can('MANAGE_CUSTOM_ORDER_ITEMS','CUSTOM_ORDER_ITEMS','MANAGE_CUSTOM_ORDERS');
 const spoil=$('#openSpoils');
 if(spoil)spoil.classList.toggle('hidden',!allowed('CUSTOM_ORDER_SPOILS')||!can('RECORD_CUSTOM_ORDER_SPOILS','REVERSE_CUSTOM_ORDER_SPOILS','MANAGE_CUSTOM_ORDERS'));
 $('[data-go="new"]').classList.toggle('hidden',!allowed('MOBILE_ITEMS')||!(can('NEW_ITEM')||canManageCustom));
 $('[data-go="edit"]').classList.toggle('hidden',!allowed('EDIT_ITEMS')||!(can('EDIT_ITEM')||canManageCustom));
 $$('[data-go="variants"]').forEach(button=>button.classList.toggle('hidden',!allowed('MOBILE_ITEMS')||!canManageCustom));
 $$('[data-kind="product"]').forEach(button=>button.classList.toggle('hidden',!can(mode==='new'?'NEW_ITEM':'EDIT_ITEM')));
 $$('[data-kind="custom"],[data-searchkind="custom"]').forEach(button=>button.classList.toggle('hidden',!canManageCustom));
 if(Array.isArray(apps)){
  for(const [path,key] of [['/inventory.html','INVENTORY'],['/edit-items.html','EDIT_ITEMS'],['/background-remover.html','IMAGE_STUDIO']]){
   $$(`a[href="${path}"]`).forEach(link=>link.hidden=!allowed(key));
  }
 }
}
async function boot(){note('');try{const activated=await activate(),next=await resume();if(next==='home'){if(!designReturn())newItemEntry();return}show(activated?'login':next);if(next==='activation')$('#startupStatus').textContent='Scan a current activation QR code to connect this browser.'}catch(e){note(e.message,true);show('activation');$('#startupStatus').textContent='Could not connect to the SmartStock mobile API. Reload this page to try again.'}}
$('#loginForm').onsubmit=async e=>{e.preventDefault();note('Signing in…');const f=new FormData(e.target);try{const d=await call('/login',{identifier:val(f,'identifier'),secret:val(f,'secret')});csrf=d.csrfToken;permissions=d.permissions||[];await loadBootstrap();filterChoices();note('');show('home');designReturn();newItemEntry()}catch(x){note(x.message,true)}};
$('#logout').onclick=async()=>{try{await call('/logout')}catch{}csrf='';permissions=[];show('login')};
$$('.back').forEach(button=>button.onclick=()=>show('home'));
$$('[data-go]').forEach(button=>button.onclick=()=>{
 mode=button.dataset.go;
 filterChoices();
 if(mode==='new'){
  show('kind');
  return;
 }
 const addingVariants=mode==='variants';
 if(addingVariants)kind='custom';
 const fromItemType=Boolean(button.closest('#kind'));
 $('#search .back').onclick=()=>{
  if(fromItemType){
   mode='new';
   filterChoices();
  }
  show(fromItemType?'kind':'home');
 };
 $('.tabs').classList.toggle('hidden',addingVariants);
 $('#results').innerHTML='';
 $('#searchForm input').value='';
 $('#searchForm input').placeholder=addingVariants?'Search custom items with variants enabled':'';
 show('search');
});
$('#editorBack').onclick=()=>show(mode==='edit'||mode==='variants'?'search':'kind');
$$('[data-kind]').forEach(b=>b.onclick=()=>openEditor(b.dataset.kind,null));$$('[data-searchkind]').forEach(b=>b.onclick=()=>{kind=b.dataset.searchkind;$('#searchForm').requestSubmit()});kind='product';
$('#searchForm').onsubmit=async e=>{e.preventDefault();note('Searching…');const q=val(new FormData(e.target),'query');try{let items;if(mode==='variants'){customState=(await call('/custom/state')).state;items=(customState.items||[]).filter(item=>!item.archived).filter(item=>item.hasVariants&&JSON.stringify(item).toLowerCase().includes(q.toLowerCase()))}else if(kind==='product'){items=(await call('/products/search',{query:q})).products}else{customState=(await call('/custom/state')).state;items=[];(customState.items||[]).filter(item=>!item.archived).forEach(item=>{if(JSON.stringify(item).toLowerCase().includes(q.toLowerCase()))items.push(item);if(item.hasVariants){if(!document.body.classList.contains('edit-items'))items.push({_newVariant:true,itemId:item.itemId,name:`Add variant to ${item.name}`,parent:item});(item.variants||[]).filter(v=>JSON.stringify(v).toLowerCase().includes(q.toLowerCase())).forEach(v=>items.push({...v,_variant:true,parent:item}))}})}$('#results').innerHTML=items.map((x,i)=>`<button class="result" data-result="${i}">${esc(x._variant?`${x.parent.name} / ${x.name}`:x.name)}<small>${esc(mode==='variants'?`${(x.variants||[]).length} existing variants · Select item`:x._newVariant?'New variant':x.sku||x.barcode||x.productType||'')}</small></button>`).join('')||`<p>${mode==='variants'?'No matching custom items with variants enabled.':'No matching items.'}</p>`;$$('[data-result]').forEach(b=>b.onclick=()=>{const x=items[Number(b.dataset.result)];if(mode==='variants')openEditor('variant',{itemId:x.itemId,parent:x});else openEditor(x._variant||x._newVariant?'variant':kind,x._newVariant?{itemId:x.itemId,parent:x.parent}:x)});note('')}catch(x){note(x.message,true)}};
function openEditor(k,item){kind=k;editing=item;imageRef=item?.imageUrl||'';imageFile=null;const editingExisting=k==='variant'?!!item?.variantId:!!item;$('#editorTitle').textContent=k==='variant'?`${item?.variantId?'Edit':'New'} Custom Variant`:`${item?'Edit':'New'} ${k==='product'?'Inventory Product':'Custom Item'}`;$('#fields').innerHTML=k==='product'?productFields(item):k==='variant'?variantFields(item):customFields(item)+heatingFields(item);wireHeatingFields();prepareItemForm();$('#save').textContent='Save item';$('#saveAndNew').classList.toggle('hidden',editingExisting);$('#saveAndPrint').classList.toggle('hidden',editingExisting);$('#useLastSaved').classList.toggle('hidden',editingExisting||k!=='product'||!lastSavedProductDetails());$('#generateBarcode').classList.remove('hidden');$('#photoLegend').innerHTML=`Product photo${k==='product'?' <span class="required-marker" aria-hidden="true">*</span>':''}`;renderPreview();show('editor')}
const HEATING_PRESET_COUNT = 4;
function heatingFields(item) {
 if (!item?.isSublimation) return '';
 const saved = item.heatingPresets ?? [item.heatingSettings];
 const machines = [{value:'',name:'Select machine'},{value:'HEAT_PRESS_3D',name:'3D heat press'},
  {value:'AUTOMATIC_HEAT_PRESS',name:'Automatic heat press'},{value:'MANUAL_HEAT_PRESS',name:'Manual heat press'},
  {value:'OVEN',name:'Oven'}];
 const wraps = [{value:'',name:'Select wrap'},{value:'SHRINK_WRAP',name:'Shrink wrap'},
  {value:'MUG_CLAMP',name:'Mug clamp'},{value:'VACUUM',name:'Vacuum'}];
 const pressures = [{value:'',name:'Select pressure'},{value:'KG',name:'kg'},{value:'LOW',name:'Low'},
  {value:'MEDIUM',name:'Medium'},{value:'HIGH',name:'High'}];
 const units = [{value:'C',name:'°C'},{value:'F',name:'°F'}];
 const presets = Array.from({length:HEATING_PRESET_COUNT}, (_, index) => {
  const preset = saved[index] || {};
  return `<details data-heating-preset="${index}"${index === 0 ? ' open' : ''}><summary>Preset ${index + 1}</summary>`
   + select('heatingMachine'+index, 'Machine', machines, preset.machine)
   + select('heatingWrap'+index, 'Wrap', wraps, preset.wrap)
   + input('heatingTime'+index, 'Heating time (seconds)', 'number', preset.timeSeconds, 'step="any"')
   + select('heatingPressure'+index, 'Pressure', pressures, preset.pressure)
   + input('heatingPressureKg'+index, 'Pressure (kg)', 'number', preset.pressureKg, 'step="any"')
   + input('heatingTemperature'+index, 'Temperature', 'number', preset.temperature, 'step="any"')
   + select('heatingUnit'+index, 'Temperature unit', units, preset.temperatureUnit || 'C') + '</details>';
 });
 return '<fieldset><legend>Heating Settings</legend>' + presets.join('') + '</fieldset>';
}
function updateCustomRequirements(form) {
 const fields=form.elements;
 const area=fields.pricingType.value==='AREA';
 const required={
  categoryId:true,
  fixedPrice:fields.hasVariants.value==='false'&&(area||fields.pricingType.value==='FIXED'),
  maxWidth:area,maxLength:area,
  templateWidth:!!fields.templateHeight.value,templateHeight:!!fields.templateWidth.value
 };
 for(const [name,needed] of Object.entries(required)){
  const field=fields.namedItem(name);
  field.required=needed;
  const label=field.closest('label');
  let marker=label.querySelector('.required-marker');
  if(!marker){
   const title=document.createElement('span');
   title.append(label.firstChild);
   marker=document.createElement('span');
   marker.className='required-marker';
   marker.setAttribute('aria-hidden','true');
   marker.textContent=' *';
   title.append(marker);
   label.prepend(title);
  }
  marker.hidden=!needed;
 }
}
function markItemError(field,message) {
 const label=field.closest('label');
 let error=label.querySelector('.item-field-error');
 if(!message){
  if(error){error.remove();field.removeAttribute('aria-invalid');field.removeAttribute('aria-describedby')}
  return;
 }
 if(!error){
  error=document.createElement('span');
  error.className='item-field-error';
  error.id='error-'+field.name;
  label.append(error);
  field.setAttribute('aria-invalid','true');
  field.setAttribute('aria-describedby',error.id);
 }
 error.textContent=message;
}
function focusItemError(field){
 const section=field.closest('details');
 if(section)section.open=true;
 field.focus({preventScroll:true});
 field.closest('label').scrollIntoView({block:'center'});
}
function validateCustomItem(form,focus){
 updateCustomRequirements(form);
 const fields=form.elements;
 const missing={
  name:'Enter the item name.',categoryId:'Choose a department.',itemType:'Enter or select an item type.',
  brand:'Enter or select a brand.',fixedPrice:'Enter the price for this item.',
  maxWidth:'Enter the maximum width for area pricing.',maxLength:'Enter the maximum length for area pricing.',
  templateWidth:'Enter the template width or clear the template height.',
  templateHeight:'Enter the template height or clear the template width.'
 };
 let first=null;
 for(const field of form.querySelectorAll('#fields input, #fields select, #fields textarea')){
  if(!field.willValidate)continue;
  const name=field.name;
  let message='';
  if(field.validity.badInput)message='Enter a number.';
  else if(field.required&&!field.value.trim())message=missing[name]||'Complete this field.';
  else if((name==='maxWidth'||name==='maxLength')&&field.required&&field.valueAsNumber<=0)
   message='Area pricing requires a value greater than zero.';
  else if((name==='templateWidth'||name==='templateHeight')&&field.valueAsNumber>10000)
   message='Use a template dimension of 10,000 or less.';
  else if(name==='templateUsesOrderArea'&&field.value==='true'&&fields.pricingType.value!=='AREA')
   message='Choose No here or change Pricing type to AREA.';
  else if(!field.validity.valid)message=field.validationMessage;
  if(field.dataset.serverError&&!focus)continue;
  delete field.dataset.serverError;
  markItemError(field,message);
  if(message&&!first)first=field;
 }
 if(first&&focus)focusItemError(first);
 return !first;
}
function prepareItemForm(){
 const form=$('#itemForm');
 form.noValidate=kind==='custom';
 delete form.dataset.showErrors;
 if(kind==='custom')updateCustomRequirements(form);
}
function refreshCustomErrors(event){
 const form=$('#itemForm');
 if(kind!=='custom')return;
 delete event.target.dataset.serverError;
 if(form.dataset.showErrors)validateCustomItem(form,false);
 else updateCustomRequirements(form);
}
$('#fields').addEventListener('input',refreshCustomErrors);
$('#fields').addEventListener('change',refreshCustomErrors);
function showItemSaveError(error){
 const field=kind==='custom'&&error.code==='CUSTOM_ITEM_NAME_EXISTS'?'name':
  kind==='custom'&&error.code==='BARCODE_EXISTS'?'barcode':null;
 if(field){
  const input=$('#itemForm').elements.namedItem(field);
  input.dataset.serverError='true';
  markItemError(input,error.message);
  focusItemError(input);
 }else{
  note(error.message,true);
  $('#message').scrollIntoView({block:'center'});
 }
}
function wireHeatingFields() {
 $$('[data-heating-preset]').forEach(section => {
  const index = section.dataset.heatingPreset;
  const mode = section.querySelector(`[name="heatingPressure${index}"]`);
  const kg = section.querySelector(`[name="heatingPressureKg${index}"]`);
  const update = () => {
   kg.disabled = mode.value !== 'KG';
   kg.closest('label').classList.toggle('hidden', kg.disabled);
  };
  mode.onchange = update;
  section.addEventListener('invalid', () => { section.open = true; }, true);
  update();
 });
}
function readHeatingPreset(form, index) {
 const machine = val(form, 'heatingMachine'+index), wrap = val(form, 'heatingWrap'+index);
 const time = val(form, 'heatingTime'+index), pressure = val(form, 'heatingPressure'+index);
 const temperature = val(form, 'heatingTemperature'+index);
 if (!machine && !wrap && !time && !pressure && !temperature) return null;
 if (!Number.isInteger(Number(time)) || Number(time) <= 0 || Number(time) > 2147483647) {
  throw new Error('Enter a positive heating time in whole seconds.');
 }
 if (!pressure) throw new Error('Choose a pressure setting.');
 const pressureKg = pressure === 'KG' ? Number(val(form, 'heatingPressureKg'+index)) : null;
 if (pressure === 'KG' && !(pressureKg > 0)) throw new Error('Enter a positive pressure in kg.');
 if (!(Number(temperature) > 0)) throw new Error('Enter a positive temperature.');
 return {machine: machine || null, wrap: wrap || null, timeSeconds: Number(time), pressure,
  pressureKg, temperature: Number(temperature), temperatureUnit: val(form, 'heatingUnit'+index)};
}
function readHeatingPresets(form) {
 return Array.from({length:HEATING_PRESET_COUNT}, (_, index) => {
  try {
   return readHeatingPreset(form, index);
  } catch (error) {
   $(`[data-heating-preset="${index}"]`).open = true;
   throw new Error(`Heating preset ${index + 1} — ${error.message}`);
  }
 });
}
function productFields(p){const isNew=!p;p=p||{};const categoryId=selectedCategoryId(p.categoryId),editableQty=isNew||can('MANUAL_ADJUSTMENT'),types=itemTypesFor(categoryId),costRequired=!isNew||bootstrap?.requireCostPriceOnNewItem!==false;return input('name','Name','text',p.name,'required')+input('size','Size','text',p.size)+input('color','Color','text',p.color)+input('flavor','Flavor','text',p.flavor)+input('sku','SKU','text',p.sku)+barcodeInput('barcode','Primary barcode',p.barcode)+area('description','Description',p.description)+input('costPrice','Cost price','number',p.costPrice,'min="0" step="0.01"'+(costRequired?' required':''))+input('price','Selling price','number',p.price,'min="0" step="0.01" required')+select('productType','Product type',['INVENTORY','SERVICE','NON_INVENTORY'],p.productType||'INVENTORY')+input('quantity','Quantity','number',p.quantity||0,editableQty?'step="1"':'disabled')+input('reorderLevel','Reorder level','number',p.reorderLevel||0,'min="0" step="1"')+select('categoryId','Department',(bootstrap?.departments||[]).map(x=>({value:x.id,name:x.name})),categoryId,true)+lookup('vendorName','Vendor',bootstrap?.vendors||[],p.vendorName)+lookup('itemTypeName','Item type',types,p.itemTypeName,true)+lookup('brandName','Brand',bootstrap?.brands||[],p.brandName,true)+lookup('shelfName','Sales shelf',bootstrap?.shelves||[],p.shelfName,true)+lookup('storageShelfName','Storage shelf',bootstrap?.shelves||[],p.storageShelfName)+barcodeArea('additionalBarcodes','Additional barcodes, one per line',p.additionalBarcodes)}
function customFields(p){p=p||{};const categoryId=selectedCategoryId(p.categoryId),types=itemTypesFor(categoryId);return input('name','Name','text',p.name,'required')+select('categoryId','Department',(bootstrap?.departments||[]).map(x=>({value:x.id,name:x.name})),categoryId)+lookup('itemType','Item Type',types,p.itemType,true)+'<p class="field-help">Set Item Type on the main item. All its variants inherit this value.</p>'+input('size','Size','text',p.size)+input('color','Color','text',p.color)+barcodeInput('barcode','Primary barcode',p.barcode)+area('description','Description',p.description)+select('productType','Product type',['INVENTORY','SERVICE','NON_INVENTORY'],p.productType||'INVENTORY')+select('pricingType','Pricing type',['VARIABLE','FIXED','AREA'],p.pricingType||'VARIABLE')+input('fixedPrice','Fixed / area price','number',p.fixedPrice,'min="0" step="0.01"')+select('areaPriceUnit','Area price unit',['SQ_FT','SQ_IN','SQ_YD','SQ_M','SQ_CM'],p.areaPriceUnit||'SQ_FT')+select('dimensionUnit','Dimension unit',['IN','FT','YD','M','CM'],p.dimensionUnit||'IN')+input('maxWidth','Maximum width','number',p.maxWidth,'min="0" step="0.01"')+input('maxLength','Maximum length','number',p.maxLength,'min="0" step="0.01"')+input('templateWidth','Template width','number',p.templateWidth,'min="0.001" step="0.001"')+input('templateHeight','Template height','number',p.templateHeight,'min="0.001" step="0.001"')+select('templateUnit','Template unit',['IN','FT','YD','CM','M'],p.templateUnit||'IN')+select('templateUsesOrderArea','Size design from order measurements for area pricing',[{value:'false',name:'No'},{value:'true',name:'Yes'}],String(p.templateUsesOrderArea||false))+select('hasVariants','Has variants',[{value:'false',name:'No'},{value:'true',name:'Yes'}],String(p.hasVariants||false))+select('sellInPos','Sell in normal POS (without printing)',[{value:'false',name:'No'},{value:'true',name:'Yes'}],String(p.sellInPos||false))+input('quantity','Quantity','number',p.quantity||0,'min="0" step="0.01"')+input('reorderLevel','Reorder level','number',p.reorderLevel||0,'min="0" step="0.01"')+lookup('brand','Brand',bootstrap?.brands||[],p.brand,true)+barcodeArea('extraBarcodes','Additional barcodes, one per line',p.extraBarcodes)}
function variantFields(v={}){return input('inheritedItemType','Item Type (from main item)','text',v.parent?.itemType||'Not set','readonly')+`<p>Parent item: <b>${esc(v.parent?.name||'Custom item')}</b></p>`+input('name','Variant name','text',v.name,'required')+input('size','Size','text',v.size)+input('color','Color','text',v.color)+lookup('brand','Brand (blank inherits item)',bootstrap?.brands||[],v.brand)+barcodeInput('barcode','Primary barcode',v.barcode)+input('fixedPrice','Fixed price','number',v.fixedPrice,'min="0" step="0.01"')+input('templateWidth','Template width (blank inherits)','number',v.templateWidth,'min="0.001" step="0.001"')+input('templateHeight','Template height (blank inherits)','number',v.templateHeight,'min="0.001" step="0.001"')+select('templateUnit','Template unit',['IN','FT','YD','CM','M'],v.templateUnit||'IN')+select('templateUsesOrderArea','Area design size',[{value:'inherit',name:'Inherit item setting'},{value:'true',name:'Use order measurements'},{value:'false',name:'Use template dimensions'}],v.templateUsesOrderArea===null||v.templateUsesOrderArea===undefined?'inherit':String(v.templateUsesOrderArea))+input('quantity','Quantity','number',v.quantity||0,'min="0" step="0.01"')+input('reorderLevel','Reorder level','number',v.reorderLevel||0,'min="0" step="0.01"')+select('active','Active',[{value:'true',name:'Yes'},{value:'false',name:'No'}],String(v.active??true))+barcodeArea('extraBarcodes','Additional barcodes, one per line',v.extraBarcodes)}
$('#camera').onchange=$('#photos').onchange=e=>{imageFile=e.target.files[0]||null;if(imageFile){const u=URL.createObjectURL(imageFile);$('#preview').innerHTML=`<img alt="Selected product" src="${u}">`}};$('#removePhoto').onclick=()=>{imageFile=null;imageRef='';renderPreview()};async function renderPreview(){if(imageFile)return;if(!imageRef){$('#preview').textContent='No photo selected';return}try{if(/^https?:/.test(imageRef)){$('#preview').innerHTML=`<img alt="Existing product" src="${esc(imageRef)}">`;return}const d=await call('/images/fetch',{reference:imageRef}),binary=atob(d.bytesBase64),bytes=Uint8Array.from(binary,c=>c.charCodeAt(0)),url=URL.createObjectURL(new Blob([bytes],{type:d.contentType}));$('#preview').innerHTML=`<img alt="Existing product" src="${url}">`}catch{$('#preview').textContent='Existing photo is temporarily unavailable'}}
$('#generateBarcode').onclick=async()=>{try{const d=await call('/barcodes/generate',{},true),field=$('#itemForm [name="barcode"]');if(field)field.value=d.barcode}catch(e){note(e.message,true)}};
$('#useLastSaved').onclick=applyLastSavedProductDetails;
let scanTarget=null,scanAppend=false,scanStream=null,scanRunning=false;
$('#fields').addEventListener('click',e=>{const button=e.target.closest('.scan-barcode');if(!button)return;scanTarget=button.dataset.target;scanAppend=button.dataset.append==='true';startLiveScanner()});
$('#fields').addEventListener('click',e=>{const button=e.target.closest('.lookup-options');if(!button)return;const field=$(`#itemForm [name="${button.dataset.target}"]`);if(!field)return;field.focus();if(typeof field.showPicker==='function')try{field.showPicker()}catch{}});
$('#fields').addEventListener('change',e=>{if(e.target.matches('[name="categoryId"]'))refreshItemTypes()});
async function startLiveScanner(){if(!navigator.mediaDevices?.getUserMedia){photoScanner();return}$('#scanner').classList.remove('hidden');$('#scannerStatus').textContent='Center the barcode inside the box. It will scan automatically.';try{scanStream=await navigator.mediaDevices.getUserMedia({video:{facingMode:{ideal:'environment'},width:{ideal:1920},height:{ideal:1080}},audio:false});const video=$('#scannerVideo');video.srcObject=scanStream;await video.play();const track=scanStream.getVideoTracks()[0],caps=track.getCapabilities?.()||{};if(caps.focusMode?.includes('continuous'))await track.applyConstraints({advanced:[{focusMode:'continuous'}]}).catch(()=>{});scanRunning=true;scanLoop()}catch(e){stopLiveScanner();note('Live camera access was unavailable. Use the photo scanner instead.',true);photoScanner()}}
async function scanLoop(){if(!scanRunning)return;const video=$('#scannerVideo');if(video.readyState>=2&&!video.paused){const canvas=$('#scannerCanvas'),sw=video.videoWidth,sh=video.videoHeight,sx=Math.round(sw*.05),sy=Math.round(sh*.30),cw=Math.round(sw*.90),ch=Math.round(sh*.40),scale=Math.min(1,1400/cw);canvas.width=Math.max(1,Math.round(cw*scale));canvas.height=Math.max(1,Math.round(ch*scale));canvas.getContext('2d').drawImage(video,sx,sy,cw,ch,0,0,canvas.width,canvas.height);try{const blob=await new Promise(ok=>canvas.toBlob(ok,'image/jpeg',.88)),bytes=new Uint8Array(await blob.arrayBuffer()),d=await call('/barcodes/scan',{bytesBase64:base64(bytes)},true);applyScannedBarcode(d.barcode);stopLiveScanner();note(`Scanned ${d.barcode}`);navigator.vibrate?.(100);return}catch(e){if(e.code!=='BARCODE_NOT_FOUND')$('#scannerStatus').textContent=e.message}}setTimeout(scanLoop,650)}
function applyScannedBarcode(barcode){const field=$(`#itemForm [name="${scanTarget}"]`);if(!field)return;if(scanAppend){const existing=lines(field.value);if(!existing.includes(barcode))existing.push(barcode);field.value=existing.join('\n')}else field.value=barcode}
function stopLiveScanner() {scanRunning=false;if(scanStream)scanStream.getTracks().forEach(track=>track.stop());scanStream=null;$('#scannerVideo').srcObject=null;$('#scanner').classList.add('hidden')}
function photoScanner(){const camera=$('#barcodeCamera');camera.value='';camera.click()}
$('#closeScanner').onclick=stopLiveScanner;$('#photoScan').onclick=()=>{stopLiveScanner();photoScanner()};document.addEventListener('visibilitychange',()=>{if(document.hidden)stopLiveScanner()});
$('#barcodeCamera').onchange=async e=>{const file=e.target.files[0];if(!file||!scanTarget)return;note('Reading barcode…');try{const bytes=await jpegBytes(file,2200,.92),d=await call('/barcodes/scan',{bytesBase64:base64(bytes)},true);applyScannedBarcode(d.barcode);note(`Scanned ${d.barcode}`)}catch(x){note(x.message,true)}};
function base64(bytes){let binary='';for(let i=0;i<bytes.length;i+=32768)binary+=String.fromCharCode(...bytes.subarray(i,i+32768));return btoa(binary)}
async function jpegBytes(file,max=1200,quality=.78){const url=URL.createObjectURL(file),img=new Image();await new Promise((ok,no)=>{img.onload=ok;img.onerror=no;img.src=url});const scale=Math.min(1,max/Math.max(img.width,img.height)),c=document.createElement('canvas');c.width=Math.round(img.width*scale);c.height=Math.round(img.height*scale);c.getContext('2d').drawImage(img,0,0,c.width,c.height);URL.revokeObjectURL(url);const blob=await new Promise(ok=>c.toBlob(ok,'image/jpeg',quality));return new Uint8Array(await blob.arrayBuffer())}
async function upload(f){if(!imageFile)return imageRef;$('#uploadProgress').classList.remove('hidden');const bytes=await jpegBytes(imageFile),parent=editing?.parent||editing||{};const category=kind==='variant'?'CUSTOM_VARIANT':kind==='custom'?'CUSTOM_ITEM':'PRODUCT',d=await call('/images/upload',{category,bytesBase64:base64(bytes),productName:kind==='variant'?(parent.name||''):val(f,'name'),brand:kind==='variant'?(val(f,'brand')||parent.brand||''):val(f,kind==='product'?'brandName':'brand'),type:kind==='variant'?(parent.itemType||''):val(f,kind==='product'?'itemTypeName':'itemType'),size:kind==='product'?val(f,'size'):'',variant:kind==='variant'?val(f,'name'):''},true);imageRef=d.reference;imageFile=null;$('#uploadProgress').classList.add('hidden');return d.reference}
$('#itemForm').onsubmit=async e=>{e.preventDefault();
 if(kind==='custom'){
  note('');
  e.target.dataset.showErrors='true';
  if(!validateCustomItem(e.target,true))return;
 }
 const saveAndNew=e.submitter?.id==='saveAndNew',saveAndPrint=e.submitter?.id==='saveAndPrint',buttons=$$('#itemForm .save-actions button');buttons.forEach(b=>b.disabled=true);note(saveAndPrint?'Saving item and preparing price tag…':'Saving item…');const f=new FormData(e.target);let saved=null;try{const heating=kind==='custom'&&editing?.isSublimation?readHeatingPresets(f):null;const photo=await upload(f);if(kind==='product'&&!photo)throw new Error('A product photo is required.');const key=crypto.randomUUID();if(kind==='product'){const body={productId:editing?.productId??null,name:val(f,'name'),size:val(f,'size'),color:val(f,'color'),flavor:val(f,'flavor'),sku:val(f,'sku'),barcode:val(f,'barcode'),description:val(f,'description'),costPrice:num(f,'costPrice'),price:num(f,'price'),productType:val(f,'productType'),categoryId:Number(val(f,'categoryId')),vendorId:lookupId(bootstrap?.vendors,val(f,'vendorName'),'vendor'),imageUrl:photo,itemTypeName:val(f,'itemTypeName'),brandName:val(f,'brandName'),shelfName:val(f,'shelfName'),storageShelfName:val(f,'storageShelfName'),additionalBarcodes:lines(val(f,'additionalBarcodes')),quantity:num(f,'quantity'),reorderLevel:num(f,'reorderLevel'),expectedQuantity:editing?.quantity??null,adjustQuantity:!!editing&&can('MANUAL_ADJUSTMENT')};saved=await call('/products/save',body,true,key);rememberLastSavedProductDetails(f)}else if(kind==='variant'){const variant={variantId:editing?.variantId??null,itemId:editing.itemId,name:val(f,'name'),size:val(f,'size'),color:val(f,'color'),brand:val(f,'brand'),barcode:val(f,'barcode'),imageUrl:photo,fixedPrice:val(f,'fixedPrice')?num(f,'fixedPrice'):null,quantity:num(f,'quantity'),reorderLevel:num(f,'reorderLevel'),active:val(f,'active')==='true',extraBarcodes:lines(val(f,'extraBarcodes'))};saved=await call('/custom/save',{action:'SAVE_VARIANT',variant},true,key)}else{const item={itemId:editing?.itemId??null,name:val(f,'name'),size:val(f,'size'),color:val(f,'color'),barcode:val(f,'barcode'),description:val(f,'description'),imageUrl:photo,productType:val(f,'productType'),pricingType:val(f,'pricingType'),fixedPrice:val(f,'fixedPrice')?num(f,'fixedPrice'):null,areaPriceUnit:val(f,'areaPriceUnit'),dimensionUnit:val(f,'dimensionUnit'),maxWidth:val(f,'maxWidth')?num(f,'maxWidth'):null,maxLength:val(f,'maxLength')?num(f,'maxLength'):null,hasVariants:val(f,'hasVariants')==='true',quantity:num(f,'quantity'),reorderLevel:num(f,'reorderLevel'),active:editing?.active??true,sellInPos:val(f,'sellInPos')==='true',templateWidth:val(f,'templateWidth')?num(f,'templateWidth'):null,templateHeight:val(f,'templateHeight')?num(f,'templateHeight'):null,templateUnit:val(f,'templateUnit'),templateUsesOrderArea:val(f,'templateUsesOrderArea')==='true',categoryId:Number(val(f,'categoryId')),itemType:val(f,'itemType'),brand:val(f,'brand'),extraBarcodes:lines(val(f,'extraBarcodes'))};if(heating)item.heatingPresets=heating;saved=await call('/custom/save',{action:'SAVE_ITEM',item},true,key)}rememberSavedLookups(f);if(saveAndPrint){try{const itemId=kind==='product'?saved.productId:saved.recordId;const printed=await call('/price-tags/print',{itemType:kind,itemId},true);note(`Item saved successfully. ${printed.message}`)}catch(printError){note(`Item saved, but the price tag was not printed: ${printError.message}`,true)}show('home')}else{note('Item saved successfully.');if(saveAndNew){const next=kind==='variant'?{itemId:editing.itemId,parent:editing.parent}:null;openEditor(kind,next)}else show('home')}}catch(x){if(saved)note(`Item saved, but the next action failed: ${x.message}`,true);else showItemSaveError(x)}finally{$('#uploadProgress').classList.add('hidden');buttons.forEach(b=>b.disabled=false)}};
if(window.smartstockMobileReady)window.smartstockMobileReady();show('activation');document.addEventListener('DOMContentLoaded',boot,{once:true});

function newItemEntry(){const query=new URLSearchParams(location.search);if(query.get('new')!=='1')return;query.delete('new');history.replaceState(null,'',location.pathname+(query.toString()?'?'+query:''));const choice=document.querySelector('[data-go="new"]');if(choice&&!choice.classList.contains('hidden'))choice.click()}
