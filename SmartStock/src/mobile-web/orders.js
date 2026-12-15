(()=>{'use strict';
const $=id=>document.getElementById(id);
const remote=typeof location!=='undefined'&&location.pathname.startsWith('/employees');let preauth='',intake=null;
const authRoute=route=>remote&&['/session','/logout'].includes(route)?'/auth'+route:route;
function resetPrivate(){stopScanner();intake?.discard();if($('newCustomOrder'))$('newCustomOrder').hidden=true;csrf='';permissions=[];dashboard=null;delivered=[];shared=[];stores=[];localStoreId=null;displayed=[];selected=null;$('orders').replaceChildren();$('metrics').replaceChildren();$('detailText').textContent='';$('auditText').textContent='';$('auditHistory').open=false;$('auditHistory').hidden=true;for(const id of ['deliveryLines','storeFiles','assignmentStore'])$(id)?.replaceChildren();$('detail').close();$('workspace').hidden=true;$('auth').hidden=false;$('logout').hidden=true;}
let shared=[],stores=[],localStoreId=null,displayed=[];
let csrf='',permissions=[],dashboard=null,employees=[],delivered=[],view='active',selected=null,loading=false;
const esc=v=>String(v??'').replace(/[&<>"']/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
const money=v=>new Intl.NumberFormat('en-GY',{style:'currency',currency:'GYD'}).format(Number(v||0));
function note(message,error=false){$('notice').textContent=message;$('notice').classList.toggle('error',error)}
async function call(route,body={},write=false){const r=await fetch((remote?'/employees/api/v1':'/api/v1')+authRoute(route),{method:'POST',credentials:'include',headers:{'Content-Type':'application/json',...(csrf?{'X-CSRF-Token':csrf}:{}),...(write?{'Idempotency-Key':typeof write==='string'?write:crypto.randomUUID()}:{})},body:JSON.stringify(body)});const reply=await r.json();if(!r.ok||!reply.ok){const e=new Error(reply.error?.message||'The store could not complete this request.');e.code=reply.error?.code;e.status=r.status;if(r.status===401||r.status===403){resetPrivate();if(remote)$('remoteLogin').hidden=['DEVICE_REQUIRED','DEVICE_REVOKED'].includes(e.code);}throw e}return reply.data}
function renderBranding(brand={}){const name=String(brand.name||'SmartStock');$('companyName').textContent=name;$('footerCompany').textContent=name;$('companyInitial').textContent=name.charAt(0).toUpperCase();for(const [id,value]of [['companyMotto',brand.motto],['companyAddress',brand.address],['companyContact',[brand.phone,brand.email].filter(Boolean).join(' · ')]]){$(id).textContent=value||'';$(id).hidden=!value;}const logo=String(brand.logo||'');const valid=/^data:image\/(png|jpeg);base64,[A-Za-z0-9+/=]+$/.test(logo);$('companyLogo').hidden=!valid;$('companyInitial').hidden=valid;if(valid)$('companyLogo').src=logo;else $('companyLogo').removeAttribute?.('src');}
function canEdit(){return permissions.some(p=>['MANAGE_CUSTOM_ORDERS','CUSTOM_ORDER_OVERRIDES'].includes(p))}
async function refresh(){if(loading)return;loading=true;$('refresh').disabled=true;note('Loading orders…');try{const data=await call('/orders/dashboard');dashboard=data.dashboard;renderBranding(data.branding);employees=data.employees||[];if(view==='delivered')delivered=(await call('/orders/dashboard',{view:'DELIVERED'})).orders;shared=data.sharedOrders||[];stores=data.orderStores||[];localStoreId=data.localStoreId;const m=dashboard.metrics;$('metrics').innerHTML=[['Overdue',m.overdue],['Due today',m.dueToday],['Ready for collection',m.ready],['Outstanding balance',money(m.unpaid)]].map(([label,value])=>`<div class="metric"><span>${esc(label)}</span><strong>${esc(value)}</strong></div>`).join('');$('updated').textContent='Updated '+new Date().toLocaleTimeString([],{hour:'2-digit',minute:'2-digit'})+' · This store';render();note('')}catch(e){note(e.message,true)}finally{loading=false;$('refresh').disabled=false}}
function orderRows(){
  const rows=view==='active'?dashboard?.actions||[]:delivered;
  const since=Date.now()-7*24*60*60*1000;
  const visible=shared.filter(o=>view==='active'
    ? !['CANCELLED','DELIVERED'].includes(o.status)
    : o.status==='DELIVERED'&&o.deliveredAtEpochMillis>=since);
  return [...rows.filter(o=>!visible.some(s=>s.originStoreId===localStoreId&&s.orderId===o.orderId)),...visible];
}
function render(){
  const query=$('search').value.toLowerCase().trim(),status=$('filter').value;
  displayed=orderRows().filter(o=>(!status||o.status===status)&&
    [o.orderNumber,o.customer,o.phone,o.assigned,o.originStore,o.assignedStore]
      .some(v=>String(v||'').toLowerCase().includes(query)));
  $('count').textContent=displayed.length+' '+(view==='active'?'active orders':'orders delivered in the past 7 days');
  $('orders').innerHTML=displayed.length?displayed.map((o,index)=>{
    const sharedLabel=o.assignedStore?'<small>Cross-store · '+esc(o.originStore)+' → '+esc(o.assignedStore)+'</small>':'';
    return '<button class="order'+(o.assignedStore?' cross-store':'')+'" data-row="'+index+'">'+
      '<span><b>'+esc(o.orderNumber)+'</b>'+sharedLabel+
      '<small>'+(view==='active'?'Due '+esc(o.dueDate||'date not set'):'Delivered '+esc(new Date(o.deliveredAtEpochMillis).toLocaleDateString()))+
      '</small></span><span><b>'+esc(o.customer||'Customer')+'</b><small>'+esc(o.phone||'No phone number')+
      '</small></span><span><span class="badge '+(o.status==='READY'?'ready':'')+'">'+esc((o.status||'DELIVERED').replaceAll('_',' '))+
      '</span><small>'+esc(o.stale?'Last synced':o.assigned||'')+'</small></span><span>'+
      (o.pricingState==='PENDING'?'Price pending':esc(money(o.balance)))+
      '<small>Balance due</small></span><span aria-hidden="true">↗</span></button>';
  }).join(''):'<div class="empty"><h3>No orders to show</h3><p>Try another search or status filter.</p></div>';
}
async function openOrder(id,scanned=null){
  selected=scanned||orderRows().find(o=>o.orderId===id);
  if(!selected)return;
  const order=selected;
  $('detailTitle').textContent=order.orderNumber;
  $('detailText').textContent='';$('auditText').textContent='';$('auditHistory').open=false;$('auditHistory').hidden=true;
  $('assignment').hidden=true;
  if($('storeAssignment'))$('storeAssignment').hidden=true;
  if($('storeDelivery'))$('storeDelivery').hidden=true;
  if($('storeFiles')){$('storeFiles').hidden=true;$('storeFiles').replaceChildren();}
  $('detailState').textContent='Loading order details…';
  $('detail').showModal();
  try{
    const cross=order.originStoreId!=null;
    const d=cross
      ?await call('/orders/cross-store',{operation:'DETAILS',originStoreId:order.originStoreId,orderId:id})
      :await call('/orders/details',{orderId:id});
    if(selected!==order||!$('detail').open)return;
    const details=String(d.details||''),marker='\nAudit History\n',auditAt=details.lastIndexOf(marker);
    const heading=cross?d.originStore+' → '+d.assignedStore+'\n\n':'';
    $('detailText').textContent=heading+(auditAt<0?details:details.slice(0,auditAt).trimEnd());
    $('auditText').textContent=auditAt<0?'':details.slice(auditAt+marker.length).trim();
    $('auditHistory').hidden=auditAt<0;
    $('detailState').textContent=d.stale?'The other store is offline. Showing the last synced details.':'';
    if(cross&&!d.stale)showOrderFiles(order,d.orderDetails);
    if(!['DELIVERED','CANCELLED'].includes(d.orderDetails?.summary?.status||order.status)){
      if(canEdit()&&(!cross||order.originStoreId===localStoreId)){
        $('employee').innerHTML='<option value="">Unassigned</option>'+employees.map(e=>'<option value="'+Number(e.userId)+'">'+esc(e.name)+'</option>').join('');
        const employee=employees.find(e=>e.name===order.assigned);
        $('employee').value=employee?String(employee.userId):'';$('status').value=order.status;$('assignment').hidden=false;
      }
      if(canEdit()&&!d.stale&&(cross||stores.length)&&$('storeAssignment')){
        await showStockOptions(order);
      }
      if(cross&&!d.stale&&$('storeDelivery')&&permissions.some(p=>['CUSTOM_ORDER_LINE_DELIVERY','CUSTOM_ORDER_OVERRIDES'].includes(p))){
        const lines=(d.orderDetails?.lines||[]).filter(line=>line.delivery_status!=='DELIVERED'&&line.return_status!=='FULL');
        $('deliveryLines').innerHTML=lines.map(line=>'<label><input type="checkbox" value="'+
          Number(line.custom_order_line_id)+'"> '+esc(line.item_name)+' '+esc(line.variant_name||'')+'</label>').join('');
        $('storeDelivery').hidden=!lines.length;
      }
    }
  }catch(e){if(selected===order)$('detailState').textContent=e.message}
}
function showOrderFiles(order,details){
  const section=$('storeFiles');
  if(!section)return;
  const files=(details?.files||[]).map(file=>({id:file.file_id,label:file.filename,proof:false}));
  for(const proof of details?.proofs||[]){
    files.push({id:proof.proof_id,label:proof.filename+' · Proof '+proof.revision+' · '+proof.status,proof:true});
  }
  if(!files.length)return;
  const heading=document.createElement('h3');heading.textContent='Order files';section.append(heading);
  for(const file of files){
    const button=document.createElement('button');
    button.type='button';button.textContent=file.label;
    button.onclick=async()=>{
      button.disabled=true;
      $('detailState').textContent='Downloading order file…';
      try{
        const parts=[];let offset=0,total=null,filename='';
        do{
          const chunk=await call('/orders/cross-store',{operation:'FILE',originStoreId:order.originStoreId,
            orderId:order.orderId,fileId:file.id,proof:file.proof,offset,length:524288});
          if(selected!==order||!$('detail').open)return;
          if(total===null)total=chunk.totalBytes;
          if(total>64*1024*1024)throw new Error('Open this file in desktop SmartStock.');
          const data=Uint8Array.from(atob(chunk.bytesBase64),c=>c.charCodeAt(0));
          if(chunk.totalBytes!==total||!data.length||offset+data.length>total)
            throw new Error('The file download was incomplete.');
          parts.push(data);offset+=data.length;filename=chunk.filename;
        }while(offset<total);
        const url=URL.createObjectURL(new Blob(parts,{type:'application/octet-stream'}));
        const link=document.createElement('a');
        link.href=url;link.download=filename;link.click();
        setTimeout(()=>URL.revokeObjectURL(url),10000);
        $('detailState').textContent='Download ready.';
      }catch(e){$('detailState').textContent=e.message}
      finally{button.disabled=false}
    };
    section.append(button);
  }
  section.hidden=false;
}
async function showStockOptions(order){
  const form=$('storeAssignment');
  const request={operation:'OPTIONS',orderId:order.orderId};
  if(order.originStoreId!=null)request.originStoreId=order.originStoreId;
  const data=await call('/orders/cross-store',request);
  if(selected!==order||!$('detail').open)return;
  const stockState=data.stockChange?.state;
  if(stockState==='QUEUED'){$('detailState').textContent='Waiting for the other store to confirm stock.';return}
  if(stockState==='REJECTED')$('detailState').textContent=data.stockChange.error;
  const targets=data.assignedStoreId!=null?[{locationId:data.assignedStoreId,name:data.assignedStore}]:data.stores||[];
  if(!targets.length)return;
  const choices=$('assignmentStore');
  choices.innerHTML=targets.map(store=>'<option value="'+Number(store.locationId)+'">'+esc(store.name)+'</option>').join('');
  choices.disabled=data.assignedStoreId!=null;
  form.dataset.origin=String(data.originStoreId);
  const renderSources=()=>{
    const target=targets.find(store=>store.locationId===Number(choices.value))||targets[0];
    $('stockSources').innerHTML=(data.stockLines||[]).map(line=>{
      const name=esc([line.name,line.variant].filter(Boolean).join(' / '));
      if(!line.usesStock)return '<p>'+name+' · No store stock</p>';
      return '<label>'+name+'<select data-line="'+Number(line.id)+'"'+(line.canChange?'':' disabled')+'>'+
        '<option value="'+Number(data.originStoreId)+'">'+esc(data.originStore)+'</option>'+
        '<option value="'+Number(target.locationId)+'"'+(line.sourceStoreId===target.locationId?' selected':'')+'>'+esc(target.name)+'</option>'+
        '</select></label>';
    }).join('');
  };
  choices.onchange=renderSources;
  renderSources();
  form.hidden=false;
}
async function saveCrossStore(form,payload){
  const button=form.querySelector('button');
  button.disabled=true;
  $('detailState').textContent='Saving changes…';
  try{
    const result=await call('/orders/cross-store',{orderId:selected.orderId,...payload},true);
    $('detail').close();await refresh();
    note(result.state==='QUEUED'?'Waiting for the other store to confirm stock.':'Order updated successfully.');
  }catch(e){$('detailState').textContent=e.message}
  finally{button.disabled=false}
}
if($('storeAssignment'))$('storeAssignment').onsubmit=event=>{
  event.preventDefault();
  const stockSources=Object.fromEntries(Array.from($('stockSources').querySelectorAll('select:not(:disabled)'),
    select=>[select.dataset.line,Number(select.value)]));
  saveCrossStore(event.currentTarget,{operation:'ASSIGN',originStoreId:Number(event.currentTarget.dataset.origin),
    assignedStoreId:Number($('assignmentStore').value),stockSources});
};
if($('storeDelivery'))$('storeDelivery').onsubmit=event=>{
  event.preventDefault();
  const lineIds=Array.from($('deliveryLines').querySelectorAll('input:checked'),input=>Number(input.value));
  if(!lineIds.length){$('detailState').textContent='Select the items delivered.';return}
  saveCrossStore(event.currentTarget,{operation:'DELIVER',originStoreId:selected.originStoreId,lineIds});
};
$('assignment').onsubmit=async e=>{e.preventDefault();$('save').disabled=true;$('detailState').textContent='Saving changes…';try{await call('/orders/assign',{orderId:selected.orderId,employeeId:$('employee').value?Number($('employee').value):null,status:$('status').value},true);$('detail').close();await refresh();note('Order updated successfully.')}catch(e){$('detailState').textContent=e.message}finally{$('save').disabled=false}};
$('orders').onclick=e=>{const b=e.target.closest('[data-row]');if(b){const row=displayed[Number(b.dataset.row)];if(row)openOrder(row.orderId,row);else if(b.dataset.id)openOrder(Number(b.dataset.id))}};$('close').onclick=()=>$('detail').close();$('refresh').onclick=refresh;$('search').oninput=render;$('filter').onchange=render;
async function choose(next){if(loading)return;view=next;$('filter').value='';$('filter').disabled=view==='delivered';$('activeTab').setAttribute('aria-pressed',String(view==='active'));$('deliveredTab').setAttribute('aria-pressed',String(view==='delivered'));await refresh()}
$('activeTab').onclick=()=>choose('active');$('deliveredTab').onclick=()=>choose('delivered');$('logout').onclick=async()=>{try{await call('/logout',{},true);resetPrivate();if(remote)$('remoteLogin').hidden=false;note('Signed out.')}catch(e){note(e.message,true)}};
async function boot(){try{if(remote){try{const branding=await fetch('/employees/branding',{cache:'no-store'});if(branding.ok){const reply=await branding.json();if(reply.ok)renderBranding(reply.data);}}catch{}$('signin').hidden=true;const health=await fetch('/employees/health',{cache:'no-store'});if(!health.ok){const response=await health.json();throw new Error(response.error?.message||'The store server is unavailable.');}const token=new URLSearchParams(location.hash.slice(1)).get('activate');if(location.hash)history.replaceState(null,'',location.pathname);if(token)await call('/activate',{token});$('remoteLogin').hidden=false;}const s=await call('/session');csrf=s.csrfToken;permissions=s.permissions||[];const canLookup=permissions.some(p=>['ORDERS_MANAGER_DASHBOARD','MANAGE_CUSTOM_ORDERS'].includes(p));const canIntake=document.body?.dataset?.workspace==='orders'&&permissions.includes('CREATE_CUSTOM_ORDER')&&typeof initializeCustomOrderIntake==='function';if(!canLookup&&!canIntake)throw new Error('Your account does not have access to the orders dashboard. Ask your manager to review your existing permissions.');if(remote){$('remoteLogin').hidden=true;$('remoteMfa').hidden=true;}$('auth').hidden=true;$('workspace').hidden=false;$('logout').hidden=false;if(canIntake)intake=initializeCustomOrderIntake({permissions,canLookup,request:call,scan:openScanner,refresh});if(canLookup)await refresh()}catch(e){note(e.message,true)}}

let scanControls=null,scanVersion=0,decoderLoading=null,scanDestination=scannedOrder;
function stopScanner(){scanVersion++;if(scanControls){scanControls.stop();scanControls=null;}const video=$('scannerVideo');if(video.srcObject)video.srcObject.getTracks().forEach(track=>track.stop());video.srcObject=null;if($('orderScanner').open)$('orderScanner').close();}
async function barcodeReader(){
  if(typeof ZXingBrowser==='undefined'){
    if(!decoderLoading)decoderLoading=new Promise((resolve,reject)=>{const script=document.createElement('script');script.src='./orders-barcode.js';script.onload=resolve;script.onerror=()=>{decoderLoading=null;script.remove();reject(new Error('The scanner could not load. Check your connection and try again.'));};document.head.append(script);});
    await decoderLoading;
  }
  return new ZXingBrowser.BrowserMultiFormatOneDReader(undefined,{delayBetweenScanAttempts:250,delayBetweenScanSuccess:1000});
}
async function scannedOrder(value){
  const number=String(value||'').trim();if(!number||number.length>160||/[\x00-\x1f\x7f]/.test(number)){note('Scan the barcode on a printed order label.',true);return;}
  stopScanner();$('search').value=number;$('filter').value='';render();note('Finding order '+number+'…');
  try{
    const matches=[...(dashboard?.actions||[]),...delivered,...shared].filter(row=>!row.assignedStore&&String(row.orderNumber).toLowerCase()===number.toLowerCase());
    if(localStoreId==null&&matches.length===1){await openOrder(matches[0].orderId,matches[0]);note('Opened order '+matches[0].orderNumber+'.');return}
    const found=await call('/orders/lookup',{barcode:number});
    if(!found.found)throw new Error('No custom order at this store matches '+number+'. Check that you scanned the order label.');
    await openOrder(found.order.orderId,found.order);note('Opened order '+found.order.orderNumber+'.');
  }catch(e){note(e.message,true);}
}
async function openScanner(destination=scannedOrder,item=false){
  stopScanner();scanDestination=destination;const version=scanVersion;$('scanTitle').textContent=item?'Scan item barcode':'Scan order label';$('orderScanner').showModal();$('scannerStatus').textContent='Starting rear camera…';
  if(typeof navigator==='undefined'||!navigator.mediaDevices?.getUserMedia){$('scannerStatus').textContent='Live camera is unavailable. Take a barcode photo or enter the code in search.';return;}
  try{const reader=await barcodeReader();if(version!==scanVersion)return;const controls=await reader.decodeFromConstraints({video:{facingMode:{ideal:'environment'},width:{ideal:1920},height:{ideal:1080}},audio:false},$('scannerVideo'),(result,error,active)=>{if(version!==scanVersion)return;if(result){active.stop();stopScanner();destination(result.getText());}});if(version!==scanVersion){controls.stop();return;}scanControls=controls;$('scannerStatus').textContent=item?'Point the camera at the item barcode.':'Point the camera at the barcode on your printed order label.';}
  catch(e){if(version===scanVersion){const video=$('scannerVideo');if(video.srcObject)video.srcObject.getTracks().forEach(track=>track.stop());video.srcObject=null;$('scannerStatus').textContent=e.name==='NotAllowedError'?'Camera access was declined. Allow camera access in Safari, choose a photo, or enter the code.':e.message||'The camera could not start. Take a photo instead.';}}
}
$('scanOrder').onclick=()=>openScanner();
$('search').onkeydown=event=>{if(event.key==='Enter'){event.preventDefault();scannedOrder($('search').value);}};
$('closeScanner').onclick=stopScanner;$('orderScanner').oncancel=stopScanner;
$('scanPhoto').onclick=()=>{$('barcodePhoto').value='';$('barcodePhoto').click();};
$('barcodePhoto').onchange=async event=>{const file=event.target.files?.[0];if(!file)return;stopScanner();const version=scanVersion;$('orderScanner').showModal();$('scannerStatus').textContent='Reading label photo…';let url;try{const reader=await barcodeReader();if(version!==scanVersion)return;url=URL.createObjectURL(file);const result=await reader.decodeFromImageUrl(url);if(version===scanVersion){stopScanner();await scanDestination(result.getText());}}catch(e){if(version===scanVersion)$('scannerStatus').textContent='No barcode was found. Use a clearer photo showing the entire barcode, or enter the code.';}finally{if(url)URL.revokeObjectURL(url);}};
if(document.addEventListener)document.addEventListener('visibilitychange',()=>{if(document.hidden)stopScanner();});
if(typeof window!=='undefined')window.addEventListener('pagehide',stopScanner);
$('remoteLogin').onsubmit=async event=>{event.preventDefault();$('loginButton').disabled=true;note('Signing in…');const password=$('password').value;$('password').value='';try{const data=await call('/auth/login',{identifier:$('identifier').value.trim(),password});if(data.mfaRequired){preauth=data.preauth;$('remoteLogin').hidden=true;$('remoteMfa').hidden=false;$('mfaQr').hidden=!data.qrCode;if(data.qrCode)$('mfaQr').src=data.qrCode;$('mfaSecret').textContent=data.secret||'';}else await boot();}catch(e){note(e.message,true)}finally{$('loginButton').disabled=false;}};
$('remoteMfa').onsubmit=async event=>{event.preventDefault();$('verifyButton').disabled=true;const code=$('mfaCode').value;$('mfaCode').value='';try{await call('/auth/verify',{preauth,code});preauth='';$('mfaQr').removeAttribute('src');$('mfaSecret').textContent='';await boot();}catch(e){preauth='';$('remoteMfa').hidden=true;$('remoteLogin').hidden=false;note(e.message,true)}finally{$('verifyButton').disabled=false;}};
boot();
})();
