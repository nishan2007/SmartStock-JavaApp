(()=>{'use strict';
const $=id=>document.getElementById(id),esc=v=>String(v??'').replace(/[&<>"']/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
const currency=new Intl.NumberFormat('en-GY',{style:'currency',currency:'GYD',currencyDisplay:'code',maximumFractionDigits:0});
const money=v=>currency.format(Number(v||0));
let csrf='',userId=null,permissions=[],workspace=null,sheet=null,zone='America/Guyana',queue=[],queueKey='',sending=null,blocked=false,online=false,tab='current',preauth='',editing=null,historyRows=[],selected=[],notesForm=null,sharedFields={},refreshing=false,failedConnection=false;
let debounce=null,maxWait=null,lastContent='',formRevisions=new Map(),baseSheet='',changePrefix='';const attempts=new Map();
const sections={income:'Income',receivables:'Account receivables',expenses:'Expenses',payables:'Account payables',drawerCash:'Drawer cash in hand',deviceSales:'Sales by device',deviceOrders:'Orders by device',devicePayments:'Payments by device',accountPayments:'Customer account payments',bankTransactions:'Bank transactions',pendingCheques:'Pending cheques',drawerChecks:'Drawer checks'};
const embedded=document.body.getRootNode() instanceof ShadowRoot;
if(embedded)document.body.classList.add('deckersScreen');
else{
 document.querySelector('.wordmark').src='./mobile-management/logo.png';
 document.querySelector('.appMark').src='./mobile-management/icons/BALANCE_SHEET.png';
}
function note(message=''){$('notice').textContent=message;if(message&&!$('editor').open&&window.matchMedia('(max-width:760px)').matches)$('notice').scrollIntoView({block:'nearest'});}
function state(text){$('connection').textContent=text;$('connection').classList.toggle('warning',text!=='Saved');}
function lockWorkspace(){if(workspace)try{capture('LEAVE');}catch{}clearTimeout(debounce);clearTimeout(maxWait);debounce=maxWait=null;csrf='';online=false;workspace=null;sheet=null;editing=null;notesForm=null;sharedFields={};formRevisions.clear();$('sheetDraft').reset();for(const id of ['editor','viewer','toolMenu'])if($(id).open)$(id).close();for(const id of ['sections','timeline','viewerContent','fields','savedRows'])$(id).replaceChildren();$('tools').hidden=true;$('workspace').hidden=true;$('auth').hidden=false;$('login').hidden=false;state('Sign in again · Unsent input retained');}
async function api(route,body={},retried=false){
 const response=await fetch('/employees/api/v1/'+route,{method:'POST',credentials:'include',cache:'no-store',headers:{'Content-Type':'application/json',...(csrf?{'X-CSRF-Token':csrf}:{})},body:JSON.stringify(body)});
 const result=await response.json();if(!response.ok||!result.ok){const error=new Error(result.error?.message||'The store could not complete this request.');error.status=response.status;error.code=result.error?.code;
 if(error.code==='CSRF_INVALID'&&!retried&&route!=='auth/session'){const session=await api('auth/session');csrf=session.csrfToken;return api(route,body,true);}if(response.status===401||['DEVICE_REVOKED','DEVICE_REQUIRED','ACCOUNT_DENIED'].includes(error.code)||response.status===403&&['POLL','OPEN'].includes(body.action))lockWorkspace();throw error;}return result.data;
}
const call=(action,body={})=>api('balance-sheet',{...body,action});
function persist(){try{for(const event of queue)localStorage.setItem(queueKey+'.'+event.eventKey,JSON.stringify(event));}catch{blocked=true;state('Unsaved · Browser storage unavailable');throw new Error('Draft history could not be queued. Free browser storage before continuing.');}}
function stamp(){return new Date().toISOString();}
function raw(form){return Object.fromEntries(new FormData(form));}
function content(){return {kind:editing.change,editor:'web',status:'editing',values:raw($('entry')),rows:readRevisionRows(),context:editing.context};}
function enqueue(type,formId,data){
 if(!workspace||!formId||blocked)return;
 const revision=formRevisions.get(formId)||0;
 const event={workspaceId:workspace.workspaceId,eventKey:crypto.randomUUID(),eventType:type,formId,formRevision:revision,content:data,capturedAt:stamp()};
 queue.push(event);formRevisions.set(formId,revision+1);persist();state('Unsaved');drain().catch(e=>note(e.message));
}
function capture(type='INPUT'){
 clearTimeout(debounce);clearTimeout(maxWait);debounce=maxWait=null;
 if(!workspace||blocked)return;
 if(!editing){
  const values=raw($('sheetDraft')),changes=Object.fromEntries(Object.entries(values).filter(([key,value])=>sharedFields[key]!==value));
  if(Object.keys(changes).length){enqueue(type,notesForm,{kind:'SHARED_SHEET',values:changes});sharedFields=values;}
  return;
 }
 const data=content(),serialized=JSON.stringify(data);
 if(['INPUT','LEAVE'].includes(type)&&serialized===lastContent)return;
 lastContent=serialized;enqueue(type,editing.formId,data);
}
function schedule(){state('Unsaved');clearTimeout(debounce);debounce=setTimeout(capture,500);if(!maxWait)maxWait=setTimeout(capture,2000);}
async function drain(){
 if(sending)return sending;if(blocked||!csrf)return;
 sending=(async()=>{while(queue.length&&!blocked){state('Saving');try{const event=queue[0],result=await call('CAPTURE',event);localStorage.removeItem(queueKey+'.'+event.eventKey);queue.shift();if(workspace?.workspaceId===event.workspaceId)workspace.revision=result.revision;online=true;}catch(e){online=false;if(e.status===409){blocked=true;state('Unsaved · Entry conflict');note(e.message+' Review the conflict to preserve your input as a separate entry.');showConflict().catch(error=>note(error.message));}else {failedConnection=true;state('Disconnected · Unsaved');}throw e;}}if(!queue.length)state('Saved');})();
 try{await sending;}finally{sending=null;}
}
async function flush(){capture('LEAVE');await drain();if(queue.length||blocked||!online)throw new Error('Wait until draft history is saved before posting an accounting change.');}
function time(value){return value?new Date(value).toLocaleString('en-GB',{timeZone:zone}):'—';}
function today(){const parts=new Intl.DateTimeFormat('en-CA',{timeZone:zone,year:'numeric',month:'2-digit',day:'2-digit'}).formatToParts(new Date());return ['year','month','day'].map(k=>parts.find(v=>v.type===k).value).join('-');}
function table(rows=[]){if(!rows.length)return '<p>No entries</p>';const keys=[...new Set(rows.flatMap(r=>Object.keys(r)))];return '<div class="table-wrap"><table><thead><tr>'+keys.map(k=>'<th>'+esc((k==='label'?'Description':k.replace(/([A-Z])/g,' $1')))+'</th>').join('')+'</tr></thead><tbody>'+rows.map(row=>'<tr>'+keys.map(k=>'<td>'+esc(k==='amount'?money(row[k]):typeof row[k]==='object'?JSON.stringify(row[k]):row[k])).join('')+'</tr>').join('')+'</tbody></table></div>';}
function savedSummary(value){return '<section class="card"><h2>Sheet totals</h2><p>'+esc([value.periodStart,value.periodEnd,value.submittedByName].filter(Boolean).join(' · '))+'</p>'+table(['balanceBf','cashInHand','totalIncome','totalReceivables','totalExpenses','totalPayables','balanceCf'].map(key=>({description:key.replace(/([A-Z])/g,' $1'),amount:value[key]})))+'</section>';}
function sheetHtml(value){return Object.entries(sections).map(([key,title])=>'<section class="card"><h2>'+title+'</h2>'+table(value?.[key]||[])+'</section>').join('')+(value?.overseasCash?'<section class="card"><h2>Overseas cash fund</h2>'+objectHtml(value.overseasCash)+'</section>':'');}
function objectHtml(value){if(value===null||value===undefined)return '<p>None</p>';if(Array.isArray(value))return value.every(v=>v&&typeof v==='object')?table(value):'<pre>'+esc(JSON.stringify(value,null,2))+'</pre>';if(typeof value==='object')return Object.entries(value).map(([k,v])=>'<div><h3>'+esc(k.replace(/([A-Z])/g,' $1'))+'</h3>'+(typeof v==='object'?objectHtml(v):'<p>'+esc(v)+'</p>')+'</div>').join('');return '<p>'+esc(value)+'</p>';}
const quickActions={income:['ADD_OTHER_INCOME','Add other income'],expenses:['ADD_EXPENSE','Add expense'],payables:['ADD_PAYABLE','Add payable']};
const sectionNames={...sections,overseasCash:'Overseas cash fund'};
let activeSection='expenses';
for(const [key,title] of Object.entries(sectionNames))$('sectionPicker').add(new Option(title,key));
const dateAt=(iso,days=0)=>new Date(Date.parse(iso+'T00:00:00Z')+days*86400000);
function periodLabel(from,to){
 if(!from||!to)return 'Choose dates';
 const format=iso=>dateAt(iso).toLocaleDateString('en-US',{month:'short',day:'numeric',timeZone:'UTC',year:iso.slice(0,4)===today().slice(0,4)?undefined:'numeric'});
 return from===to?(from===today()?'Today, ':'')+format(from):format(from)+' – '+format(to);
}
function toggleDates(open){
 $('period').setAttribute('aria-expanded',String(open));
 $('dateControls').classList.toggle('expanded',open);
}
async function shiftPeriod(direction){
 if(!workspace)return;
 const {from,to}=workspace,days=direction*(1+(dateAt(to)-dateAt(from))/86400000);
 for(const id of ['earlier','later','period'])$(id).disabled=true;
 try{
  for(const id of ['from','to'])$(id).value=dateAt(workspace[id],days).toISOString().slice(0,10);
  await openWorkspace();
 }catch(e){$('from').value=from;$('to').value=to;note(e.message);}
 finally{for(const id of ['earlier','later','period'])$(id).disabled=false;}
}
$('earlier').onclick=()=>shiftPeriod(-1);
$('later').onclick=()=>shiftPeriod(1);
$('period').onclick=()=>toggleDates($('period').getAttribute('aria-expanded')!=='true');
function ledgerLine(row){
 const label=String(row.label||''),split=label.indexOf(' - ');
 const category=split>0?label.slice(0,split):'',title=split>0?label.slice(split+3):label;
 const icon=/electric|utilities/i.test(category)?'Zap':/transport|fuel/i.test(category)?'Car':/supplies/i.test(category)?'Copy':/clean/i.test(category)?'Brush':activeSection==='income'?'Wallet':'Receipt';
 return '<div class="line"><svg aria-hidden="true" class="glyph '+icon+'"><use href="#i'+icon+'"/></svg><div>'+esc(title)+(category?'<small>'+esc(category)+'</small>':'')+'</div><strong>'+money(row.amount)+'</strong></div>';
}
function renderLedger(){
 if(!sheet)return;
 $('rangeLabel').textContent=periodLabel(workspace.from,workspace.to);
 $('sectionPicker').value=activeSection;
 for(const button of document.querySelectorAll('[data-section]'))button.setAttribute('aria-pressed',String(button.dataset.section===activeSection));
 const action=quickActions[activeSection],rows=sheet[activeSection]??[];
 $('quickEntry').hidden=!action;
 if(action)$('quickEntry').querySelector('span').textContent=action[1];
 const extra={receivables:sheet.totalReceivables,drawerCash:sheet.cashInHand,payables:sheet.totalPayables}[activeSection];
 const heading=(!action||extra!=null)?'<h2>'+sectionNames[activeSection]+(extra!=null?' · '+money(extra):'')+'</h2>':'';
 const content=activeSection==='overseasCash'?objectHtml(rows):action&&rows?.length?rows.map(ledgerLine).join(''):table(rows);
 const markup=heading+content;
 if($('ledger').innerHTML!==markup)$('ledger').innerHTML=markup;
}
function selectSection(key){activeSection=key;renderLedger();}
for(const button of document.querySelectorAll('[data-section]'))button.onclick=()=>selectSection(button.dataset.section);
$('sectionPicker').onchange=e=>selectSection(e.target.value);
$('quickEntry').onclick=()=>openEntry(quickActions[activeSection][0]).catch(e=>note(e.message));
function openTools(){
 const items=$('toolItems');
 if(!workspace)return;
 items.replaceChildren();
 function add(label,run){
  const button=document.createElement('button');
  button.textContent=label;
  button.onclick=()=>{$('toolMenu').close();run();};
  items.append(button);
 }
 if(tab==='current'){
  add('View paid expense entries',async()=>{
   const opened=workspace;
   try{
    const {rows}=await call('READ',{workspaceId:opened.workspaceId,query:'EXPENSES'});
    if(opened!==workspace)return;
    showViewer('Paid expenses · '+periodLabel(opened.from,opened.to),rows.length?rows.map(r=>
     '<section class="card"><strong>'+esc(r.payee||r.category)+' · '+money(r.amount)+'</strong><p>'+esc(r.expenseDate)+' · '+esc(r.category)+' · #'+esc(r.expenseId)+'</p>'+esc(r.description)+'</section>'
    ).join(''):'<p>No manual paid expenses in this period.</p>');
   }catch(e){note(e.message);}
  });
  add('Review & submit',()=>$('sheetDraft').parentElement.scrollIntoView());
  if(!$('draftRecovery').hidden)add('Captured entries',()=>$('draftRecovery').scrollIntoView());
  for(const button of $('actions').children)if(!button.hidden)add(button.textContent,()=>button.click());
 }
 for(const id of ['drawers','refresh','print','export','logout'])if(!embedded||id!=='logout')add($(id).textContent,()=>$(id).click());
 $('toolMenu').showModal();
}
$('tools').onclick=$('moreTools').onclick=openTools;
$('closeTools').onclick=()=>$('toolMenu').close();
$('closeEntry').onclick=leaveEntry;
function render(){if(!sheet)return;renderLedger();$('totals').innerHTML=[['Balance B/F',sheet.balanceBf],['Income',sheet.totalIncome],['Receivables',sheet.totalReceivables],['Expenses',sheet.totalExpenses],['Payables',sheet.totalPayables],['Cash in hand',sheet.cashInHand],['Balance C/F',sheet.balanceCf]].map(([k,v])=>'<div class="metric">'+k+'<strong>'+money(v)+'</strong></div>').join('');$('sections').innerHTML=sheetHtml(sheet);recalculateChecks();$('updated').textContent='Updated '+time(stamp());}
async function refresh(afterPost=false){
 if(!workspace||!csrf)return false;
 if(refreshing){
  if(afterPost!==true)return false;
  await refreshing;
  return refresh(true);
 }
 refreshing=pollSheet();
 try{return await refreshing;}finally{refreshing=null;}
}
async function pollSheet(){
 const opened=workspace;try{await drain();const result=await call('POLL',{workspaceId:opened.workspaceId});if(workspace!==opened||result.revision<opened.revision)return;if(failedConnection){note();failedConnection=false;}workspace.revision=result.revision;sheet=result.sheet;online=true;
 if(!queue.length&&!debounce)restoreSharedFields(result.sharedFields);
 for(const draft of result.drafts)if(draft.formId!==editing?.formId)formRevisions.set(draft.formId,draft.revision);
 renderDrafts(result.drafts);render();if(!queue.length&&!debounce)state('Saved');return true;
 }catch(e){if(workspace!==opened)return;online=false;if(!e.status)failedConnection=true;state(queue.length?'Disconnected · Unsaved':'Disconnected');note(e.message);return false;}}
async function openWorkspace(ids=[],useDefaultRange=false){
 if(workspace){await flush();if(editing)throw new Error('Save or cancel the open entry before changing the sheet.');}
 const range=useDefaultRange?{}:{from:$('from').value,to:$('to').value};
 const result=await call('OPEN',{...range,cashDrawerSessionIds:ids});workspace=result;sheet=result.sheet;zone=result.storeZoneId;toggleDates(false);$('tools').hidden=false;online=true;$('zone').textContent=zone;
 $('from').value=result.from;$('to').value=result.to;
 formRevisions=new Map(result.drafts.map(d=>[d.formId,d.revision]));for(const q of queue.filter(q=>q.workspaceId===workspace.workspaceId))formRevisions.set(q.formId,Math.max(formRevisions.get(q.formId)||0,q.formRevision+1));
 notesForm=workspace.workspaceId;lastContent='';$('sheetDraft').reset();
 $('cashChecks').innerHTML=['cf','overseas'].map(kind=>'<fieldset><legend>'+ (kind==='cf'?'Balance C/F cash checker':'Separate overseas-order cash count')+'</legend><div class="controls">'+[5000,2000,1000,500,100,50,20].map(d=>'<label>GYD '+d+' notes<input name="'+kind+'_'+d+'" inputmode="numeric" value="0"></label>').join('')+'</div><p id="'+kind+'Result"></p>'+(kind==='overseas'?'<label>Shortage / overage reason<textarea name="overseasReason" maxlength="2000"></textarea></label>':'')+'</fieldset>').join('');

 restoreSharedFields(result.sharedFields);render();for(const button of $('actions').children)if(['SET_BALANCE_BF','RECOVER_LEGACY_CASH'].includes(button.dataset.change))button.hidden=!result.isAdmin||(button.dataset.change==='RECOVER_LEGACY_CASH'&&!permissions.includes('BALANCE_DRAWER'));renderDrafts(result.drafts);state(queue.length?'Unsaved':'Saved');if(tab==='history'&&!useDefaultRange)await loadHistory();
}
function restoreSharedFields(values={}){
 const form=$('sheetDraft');
 for(const input of form.elements)if(input.name){
  const value=values[input.name]??input.defaultValue??'';
  if(input.value!==value)input.value=value;
 }
 sharedFields=raw(form);
}
function renderDrafts(drafts){
 const entries=drafts.filter(d=>Object.hasOwn(definitions,d.content.kind)&&d.content.status==='editing'
  &&(!['SET_BALANCE_BF','RECOVER_LEGACY_CASH'].includes(d.content.kind)||workspace.isAdmin)
  &&(d.content.kind!=='RECOVER_LEGACY_CASH'||permissions.includes('BALANCE_DRAWER')));
 $('draftRecovery').hidden=!entries.length;$('draftEntries').replaceChildren();
 for(const draft of entries){const button=document.createElement('button');button.textContent='Resume '+definitions[draft.content.kind].title;button.onclick=()=>openEntry(draft.content.kind,draft).catch(e=>note(e.message));$('draftEntries').append(button);}
}
function fillForm(form,values={}){for(const [k,v]of Object.entries(values||{})){const input=form.elements.namedItem(k);if(input?.type==='checkbox')input.checked=input.value===String(v);else if(input)input.value=v??'';}}
const field=(name,label,type='text',options=[])=>({name,label,type,options});
const date=field('date','Date','date'),amount=field('amount','Amount (GYD)','text'),reference=field('reference','Reference'),reason=field('reason','Reason','textarea'),method=field('method','Payment method','select',['CASH','CARD','CHEQUE','MMG','BANK','OTHER']);
// Mirrors services.ExpenseCategories.OPTIONS, with free text for custom categories.
const expenseCategories=["Salary","Marketing","Electrical","Construction","Maintenance","Inventory / Supplies","Rent","Utilities","Internet / Telephone","Transport / Delivery","Fuel","Cleaning","Security","Professional Fees","Bank","Licences / Permits","Taxes / Government Fees","Insurance","Equipment / Furniture","Donations","Staff Welfare","Personal Expenses","Other"];
const definitions={
 ADD_EXPENSE:{title:'Log expense / payable',fields:[amount,date,field('category','Category','category'),field('payee','Payee'),field('status','Status','select',['PAID','UNPAID']),method,reference,field('description','Description','textarea')]},
 ADD_PAYABLE:{title:'Log account payable',fields:[date,field('payee','Account / vendor'),amount,field('description','Description','textarea')]},
 ADD_OTHER_INCOME:{title:'Log Other cash income',fields:[date,field('source','Income source'),amount,reference,field('description','Description','textarea')]},
 DELETE_EXPENSE:{title:'Delete manual expense / payable',query:'EXPENSES',fields:[field('row','Entry','select'),field('status','Status','select',['PAID','UNPAID'])]},
 DELETE_OTHER_INCOME:{title:'Delete Other income',query:'OTHER_INCOME',fields:[field('row','Entry','select')]},
 PAY_PAYABLE:{title:'Pay account payable',query:'PAYABLES',fields:[field('row','Payable','select'),date,amount,method,reference]},
 DEPOSIT_CHEQUE:{title:'Mark cheque deposited',query:'CHEQUES',fields:[field('row','Cheque','select'),field('notes','Notes','textarea')]},
 OVERSEAS_WITHDRAW:{title:'Overseas cash withdrawal',fields:[amount,reason]},
 SET_BALANCE_BF:{title:'Set Balance B/F · Administrator',fields:[amount]},
 RECOVER_LEGACY_CASH:{title:'Recover legacy cash · Administrator',fields:[field('sourceType','Source type','select',['SALES','CUSTOM_ORDER_PAYMENT','INVOICE_PAYMENT','CUSTOMER_ACCOUNT_TRANSACTION']),field('sourceId','Source ID'),reason]},
 REVISE:{title:'Edit latest submission',fields:[field('notes','Notes','textarea'),reason]},
 DRAWERS:{title:'Match drawer sessions',query:'DRAW_RANGES',fields:[]}
};
function inputHtml(f,value='',revision=false){
 const attr=revision?'data-field':'name';
 const props=attr+'="'+f.name+'" aria-label="'+esc(f.label)+'"';
 if(f.type==='category')return '<span class="categoryInput"><input '+props+' value="'+esc(value)+'" autocomplete="off" placeholder="Choose or type a category">'+
  '<select aria-label="Choose expense category"><option value="">Choose a category</option>'+expenseCategories.map(name=>'<option>'+esc(name)+'</option>').join('')+'</select>'+
  '<svg class="glyph" aria-hidden="true"><use href="#iChevronDown"/></svg></span>';
 if(f.type==='select'){
  const options=value&&!f.options.includes(value)?[value,...f.options]:f.options;
  return '<select '+props+'>'+options.map(o=>'<option'+(o===value?' selected':'')+'>'+esc(o)+'</option>').join('')+'</select>';
 }
 if(f.type==='textarea')return '<textarea '+props+' maxlength="5000">'+esc(value)+'</textarea>';
 return '<input '+props+' type="'+f.type+'" value="'+esc(value)+'" maxlength="5000"'+(f.name==='amount'?' inputmode="decimal"':'')+(f.name.endsWith('Id')?' readonly':'')+'>';
}
$('fields').addEventListener('change',event=>{
 const picker=event.target;
 if(!picker.matches('.categoryInput select')||!picker.value)return;
 const input=picker.previousElementSibling;
 input.value=picker.value;
 picker.value='';
 input.dispatchEvent(new Event('input',{bubbles:true}));
});

function readRevisionRows(){if(!editing||editing.change!=='REVISE')return null;const out={expenses:[],otherIncome:[]};for(const set of $('fields').querySelectorAll('[data-row-kind]')){const row={_rowId:set.dataset.rowId};for(const input of set.querySelectorAll('[data-field]'))row[input.dataset.field]=input.value;out[set.dataset.rowKind].push(row);}return out;}
function revisionRow(kind,value={}){const expense=kind==='expenses',fields=expense?['expenseId','expenseDate','category','payee','description','amount','paymentMethod','paymentReference','status']:['otherIncomeId','incomeDate','sourceName','description','amount','paymentReference'];const set=document.createElement('fieldset');set.dataset.rowKind=kind;set.dataset.rowId=value._rowId||crypto.randomUUID();set.innerHTML='<legend>'+ (expense?'Expense / payable':'Other income')+'</legend><div class="grid">'+fields.map(k=>{
 const label=k.replace(/([A-Z])/g,' $1');
 const f=k==='paymentMethod'?{...method,name:k}:k==='status'?field(k,'Status','select',['PAID','UNPAID']):field(k,label,k==='category'?'category':k.endsWith('Date')?'date':'text');
 return '<label>'+esc(label)+inputHtml(f,value[k]??(k==='status'?'PAID':k==='paymentMethod'?'CASH':k.endsWith('Date')?today():''),true)+'</label>';
}).join('')+'</div><button type="button">Remove row</button>';set.querySelector('button').onclick=()=>{set.remove();capture('REMOVE');};$('revisionRows').append(set);}
function entryRowKey(row){return row.expenseId!=null?'expense:'+row.expenseId:row.otherIncomeId!=null?'income:'+row.otherIncomeId:row.sourceType+':'+row.sourceId;}
async function openEntry(change,resume=null,context=null){
 if(editing)throw new Error('Finish the open entry first.');await flush();context=context||resume?.content.context;const def=definitions[change];if(resume)formRevisions.set(resume.formId,resume.revision);editing={change,formId:resume?.formId||crypto.randomUUID(),context,rows:[]};baseSheet=JSON.stringify(sheet);$('editorTitle').textContent=change==='ADD_EXPENSE'?'Add expense':def.title;$('saveEntry').textContent=change==='ADD_EXPENSE'?'Save expense':'Save';$('editorNotice').textContent='Draft changes are captured while you type.';
 const isExpense=change==='ADD_EXPENSE'||change==='ADD_PAYABLE';
 const currentDate=today();
 const entryDate=isExpense&&currentDate>workspace.to?workspace.to:isExpense&&currentDate<workspace.from?'':currentDate;
 $('fields').innerHTML=def.fields.map(f=>'<label>'+esc(f.label)+inputHtml(f,f.name==='date'?entryDate:'')+'</label>').join('');
 if(isExpense){
  const dateInput=$('entry').elements.namedItem('date');
  dateInput.min=workspace.from;dateInput.max=workspace.to;dateInput.required=true;
  $('editorNotice').textContent='Sheet dates · '+periodLabel(workspace.from,workspace.to)+(entryDate?'':' · Today is outside this period. Choose the correct date before posting.');
 }
 $('editor').showModal();$('editor').scrollTop=$('fields').scrollTop=0;$('fields').dataset.form=change;
 try{if(def.query){let rows=(await call('READ',{workspaceId:workspace.workspaceId,query:def.query})).rows;if(change==='DELETE_EXPENSE'){const unpaid=await call('READ',{workspaceId:workspace.workspaceId,query:'MANUAL_PAYABLES'});rows=[...rows,...unpaid.rows];}editing.rows=rows;
 if(change==='DRAWERS'){$('fields').innerHTML=rows.map(r=>'<label><input type="checkbox" name="drawer_'+r.sessionId+'" value="'+r.sessionId+'">'+esc(r.label+' · '+r.openedDate+' to '+r.closedDate+' · '+r.status)+'</label>').join('');if(permissions.includes('VIEW_DRAWER_HISTORY'))for(const r of rows){const button=document.createElement('button');button.type='button';button.textContent='History: '+r.label;button.onclick=async()=>{try{showViewer('Drawer count history',objectHtml(await call('READ',{workspaceId:workspace.workspaceId,query:'DRAWER_HISTORY',sessionId:r.sessionId})));}catch(e){note(e.message);}};$('fields').append(button);}}
 else $('entry').elements.namedItem('row').innerHTML='<option value="">Choose an entry</option>'+rows.map(r=>'<option value="'+esc(entryRowKey(r))+'">'+esc([r.expenseId||r.otherIncomeId||r.sourceId,r.payee||r.sourceName||r.label||r.sourceType,r.amount==null?'':money(r.amount)].filter(Boolean).join(' · '))+'</option>').join('');}
 if(change==='REVISE'){const controls=document.createElement('div');controls.innerHTML='<div id="revisionRows"></div><button id="addExpenseRow" type="button">Add expense / payable</button> <button id="addIncomeRow" type="button">Add income</button>';$('fields').append(controls);for(const row of resume?.content.rows?.expenses||context.expenses)revisionRow('expenses',row);for(const row of resume?.content.rows?.otherIncome||context.otherIncome)revisionRow('otherIncome',row);$('addExpenseRow').onclick=()=>{revisionRow('expenses');capture('ADD');};$('addIncomeRow').onclick=()=>{revisionRow('otherIncome');capture('ADD');};}
 fillForm($('entry'),resume?.content.values||(context?{notes:context.notes}:{}));capture('ADD');
 }catch(e){$('editorNotice').textContent=e.message;}
}
function payload(change,v){const row=editing?.rows?.find(candidate=>entryRowKey(candidate)===v.row);switch(change){
 case 'ADD_EXPENSE':return {expense:{expenseDate:v.date,category:v.category,payee:v.payee,description:v.description,amount:v.amount,paymentMethod:v.method,paymentReference:v.reference,status:v.status}};
 case 'ADD_PAYABLE':return payload('ADD_EXPENSE',{...v,category:'Accounts Payable',method:'OTHER',status:'UNPAID'});
 case 'ADD_OTHER_INCOME':return {income:{incomeDate:v.date,sourceName:v.source,description:v.description,amount:v.amount,paymentReference:v.reference}};
 case 'DELETE_EXPENSE':if(!row)throw new Error('Choose an entry.');return {expenseId:row.expenseId,status:row.status||v.status};
 case 'DELETE_OTHER_INCOME':if(!row)throw new Error('Choose an entry.');return {otherIncomeId:row.otherIncomeId};
 case 'PAY_PAYABLE':if(!row)throw new Error('Choose a payable.');return {expenseId:row.expenseId,paymentDate:v.date,paymentAmount:v.amount,paymentMethod:v.method,paymentReference:v.reference};
 case 'DEPOSIT_CHEQUE':if(!row)throw new Error('Choose a cheque.');return {cheque:row,notes:v.notes};
 case 'OVERSEAS_WITHDRAW':return {amount:v.amount,reason:v.reason};
 case 'SET_BALANCE_BF':return {amount:v.amount};
 case 'RECOVER_LEGACY_CASH':return {sourceType:v.sourceType,sourceId:Number(v.sourceId),reason:v.reason};
 case 'REVISE':{const rows=readRevisionRows();for(const list of Object.values(rows))for(const r of list){for(const k of ['expenseId','otherIncomeId'])if(k in r)r[k]=r[k]?Number(r[k]):null;if(!r.amount)throw new Error('Every row needs an amount.');}return {edit:{submissionId:editing.context.submissionId,expectedRevision:editing.context.eligibility.currentRevision,notes:v.notes,reason:v.reason,...rows}};}
 default:throw new Error('Unknown accounting action.');}}
async function finishAttempt(request){
 try{const result=await call('MUTATE',request);localStorage.removeItem(changePrefix+request.eventKey);attempts.delete(request.formId);renderPendingAccounting();return result;}
 catch(e){if(e.status===400||e.status===409){localStorage.removeItem(changePrefix+request.eventKey);attempts.delete(request.formId);renderPendingAccounting();}throw e;}
}
function renderPendingAccounting(){$('pendingAccounting').hidden=!attempts.size;$('pendingAccountingRows').replaceChildren();for(const request of attempts.values()){const button=document.createElement('button');button.textContent='Check '+request.change.replaceAll('_',' ').toLowerCase();button.onclick=async()=>{button.disabled=true;try{await finishAttempt(request);await refresh();note('The original accounting request is confirmed.');if(editing?.formId===request.formId){editing=null;$('editor').close();}}catch(e){note(e.message);}finally{button.disabled=false;}};$('pendingAccountingRows').append(button);}}
async function post(change,value,formId){
 const prior=attempts.get(formId);
 if(prior){if(JSON.stringify(prior.payload)!==JSON.stringify(value))throw new Error('Check the previous save before changing or posting this entry again.');return finishAttempt(prior);}
 await flush();if(editing&&JSON.stringify(sheet)!==baseSheet)throw new Error('Store totals changed while this entry was open. Cancel, review the current sheet, and resume your captured entry.');
 const request={workspaceId:workspace.workspaceId,eventKey:crypto.randomUUID(),expectedRevision:workspace.revision,change,payload:value,...(change==='SUBMIT'?{}:{formId})};
 localStorage.setItem(changePrefix+request.eventKey,JSON.stringify(request));attempts.set(formId,request);renderPendingAccounting();return finishAttempt(request);
}

$('entry').addEventListener('input',schedule);$('entry').addEventListener('change',schedule);$('entry').addEventListener('focusout',()=>capture('LEAVE'));$('sheetDraft').addEventListener('input',()=>{recalculateChecks();schedule();});$('sheetDraft').addEventListener('focusout',()=>{if(!editing)capture('LEAVE');});
$('entry').onsubmit=async e=>{e.preventDefault();$('saveEntry').disabled=true;try{if(editing.change==='DRAWERS'){await flush();const ids=Object.entries(raw($('entry'))).filter(([k])=>k.startsWith('drawer_')).map(([,v])=>Number(v));const ranges=editing.rows.filter(r=>ids.includes(r.sessionId));enqueue('COMMIT',editing.formId,{...content(),status:'posted'});await drain();editing=null;$('editor').close();if(ranges.length){$('from').value=ranges.map(r=>r.openedDate).sort()[0];$('to').value=ranges.map(r=>r.closedDate).sort().at(-1);}await openWorkspace(ids);return;}
 const current=editing,body=payload(current.change,raw($('entry')));
 const receipt=await post(current.change==='ADD_PAYABLE'?'ADD_EXPENSE':current.change,body,current.formId);
 editing=null;$('editor').close();
 if(body.expense){
  const {expenseDate,status,amount}=body.expense;
  const key=status==='UNPAID'?'payables':'expenses';
  selectSection(key);
  const refreshed=await refresh(true);
  const id=receipt?.expenseId;
  if(!id){note('No expense number returned. Check the sheet before entering it again.');return;}
  const message=sections[key]+' · #'+id+' · '+money(amount)+' · '+expenseDate;
  note(message+(refreshed?' saved. Matching entries are grouped by category and payee.':' saved. Refresh to see updated totals. Do not enter it again.'));
 }else{await refresh(true);note('Accounting change saved.');}
 }catch(e){$('editorNotice').textContent=e.message;if(e.status===409)await refresh();}finally{$('saveEntry').disabled=false;}};
async function cancelEntry(){if(!editing)return;capture('LEAVE');enqueue('CANCEL',editing.formId,{...content(),status:'cancelled'});try{await drain();editing=null;$('editor').close();await refresh();}catch(e){$('editorNotice').textContent=e.message+' Cancellation is retained in the retry queue.';}}
async function leaveEntry(){try{await flush();editing=null;$('editor').close();await refresh();note('Draft kept. No accounting change posted. Resume it under Captured entries.');}catch(e){$('editorNotice').textContent=e.message;}}
$('keepEntry').onclick=leaveEntry;$('cancelEntry').onclick=cancelEntry;$('editor').addEventListener('cancel',e=>{e.preventDefault();leaveEntry();});$('clearEntry').onclick=()=>{$('entry').reset();for(const input of $('entry').querySelectorAll('input:not([readonly]):not([type="checkbox"]),textarea'))input.value='';capture('CLEAR');};
$('submit').onclick=async()=>{const button=$('submit');button.disabled=true;try{await flush();const values=raw($('sheetDraft')),counts={};for(const d of [5000,2000,1000,500,100,50,20]){const value=Number(values['overseas_'+d]);if(!Number.isSafeInteger(value)||value<0)throw new Error('Enter a non-negative whole quantity for every overseas denomination.');counts[d]=value;}const result=await post('SUBMIT',{notes:values.notes,overseasCashCheck:{denominations:counts,expected:sheet.overseasCash?.carriedForward||0,reason:values.overseasReason}},notesForm);await openWorkspace([],true);await choose('saved');note('Balance sheet #'+result.submissionId+' submitted.'+(result.emailWarning?' '+result.emailWarning:result.email?.message?' '+result.email.message:''));}catch(e){note(e.message);if(e.status===409)await refresh();}finally{button.disabled=false;}};
function recalculateChecks(){if(!sheet)return;const values=raw($('sheetDraft'));for(const kind of ['cf','overseas']){const target=$(kind+'Result');if(!target)continue;let total=0,valid=true;for(const d of [5000,2000,1000,500,100,50,20]){const n=Number(values[kind+'_'+d]);if(!Number.isSafeInteger(n)||n<0)valid=false;total+=d*n;}const expected=kind==='cf'?sheet.balanceCf:sheet.overseasCash?.carriedForward||0;target.textContent=valid?'Counted '+money(total)+' · Expected '+money(expected)+' · Difference '+money(total-Number(expected)):'Enter non-negative whole note quantities.';}}
async function showConflict(){const pending=queue[0];if(!pending)return;const latest=await call('POLL',{workspaceId:pending.workspaceId});showViewer('Unsent entry conflict','<p>The earlier entry changed in another window. Both versions can be retained; this action posts no accounting transaction.</p><h3>Your unsent input</h3>'+objectHtml(pending.content)+'<h3>Latest captured entry</h3>'+objectHtml(latest.drafts.find(d=>d.formId===pending.formId)?.content)+'<button id="preserveConflict">Preserve my input as a separate captured entry</button>');$('preserveConflict').onclick=async()=>{try{const old=pending.formId,next=crypto.randomUUID();let revision=0;for(const event of queue.filter(e=>e.workspaceId===pending.workspaceId&&e.formId===old)){localStorage.removeItem(queueKey+'.'+event.eventKey);event.content.conflictOf={formId:old,formRevision:event.formRevision,eventKey:event.eventKey};event.formId=next;event.formRevision=revision++;event.eventKey=crypto.randomUUID();}if(editing?.formId===old)editing.formId=next;if(notesForm===old)notesForm=next;formRevisions.set(next,revision);blocked=false;online=true;persist();await drain();$('viewer').close();await refresh();note('Both entries are preserved. Review the current sheet before posting.');}catch(e){note(e.message);}};}
function showViewer(title,html){$('viewerTitle').textContent=title;$('viewerContent').innerHTML=html;if(!$('viewer').open)$('viewer').showModal();}
$('closeViewer').onclick=()=>$('viewer').close();
async function loadSaved(){const result=await call('READ',{query:'SUBMISSIONS'});$('savedRows').replaceChildren();for(const row of result.rows){const wrap=document.createElement('div');wrap.className='event';const button=document.createElement('button');button.textContent=row.periodStart+' – '+row.periodEnd+' · '+row.submittedByName+' · Revision '+row.revisionNo+' · '+money(row.balanceCf);button.onclick=async()=>{try{const result=await call('READ',{query:'SUBMISSION',submissionId:row.submissionId});showViewer('Saved sheet #'+row.submissionId,'<p>'+esc(result.sheet.notes)+'</p>'+savedSummary(result.sheet)+sheetHtml(result.sheet));}catch(e){note(e.message);}};wrap.append(button);
 if(permissions.includes('EDIT_BALANCE_SHEET')){const edit=document.createElement('button');edit.textContent='Edit latest';edit.onclick=async()=>{try{const result=await call('READ',{query:'EDIT_CONTEXT',submissionId:row.submissionId});if(!result.context.eligibility.editable)throw new Error(result.context.eligibility.lockReason);$('from').value=result.context.periodStart;$('to').value=result.context.periodEnd;await openWorkspace();await openEntry('REVISE',null,result.context);}catch(e){note(e.message);}};wrap.append(edit);}
 if(permissions.includes('VIEW_BALANCE_SHEET_HISTORY')){const revisions=document.createElement('button');revisions.textContent='Submission revisions';revisions.onclick=async()=>{try{showViewer('Submission revisions',objectHtml((await call('READ',{query:'REVISION_HISTORY',submissionId:row.submissionId})).rows));}catch(e){note(e.message);}};wrap.append(revisions);}$('savedRows').append(wrap);}}
function historyWorkspace(){return $('historySheet').value||workspace.workspaceId;}
async function loadHistorySheets(){const data=await call('READ',{query:'WORKSPACES'});$('historySheet').innerHTML=data.rows.map(w=>'<option value="'+esc(w.workspaceId)+'">'+esc(w.from+' – '+w.to+(w.cashDrawerSessionIds.length?' · Drawers '+w.cashDrawerSessionIds.join(', '):' · All drawers'))+'</option>').join('');$('historySheet').value=workspace.workspaceId;}
$('historySheet').onchange=()=>loadHistory().catch(e=>note(e.message));
async function loadHistory(more=false){const result=await call('HISTORY',{workspaceId:historyWorkspace(),employee:$('employeeFilter').value,date:$('dateFilter').value,eventType:$('actionFilter').value,...(more&&historyRows.length?{before:historyRows.at(-1).eventId}:{})});historyRows=more?[...historyRows,...result.events]:result.events;selected=[];$('compare').disabled=true;$('timeline').replaceChildren();for(const row of historyRows){const div=document.createElement('div');div.className='event';const check=document.createElement('input');check.type='checkbox';check.setAttribute('aria-label','Compare revision '+row.revision);check.onchange=()=>{if(check.checked){if(selected.length===2){check.checked=false;return;}selected.push(row.eventId);}else selected=selected.filter(v=>v!==row.eventId);$('compare').disabled=selected.length!==2;};const button=document.createElement('button');button.innerHTML=esc(row.eventType+' · Revision '+row.revision)+'<span>'+esc(row.employee+' · '+(row.device||'Store server')+' · Received '+time(row.receivedAt))+'</span>'+(row.capturedAt?'<span>Captured '+esc(time(row.capturedAt))+'</span>':'');button.onclick=async()=>{try{const result=await call('EVENT',{workspaceId:historyWorkspace(),eventId:row.eventId});showViewer('Revision '+row.revision,changesHtml(result.before,result.after)+snapshotHtml(result.after));}catch(e){note(e.message);}};div.append(check,button);$('timeline').append(div);}$('moreHistory').hidden=!result.hasMore;}
function changes(a,b,path=''){if(JSON.stringify(a)===JSON.stringify(b))return [];
 if(Array.isArray(a)&&Array.isArray(b)){const key=row=>row&&typeof row==='object'?row.formId||row.rowId||row._rowId||(row.expenseId!=null?'expense '+row.expenseId:row.otherIncomeId!=null?'income '+row.otherIncomeId:row.sourceId!=null?row.sourceType+' '+row.sourceId:null):null;const all=[...a,...b];if(all.length&&all.every(v=>key(v)!=null)&&new Set(a.map(key)).size===a.length&&new Set(b.map(key)).size===b.length)return changes(Object.fromEntries(a.map(v=>[key(v),v])),Object.fromEntries(b.map(v=>[key(v),v])),path);}
if(a&&b&&typeof a==='object'&&typeof b==='object'){return [...new Set([...Object.keys(a),...Object.keys(b)])].flatMap(k=>changes(a[k],b[k],path?path+'.'+k:k));}return [{path,before:a,after:b}];}
function changesHtml(a,b){const list=changes(a,b);return '<h3>What changed</h3>'+(list.length?list.map(d=>'<div class="diff '+(d.before===undefined?'added':d.after===undefined?'removed':'')+'"><b>'+esc(d.path)+'</b><br>'+esc(JSON.stringify(d.before)??'Absent')+' → '+esc(JSON.stringify(d.after)??'Removed')+'</div>').join(''):'<p>No differences</p>');}
function snapshotHtml(value){return '<h3>Complete snapshot</h3>'+savedSummary(value.sheet)+sheetHtml(value.sheet)+'<section class="card"><h3>Pending input, source rows and selection</h3>'+objectHtml(Object.fromEntries(Object.entries(value).filter(([k])=>k!=='sheet')))+'</section>';}
$('compare').onclick=async()=>{try{const ids=[...selected].sort((a,b)=>a-b),a=await call('EVENT',{workspaceId:workspace.workspaceId,eventId:ids[0]}),b=await call('EVENT',{workspaceId:workspace.workspaceId,eventId:ids[1]});showViewer('Compare snapshots',changesHtml(a.after,b.after));}catch(e){note(e.message);}};
async function choose(next){tab=next;window.scrollTo(0,0);for(const id of ['current','saved','history'])$(id).hidden=id!==next;for(const button of document.querySelectorAll('[data-tab]'))button.setAttribute('aria-pressed',String(button.dataset.tab===next));if(next==='saved')await loadSaved();if(next==='history'){await loadHistorySheets();await loadHistory();}}
for(const button of document.querySelectorAll('[data-tab]'))button.onclick=async()=>{
 try{
  if(button.dataset.tab==='current')await openWorkspace([],true);
  await choose(button.dataset.tab);
 }catch(e){note(e.message);}
};
$('filterHistory').onclick=()=>loadHistory().catch(e=>note(e.message));$('moreHistory').onclick=()=>loadHistory(true).catch(e=>note(e.message));$('apply').onclick=()=>openWorkspace().catch(e=>note(e.message));$('refresh').onclick=()=>refresh();$('drawers').onclick=()=>openEntry('DRAWERS').catch(e=>note(e.message));$('print').onclick=()=>window.print();$('export').onclick=()=>{if(!sheet)return;const rows=[['Section','Description','Amount'],...Object.keys(sections).flatMap(k=>(sheet[k]||[]).map(r=>[sections[k],r.label||r.transaction||r.sourceId||'',r.amount]))];const csv=rows.map(r=>r.map(v=>'"'+String(v??'').replace(/^[=+@\-]/,"'$&").replaceAll('"','""')+'"').join(',')).join('\r\n');const url=URL.createObjectURL(new Blob([csv],{type:'text/csv;charset=utf-8'}));const a=document.createElement('a');a.href=url;a.download='balance-sheet-'+$('from').value+'.csv';a.click();setTimeout(()=>URL.revokeObjectURL(url),1000);};
async function boot(){try{const token=new URLSearchParams(location.hash.slice(1)).get('activate');if(location.hash)history.replaceState(null,'',location.pathname);if(token)await api('activate',{token});const session=await api('auth/session');csrf=session.csrfToken;userId=session.userId;permissions=session.permissions||[];if(!permissions.includes('BALANCE_SHEET'))throw new Error('Your role needs Balance Sheet access.');queueKey='smartstock.balanceSheet.drafts.'+userId;changePrefix='smartstock.balanceSheet.accounting.'+userId+'.';attempts.clear();for(const key of Object.keys(localStorage).filter(k=>k.startsWith(changePrefix))){const request=JSON.parse(localStorage.getItem(key));attempts.set(request.formId,request);}renderPendingAccounting();try{queue=Object.keys(localStorage).filter(k=>k.startsWith(queueKey+'.')).map(k=>JSON.parse(localStorage.getItem(k))).sort((a,b)=>a.capturedAt.localeCompare(b.capturedAt)||a.formRevision-b.formRevision);}catch{throw new Error('The local draft queue needs review before starting. It has been retained.');}blocked=false;online=true;await choose('current');$('auth').hidden=true;$('workspace').hidden=false;$('logout').hidden=false;$('historyTab').hidden=!permissions.includes('VIEW_BALANCE_SHEET_HISTORY');$('actions').replaceChildren();for(const [change,def]of Object.entries(definitions)){if(['DRAWERS','REVISE'].includes(change))continue;const button=document.createElement('button');button.textContent=def.title;button.dataset.change=change;button.onclick=()=>openEntry(change).catch(e=>note(e.message));$('actions').append(button);}await drain();workspace=null;await openWorkspace([],true);note();}catch(e){note(e.message);}}
$('activateBrowser').onsubmit=async e=>{e.preventDefault();const value=$('activationLink').value.trim();$('activationLink').value='';try{let token=value;if(value.includes('://')){const link=new URL(value);if(link.protocol!=='https:'||!['deckers.gy','timeclock.deckers.gy','balancesheet.deckers.gy','ordersmanagement.deckers.gy','inventory.deckers.gy','overseasshipping.deckers.gy'].includes(link.hostname))throw new Error('Paste an activation link issued by the store server.');token=new URLSearchParams(link.hash.slice(1)).get('activate');}if(!token||!/^[A-Za-z0-9_-]{20,200}$/.test(token))throw new Error('Paste a complete, unused activation link.');await api('activate',{token});$('activation').open=false;note('Browser activated. Sign in with your SmartStock account.');}catch(error){note(error.message);}};
$('login').onsubmit=async e=>{e.preventDefault();const password=$('password').value;$('password').value='';try{const result=await api('auth/login',{identifier:$('identifier').value,password});if(result.mfaRequired){preauth=result.preauth;$('login').hidden=true;$('mfa').hidden=false;$('mfaSecret').textContent=result.secret||'';$('mfaQr').hidden=!result.qrCode;if(result.qrCode)$('mfaQr').src=result.qrCode;}else await boot();}catch(e){note(e.message);}};
$('mfa').onsubmit=async e=>{e.preventDefault();const code=$('code').value;$('code').value='';try{await api('auth/verify',{preauth,code});preauth='';$('mfaSecret').textContent='';$('mfaQr').removeAttribute('src');$('mfa').hidden=true;await boot();}catch(e){note(e.message);}};
$('logout').onclick=async()=>{try{await flush();await api('auth/logout');csrf='';workspace=null;sheet=null;editing=null;sharedFields={};$('sheetDraft').reset();$('tools').hidden=true;$('workspace').hidden=true;$('auth').hidden=false;$('login').hidden=false;$('logout').hidden=true;$('sections').replaceChildren();$('timeline').replaceChildren();$('viewerContent').replaceChildren();state('Signed out');}catch(e){note(e.message);}};
setInterval(()=>{if(!document.hidden&&csrf)refresh();},2000);document.addEventListener('visibilitychange',()=>{if(document.hidden){if(workspace)capture('LEAVE');}else refresh();});window.addEventListener('online',()=>refresh());window.addEventListener('beforeunload',e=>{if(workspace)capture('LEAVE');if(queue.length||debounce){e.preventDefault();e.returnValue='';}});
boot();
})();
