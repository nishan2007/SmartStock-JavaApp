let spoilState=null,spoilSelected=null,spoilPhotos=[],spoilBusy=false,spoilPending=null;
try{spoilPending=JSON.parse(sessionStorage.getItem('smartstockPendingSpoil')||'null')}catch{}
async function openSpoils(){show('spoils');note('');if(spoilPending){await loadSpoilOrder(spoilPending.orderId);note('Retry the previous submission to confirm its result.');return}await findSpoilOrders()}
$('#openSpoils').onclick=openSpoils;
$('#spoilBack').onclick=()=>{if(!spoilBusy)show('home')};
$('#spoilSearch').onsubmit=e=>{e.preventDefault();findSpoilOrders()};
async function findSpoilOrders(){try{const data=await call('/spoils/search',{query:$('#spoilSearch [name="query"]').value});const root=$('#spoilOrders');root.replaceChildren();for(const order of data.orders){const b=document.createElement('button');b.type='button';b.textContent=`${order.number} / ${order.customer} / ${order.status}`;b.onclick=()=>{if(spoilBusy)return;if(spoilPending&&Number(spoilPending.orderId)!==Number(order.orderId)){note('Retry the pending report before switching orders.',true);return}loadSpoilOrder(order.orderId)};root.append(b)}if(!data.orders.length)root.textContent='No matching orders.'}catch(e){note(e.message,true)}}
async function loadSpoilOrder(id){try{spoilState=await call('/spoils/state',{orderId:id});spoilSelected=id;spoilMessage('');$('#spoilOrder').textContent=`${spoilState.order.number} / ${spoilState.order.customer} / ${spoilState.order.status}`;const select=$('#spoilLine');select.replaceChildren();spoilState.lines.forEach((line,index)=>{const option=document.createElement('option');option.value=line.lineId;option.textContent=`Line ${index+1}: ${line.item}${line.variant?' / '+line.variant:''}${line.size?' / Size: '+line.size:''}${line.color?' / Colour: '+line.color:''} / ${line.production}${line.eligible?'':' / read only'}`;select.append(option)});if(spoilPending)select.value=spoilPending.lineId;spoilPhotos.forEach(x=>URL.revokeObjectURL(x.url));spoilPhotos=[];renderSpoilPhotos();$('#spoilReason').value=spoilPending?.reason||'';renderSpoilAccess();spoilImpact();renderSpoilHistory()}catch(e){note(e.message,true)}}
function renderSpoilAccess(){
 const form=$('#spoilForm');form.classList.remove('hidden');
 let heading=$('#spoilRecordHeading');if(!heading){heading=document.createElement('h2');heading.id='spoilRecordHeading';heading.textContent='Record a new spoil';form.before(heading)}
 let access=$('#spoilAccess');if(!access){access=document.createElement('p');access.id='spoilAccess';access.setAttribute('role','status');form.before(access)}
 const allowed=can('RECORD_CUSTOM_ORDER_SPOILS'),eligible=spoilState.lines.some(line=>line.eligible);
 access.textContent=!allowed?'History only: your account needs Record Custom Order Spoils permission to register a spoil. Ask an administrator to enable it in Roles / Permissions, then sign out and sign in again.':!spoilState.lines.length?'This order has no lines to record a spoil against.':!eligible?'No lines on this order can accept a new spoil. Cancelled orders and fully returned lines are read only.':'Select the spoiled order line, enter a reason, and take or choose photos. Then tap Record spoil.';
 if(!spoilPending&&eligible&&!spoilState.lines.some(line=>String(line.lineId)===$('#spoilLine').value&&line.eligible))$('#spoilLine').value=String(spoilState.lines.find(line=>line.eligible).lineId);
}
function spoilLineDetails(line){
 if(!line)return 'Select an order line.';
 const details=[line.item,line.variant&&`Variant: ${line.variant}`,line.size&&`Size: ${line.size}`,line.color&&`Colour: ${line.color}`,
 line.width!=null&&line.length!=null&&`Dimensions: ${line.width} × ${line.length} ${line.dimensionUnit||''}`,
 line.customization&&`Customization: ${line.customization}`,line.notes&&`Instructions: ${line.notes}`,
 ...((line.addons||[]).map(a=>`Print: ${[a.material,a.size,a.description].filter(Boolean).join(' / ')}`)),
 line.production&&`Production: ${line.production}`,line.delivery&&`Delivery: ${line.delivery}`,line.returned&&`Return: ${line.returned}`];
 return details.filter(Boolean).join('\n');
}
function spoilImpact(){const line=spoilState?.lines.find(x=>String(x.lineId)===$('#spoilLine').value);const stock=Number(line?.stock||0);let details=$('#spoilLineDetails');if(!details){details=document.createElement('div');details.id='spoilLineDetails';$('#spoilImpact').before(details)}details.style.whiteSpace='pre-wrap';details.textContent=spoilLineDetails(line);$('#spoilImpact').textContent=(line?.notes?line.notes+' / ':'')+(line?.productType==='INVENTORY'?`One replacement will be deducted. Stock: ${stock}. After spoil: ${stock-1}.${stock<=0?' Warning: replacement stock will be negative.':''}`:'No inventory deduction for this line.');for(const id of ['spoilReason','spoilLine','spoilCamera','spoilPhotos'])$('#'+id).disabled=!!spoilPending||spoilBusy||!can('RECORD_CUSTOM_ORDER_SPOILS');
 const button=$('#spoilSubmit');
 const blocked=!can('RECORD_CUSTOM_ORDER_SPOILS')?'History only — recording permission required':
  !spoilPending&&!line?.eligible?spoilState?.order?.status==='CANCELLED'?'Cannot record — order cancelled':
  line?.returned==='FULL'?'Cannot record — line fully returned':'Choose an eligible order line':'';
 button.disabled=spoilBusy||!!blocked;
 button.textContent=blocked||(spoilBusy?(spoilPending?'Recording spoil…':'Preparing photos…'):
  spoilPending?'Retry / confirm previous spoil':'Record spoil');
}

