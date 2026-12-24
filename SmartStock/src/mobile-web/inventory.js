(()=>{'use strict';
const $=id=>document.getElementById(id),remote=location.pathname.startsWith('/employees/');
let csrf='',preauth='',kind='',rows=[],offset=0,version=0,timer,controls,scanVersion=0,decoder;
const esc=v=>String(v??'').replace(/[&<>"']/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
const money=v=>new Intl.NumberFormat('en-GY',{style:'currency',currency:'GYD'}).format(Number(v||0));
function note(text,error=false){$('notice').textContent=text;$('notice').classList.toggle('error',error)}
function reset(){clearPrivateItems();csrf='';preauth='';offset=0;$('count').textContent='';$('updated').textContent='';$('workspace').hidden=true;$('logout').hidden=true;$('auth').hidden=false;$('login').hidden=false;$('mfa').hidden=true;$('mfaQr').removeAttribute('src');$('mfaSecret').textContent='';}
async function call(route,body={}){
 const auth=remote&&['session','logout'].includes(route)?'auth/'+route:route;
 const response=await fetch((remote?'/employees/api/v1/':'/api/v1/')+auth,{method:'POST',credentials:'include',cache:'no-store',headers:{'Content-Type':'application/json',...(csrf?{'X-CSRF-Token':csrf}:{})},body:JSON.stringify(body)});
 let reply;try{reply=await response.json()}catch{throw new Error('The store connection is unavailable. Try again shortly.')}
 if(!response.ok||!reply.ok){if(response.status===401||response.status===403)reset();throw new Error(reply.error?.message||'The store could not complete this request.')}
 return reply.data;
}
function branding(b={}){$('company').textContent=b.name||'SmartStock';$('footerCompany').textContent=b.name||'SmartStock';$('companyDetails').textContent=[b.motto,b.address,b.phone,b.email].filter(Boolean).join(' · ');if(/^data:image\/(png|jpeg);base64,[A-Za-z0-9+/=]+$/.test(b.logo||''))$('logo').src=b.logo;}
function stock(item){if(item.product_type!=='INVENTORY')return ['service','Not tracked'];const n=Number(item.quantity);return n<=0?['out','Out of stock']:n<=Number(item.reorder)?['low',n+' · Low stock']:['',n+' in stock'];}
async function photo(item,photoIndex,thumbnail){
 const {photo}=await call('inventory/search',{kind:item.kind,photoId:item.id,photoIndex,thumbnail});
 return /^data:image\/(png|jpeg|webp|gif);base64,[A-Za-z0-9+/=]+$/.test(photo||'')?photo:'';
}
let loading=0;
const waiting=new Set();
const observer=new IntersectionObserver(entries=>{
 for(const {target,isIntersecting} of entries){
  if(isIntersecting)waiting.add(target);else waiting.delete(target);
 }
 loadVisible();
},{rootMargin:'160px'});
function clearResults(){
 observer.disconnect();waiting.clear();$('results').replaceChildren();
}
function loadVisible(){
 for(const tile of waiting){
  if(loading>=3)break;
  waiting.delete(tile);observer.unobserve(tile);
  if(!tile.isConnected)continue;
  const item=rows[Number(tile.dataset.index)];
  loading++;
  photo(item,0,true).then(src=>{
   if(!tile.isConnected)return;
   item.thumbnail=src;
   const frame=tile.querySelector('.thumb');
   if(!src){frame.textContent='Unavailable';return}
   const image=new Image();image.alt='';image.src=src;frame.replaceChildren(image);
  }).catch(()=>{tile.querySelector('.thumb').textContent='Unavailable'}).finally(()=>{loading--;loadVisible()});
 }
}
function gallery(item){
 const panel=$('detailBody').querySelector('.gallery');
 if(!item.photoCount){panel.textContent='No photo available';return}
 let current=0;
 async function show(index){
  current=index;
  panel.innerHTML='<div class="preview"></div><div class="actions"></div><small role="status">Loading photo...</small>';
  const frame=panel.querySelector('.preview'),actions=panel.querySelector('.actions'),status=panel.querySelector('small');
  const image=new Image();image.alt=item.name;
  if(index===0&&item.thumbnail){image.src=item.thumbnail;frame.append(image)}
  if(item.photoCount>1){
   const nav=document.createElement('div');
   nav.className='actions';
   nav.innerHTML='<button type="button">Previous</button><span>'+(index+1)+' / '+item.photoCount+'</span><button type="button">Next</button>';
   nav.firstChild.onclick=()=>show((current+item.photoCount-1)%item.photoCount);
   nav.lastChild.onclick=()=>show((current+1)%item.photoCount);
   frame.after(nav);
  }
  try{
   const src=await photo(item,index,false);
   if(!frame.isConnected)return;
   if(!src)throw new Error();
   image.src=src;await image.decode();
   if(!frame.isConnected)return;
   frame.replaceChildren(image);status.textContent='';
   const save=document.createElement('a');
   save.href=src;save.textContent='Save photo';
   save.download=String(item.sku||item.name).replace(/[^A-Za-z0-9_-]+/g,'-')+'-'+(index+1)+'.'+src.slice(11,src.indexOf(';'));
   const copy=document.createElement('button');copy.textContent='Copy photo';
   copy.onclick=async()=>{
    try{
     if(!navigator.clipboard?.write||typeof ClipboardItem==='undefined')throw new Error();
     const canvas=document.createElement('canvas');
     canvas.width=image.naturalWidth;canvas.height=image.naturalHeight;
     canvas.getContext('2d').drawImage(image,0,0);
     const png=new Promise((resolve,reject)=>canvas.toBlob(blob=>blob?resolve(blob):reject(new Error()),'image/png'));
     await navigator.clipboard.write([new ClipboardItem({'image/png':png})]);
     status.textContent='Photo copied.';
    }catch{status.textContent='Press and hold or right-click the photo to copy it, or use Save photo.'}
   };
   actions.append(copy,save);
  }catch{status.textContent='Photo unavailable.';if(!frame.firstChild)frame.hidden=true}
 }
 show(0);
}
function details(item){
 $('detailTitle').textContent=item.name;
 const dimension=n=>n==null?'':[n,item.dimension_unit].filter(Boolean).join(' ');
 const fields=[
  ['Type',item.kind==='product'?'Inventory':item.kind==='variant'?'Custom variant':'Custom item'],
  ['Product type',item.product_type?.replaceAll('_',' ')],['Category',item.category],
  [item.kind==='variant'?'Item Type (from main item)':'Item Type',item.item_type_name||'—'],
  ['Group',item.product_group],['Brand',item.brand],['SKU',item.sku||'—'],['Barcode',item.barcode||'—'],
  ['Other barcodes',item.extra_barcodes],['Size',item.size],['Colour',item.color],['Flavour',item.flavor],
  ['Max width',dimension(item.max_width)],['Max length',dimension(item.max_length)],
  ['Price',price(item)],['Pricing',item.pricing_type],
  ['Min. deposit',item.minimum_deposit_percent==null?'':Number(item.minimum_deposit_percent)+'%'],
  ['Sold at POS',item.sell_in_pos==null?'':item.sell_in_pos?'Yes':'No'],
  ['Stock',stock(item)[1]],['On hand',item.product_type==='INVENTORY'?item.quantity:null],
  ['Reorder level',item.product_type==='INVENTORY'?item.reorder:'Not tracked'],
  ['Sales shelf',item.sales_shelf],['Storage shelf',item.storage_shelf],
  ['Created',item.created],['Updated',item.updated],['Item ID',item.id]
 ];
 $('detailBody').innerHTML='<div class="gallery"></div><p>'+esc(item.description||'No description provided.')+'</p><dl>'+
  fields.filter(([,v])=>v!=null&&v!=='').map(([k,v])=>'<dt>'+esc(k)+'</dt><dd>'+esc(v)+'</dd>').join('')+'</dl>';
 $('detail').showModal();$('detail').scrollTop=0;gallery(item);
}
function price(item){return item.pricing_type==='VARIABLE'?'Price on request':money(item.price)+(item.pricing_type==='AREA'?' / '+(item.area_price_unit||'area'):'')}
function render(start){

 const html=rows.length?rows.slice(start).map((item,i)=>{const index=start+i;const [state,label]=stock(item);return `<button class="item" data-index="${index}"><div class="item-top"><span class="tag">${item.kind==='product'?'INVENTORY':item.kind==='variant'?'CUSTOM VARIANT':'CUSTOM ITEM'}</span><span aria-hidden="true">↗</span></div><span class="thumb">${item.photoCount?'...':'No photo'}</span><h3>${esc(item.name)}</h3><p>${esc([item.sku||item.barcode||'No code',item.size,item.color].filter(Boolean).join(' · '))}</p><p class="item-classification">Item Type: ${esc(item.item_type_name||'Not set')}${item.kind==='variant'?' · from main item':''}</p><div class="item-bottom"><span class="price">${esc(price(item))}</span><span class="stock ${state}">${esc(label)}</span></div></button>`}).join(''):'<div class="empty"><h3>No matching items</h3><p>Try a different name or barcode, or change your filters.</p></div>';
 $('results').insertAdjacentHTML('beforeend',html);
 for(let i=start;i<rows.length;i++)if(rows[i].photoCount)observer.observe($('results').children[i]);
 $('count').textContent=rows.length+' items loaded'+($('more').hidden?'':' · More available');
}
async function search(append=false){
 if(!csrf)return;clearTimeout(timer);const current=++version;
 if(!append){offset=0;rows=[];clearResults();$('more').hidden=true;}
 $('results').setAttribute('aria-busy','true');$('more').disabled=true;note('Searching your store…');
 try{const data=await call('inventory/search',{query:$('query').value,kind,stock:$('stock').value,offset});if(current!==version)return;
 rows=append?rows.concat(data.items):data.items;offset=data.nextOffset;$('more').hidden=!data.hasMore;branding(data.branding);render(rows.length-data.items.length);$('updated').textContent='Store #'+data.locationId+' · Updated '+new Date().toLocaleTimeString([],{hour:'2-digit',minute:'2-digit'});note('');
 }catch(e){if(current===version){$('more').hidden=true;clearResults();note(e.message,true);}}
 finally{if(current===version){$('results').setAttribute('aria-busy','false');$('more').disabled=false;}}
}
async function boot(){try{
 if(remote){
  try{const response=await fetch('/employees/branding',{cache:'no-store'});if(response.ok){const reply=await response.json();if(reply.ok)branding(reply.data);}}catch{}
  const health=await fetch('/employees/health',{cache:'no-store'});if(!health.ok){const reply=await health.json();throw new Error(reply.error?.message||'The store is unavailable. Try again shortly.');}
 }
 const token=new URLSearchParams(location.hash.slice(1)).get('activate');if(location.hash)history.replaceState(null,'',location.pathname);if(token)await call('activate',{token});
 const session=await call('session');csrf=session.csrfToken;if(!(session.permissions||[]).includes('VIEW_INVENTORY')){reset();throw new Error('Your account needs View Inventory permission. Ask your manager to review your role.');}
 $('auth').hidden=true;$('workspace').hidden=false;$('logout').hidden=false;await search();
 }catch(e){note(e.message,true)}}
 $('login').onsubmit=async e=>{e.preventDefault();$('loginButton').disabled=true;const secret=$('password').value;$('password').value='';note('Signing in…');try{const data=await call(remote?'auth/login':'login',{identifier:$('identifier').value.trim(),...(remote?{password:secret}:{secret})});if(data.mfaRequired){preauth=data.preauth;$('login').hidden=true;$('mfa').hidden=false;$('mfaQr').hidden=!data.qrCode;if(data.qrCode)$('mfaQr').src=data.qrCode;$('mfaSecret').textContent=data.secret||'';}else await boot();}catch(err){note(err.message,true)}finally{$('loginButton').disabled=false}};
 $('mfa').onsubmit=async e=>{e.preventDefault();const code=$('code').value;$('code').value='';try{await call('auth/verify',{preauth,code});preauth='';$('mfaQr').removeAttribute('src');$('mfaSecret').textContent='';await boot();}catch(err){reset();note(err.message,true)}};
 $('logout').onclick=async()=>{try{await call('logout');reset();note('Signed out.')}catch(e){note(e.message,true)}};
 $('retry').onclick=boot;$('refresh').onclick=()=>search();$('more').onclick=()=>search(true);
 $('query').oninput=()=>{version++;$('more').hidden=true;clearTimeout(timer);timer=setTimeout(()=>search(),250)};
 $('searchForm').onsubmit=e=>{e.preventDefault();search()};$('stock').onchange=()=>search();
 document.querySelectorAll('[data-kind]').forEach(button=>button.onclick=()=>{kind=button.dataset.kind;document.querySelectorAll('[data-kind]').forEach(b=>b.setAttribute('aria-pressed',String(b===button)));search()});
 $('results').onclick=e=>{const button=e.target.closest('[data-index]');if(!button)return;const item=rows[Number(button.dataset.index)];if(!item)return;details(item)};
 $('detail').onclose=()=>{if(!$('detail').open){$('detailBody').replaceChildren();$('detailTitle').textContent=''}};
 $('closeDetail').onclick=()=>$('detail').close();
 function stopScan(){scanVersion++;if(controls){controls.stop();controls=null;}const video=$('video');if(video.srcObject)video.srcObject.getTracks().forEach(t=>t.stop());video.srcObject=null;if($('scanner').open)$('scanner').close();}
 async function reader(){if(typeof ZXingBrowser==='undefined'){if(!decoder)decoder=new Promise((resolve,reject)=>{const script=document.createElement('script');script.src='./orders-barcode.js';script.onload=resolve;script.onerror=()=>{decoder=null;script.remove();reject(new Error('Scanner unavailable. Type the barcode in search.'))};document.head.append(script)});await decoder;}return new ZXingBrowser.BrowserMultiFormatReader(undefined,{delayBetweenScanAttempts:200})}
 function scanned(text){if(!text||text.length>300)return;stopScan();$('query').value=text;kind='';$('stock').value='';document.querySelectorAll('[data-kind]').forEach(b=>b.setAttribute('aria-pressed',String(b.dataset.kind==='')));search();}
 $('scan').onclick=async()=>{stopScan();const current=scanVersion;$('scanner').showModal();$('scanStatus').textContent='Starting rear camera…';try{if(!navigator.mediaDevices?.getUserMedia)throw new Error('Camera unavailable. Choose a photo or type the barcode in search.');const scanner=await reader();if(current!==scanVersion)return;const active=await scanner.decodeFromConstraints({video:{facingMode:{ideal:'environment'}},audio:false},$('video'),(result,error,c)=>{if(current!==scanVersion)return;if(result){c.stop();scanned(result.getText());}});if(current!==scanVersion){active.stop();return;}controls=active;$('scanStatus').textContent='Hold the barcode inside the frame.';}catch(e){if(current===scanVersion)$('scanStatus').textContent=e.name==='NotAllowedError'?'Allow camera access, choose a photo, or type the barcode in search.':e.message;}};
 $('closeScan').onclick=stopScan;$('scanner').addEventListener('cancel',stopScan);$('scanner').addEventListener('close',()=>{if(controls||$('video').srcObject)stopScan()});
 $('photo').onchange=async e=>{const file=e.target.files[0];if(!file)return;const current=scanVersion;let url;try{url=URL.createObjectURL(file);const scanner=await reader();const result=await scanner.decodeFromImageUrl(url);if(current===scanVersion)scanned(result.getText());}catch{if(current===scanVersion)$('scanStatus').textContent='No barcode found. Try a sharper photo or type the code in search.';}finally{if(url)URL.revokeObjectURL(url);e.target.value=''}};
 function clearPrivateItems(){
  stopScan();clearTimeout(timer);version++;rows=[];clearResults();
  $('detailBody').replaceChildren();$('detailTitle').textContent='';$('detail').close();
 }
 window.addEventListener('pagehide',clearPrivateItems);
 document.addEventListener('visibilitychange',()=>{if(document.hidden)clearPrivateItems();else if(csrf)boot()});
 boot();
})();