$('#spoilLine').onchange=()=>{spoilMessage('');spoilImpact()};
function spoilMessage(text,error=false){
 let status=$('#spoilStatus');
 if(!status){
  status=document.createElement('p');
  status.id='spoilStatus';
  status.setAttribute('role','status');
  $('#spoilSubmit').before(status);
 }
 status.className='message'+(error?' error':'');
 status.hidden=!text;
 status.textContent=text;
 if(text)status.scrollIntoView({block:'center'});
}
async function addSpoilPhotos(e){
 if(spoilBusy||spoilPending)return;
 // The workspace's shadow DOM clears event.target after dispatch.
 const input=e.currentTarget,order=spoilState;
 try{
  const selected=[...input.files];
  if(!selected.length)return;
  if(spoilPhotos.length+selected.length>3)throw new Error('Choose at most three photos.');
  spoilBusy=true;
  spoilImpact();
  spoilMessage('Preparing photos…');
  for(const file of selected){
   const bytes=await jpegBytes(file);
   if(order!==spoilState)return;
   if(bytes.length>2*1024*1024)throw new Error('Photo is too large.');
   spoilPhotos.push({bytes:base64(bytes),url:URL.createObjectURL(new Blob([bytes],{type:'image/jpeg'}))});
  }
  spoilMessage('');
 }catch(error){
  spoilMessage(error.message||'Could not read that photo. Choose another photo.',true);
 }finally{
  input.value='';
  spoilBusy=false;
  spoilImpact();
  renderSpoilPhotos();
 }
}
$('#spoilCamera').onchange=addSpoilPhotos;$('#spoilPhotos').onchange=addSpoilPhotos;
function renderSpoilPhotos(){const root=$('#spoilPreviews');root.replaceChildren();if(spoilPending){root.textContent=`${spoilPending.photos.length} photo(s) kept for the pending submission.`;return}spoilPhotos.forEach((photo,index)=>{const box=document.createElement('div'),img=document.createElement('img'),remove=document.createElement('button');img.src=photo.url;img.alt=`Spoil photo ${index+1}`;img.style.maxWidth='180px';remove.type='button';remove.textContent='Remove photo';remove.disabled=spoilBusy;remove.onclick=()=>{URL.revokeObjectURL(photo.url);spoilPhotos.splice(index,1);renderSpoilPhotos()};box.append(img,remove);root.append(box)})}
function confirmSpoil(line){
 const submit=$('#spoilSubmit'),panel=document.createElement('div');
 panel.id='spoilConfirmation';
 panel.className='message';
 panel.setAttribute('role','group');
 panel.setAttribute('aria-label','Confirm spoil');
 const description=document.createElement('p'),cancel=document.createElement('button'),save=document.createElement('button');
 description.textContent='Record this spoil for '+line.item+'? '+(line.productType==='INVENTORY'?'One replacement will be deducted.':'No inventory will be deducted.');
 if(spoilState.order.status==='DELIVERED'||line.delivery==='DELIVERED'){
  description.textContent+=' The item will stay delivered. No refund or return will be recorded.';
 }
 cancel.type=save.type='button';
 cancel.className='secondary';
 cancel.textContent='Cancel';
 save.id='spoilConfirm';
 save.textContent='Confirm spoil';
 panel.append(description,cancel,save);
 spoilMessage('');
 spoilImpact();
 renderSpoilPhotos();
 submit.hidden=true;
 submit.before(panel);
 return new Promise(resolve=>{
  function finish(confirmed){
   panel.remove();
   submit.hidden=false;
   resolve(confirmed);
  }
  cancel.onclick=()=>finish(false);
  save.onclick=()=>finish(true);
  panel.onkeydown=event=>{if(event.key==='Escape')finish(false)};
  cancel.focus({preventScroll:true});
  panel.scrollIntoView({block:'center'});
 });
}
function clearPendingSpoil(){
 spoilPending=null;
 try{sessionStorage.removeItem('smartstockPendingSpoil')}catch{}
}
// Handle taps directly, including when iOS suppresses native form validation feedback.
$('#spoilSubmit').type='button';
$('#spoilSubmit').onclick=recordSpoil;
$('#spoilForm').noValidate=true;
$('#spoilForm').onsubmit=recordSpoil;
async function recordSpoil(e){
 e.preventDefault();
 if(spoilBusy||!can('RECORD_CUSTOM_ORDER_SPOILS'))return;
 try{
  spoilBusy=true;
  if(!spoilPending){
   const line=spoilState.lines.find(x=>String(x.lineId)===$('#spoilLine').value);
   if(!line?.eligible)throw new Error('Choose an eligible order line.');
   const reason=$('#spoilReason').value.trim();
   if(!reason){$('#spoilReason').focus();throw new Error('Enter the spoil reason.')}
   if(!spoilPhotos.length)throw new Error('Take or choose a spoil photo.');
   const orderId=spoilSelected;
   if(!await confirmSpoil(line))return;
   if(orderId!==spoilSelected||!spoilState.lines.includes(line))throw new Error('The order changed. Check the line and try again.');
   spoilPending={reportId:crypto.randomUUID(),orderId,lineId:Number(line.lineId),reason,photos:spoilPhotos.map(x=>x.bytes)};
   // Large photos can exceed the browser quota. Keep the same ID in memory for retries.
   try{sessionStorage.setItem('smartstockPendingSpoil',JSON.stringify(spoilPending))}catch{}
  }
  spoilImpact();
  spoilMessage('Recording spoil…');
  const saved=await call('/spoils/submit',spoilPending,true,spoilPending.reportId);
  clearPendingSpoil();
  spoilPhotos.forEach(photo=>URL.revokeObjectURL(photo.url));
  spoilPhotos=[];
  $('#spoilReason').value='';
  await loadSpoilOrder(spoilSelected);
  spoilMessage(saved.shortage?'Spoil recorded. Replacement stock is below zero.':'Spoil recorded with its photo and reason.');
 }catch(error){
  if(error.status>=400&&error.status<500&&![408,429].includes(error.status)&&spoilPending){
   if(!spoilPhotos.length)spoilPhotos=spoilPending.photos.map(bytes=>({bytes,url:'data:image/jpeg;base64,'+bytes}));
   clearPendingSpoil();
  }
  spoilMessage(error.message+(spoilPending?' Keep this page open and retry to confirm the same report without a second deduction.':''),true);
 }finally{
  spoilBusy=false;
  spoilImpact();
  renderSpoilPhotos();
 }
}
function renderSpoilHistory(){const root=$('#spoilHistory');root.replaceChildren();const heading=document.createElement('h2');heading.textContent='Internal spoil history';root.append(heading);for(const report of spoilState.reports){const box=document.createElement('article'),text=document.createElement('p');text.textContent=`Line ${report.lineId} / ${report.employee} / ${report.createdAt} / ${report.reason} / ${report.stockDeducted?'Replacement deducted':'No stock deduction'}${report.reversedAt?' / Reversed by '+report.reversedBy+': '+report.reversalReason:''}`;box.append(text);for(const photo of report.photos){const b=document.createElement('button');b.type='button';b.textContent='View spoil photo';b.onclick=async()=>{try{const data=await call('/spoils/photo',{photoId:photo.id}),img=document.createElement('img');img.alt='Internal spoil evidence';img.style.maxWidth='100%';img.src=`data:${data.contentType};base64,${data.bytesBase64}`;b.replaceWith(img)}catch(error){note(error.message,true)}};box.append(b)}if(!report.reversedAt&&can('REVERSE_CUSTOM_ORDER_SPOILS')){const reverse=document.createElement('button');reverse.type='button';reverse.className='danger';reverse.textContent='Reverse spoil';reverse.onclick=async()=>{const reason=prompt('Reason for reversing this spoil (deducted stock will be restored):');if(!reason?.trim())return;reverse.disabled=true;try{await call('/spoils/reverse',{reportId:report.id,reason},true,crypto.randomUUID());await loadSpoilOrder(spoilSelected);note('Spoil reversed. Original evidence preserved.')}catch(error){note(error.message,true);reverse.disabled=false}};box.append(reverse)}root.append(box)}if(!spoilState.reports.length)root.append(document.createTextNode('No spoils recorded.'))}
