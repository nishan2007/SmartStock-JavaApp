const $=s=>document.querySelector(s),colors=['#ed8256','#d46ac8','#75bd62','#e2c52b','#9575cd','#ef6f79'];
function scheduleLunchEnd(entry) {
  if (!entry.lunchStartTime) return null;
  const [hour, minute] = entry.lunchStartTime.split(':').map(Number);
  const end = (hour * 60 + minute + (entry.lunchDurationMinutes ?? 45)) % (24 * 60);
  return [Math.floor(end / 60), end % 60].map(value => String(value).padStart(2, '0')).join(':');
}
// Export only the loaded period; no extra employee or store data is fetched.
function exportDays(snapshot,start,end){const result=[];for(let date=copy(start);date<=end;date=add(date,1)){const key=iso(date);result.push({date,holiday:(snapshot.holidays||[]).find(h=>h.holidayDate===key)?.name,assignments:(snapshot.days||[]).find(d=>d.date===key)?.assignments||[]})}return result}
// Both export layouts use only the already authorized, loaded snapshot.
let exportLogoPromise;
function exportLogo(){
 return exportLogoPromise??=new Promise(resolve=>{
  const image=new Image();
  const finish=logo=>{
   clearTimeout(timeout);
   image.onload=image.onerror=null;
   if(!logo)exportLogoPromise=null;
   resolve(logo);
  };
  const timeout=setTimeout(()=>finish(null),1500);
  image.onload=()=>finish(image);
  image.onerror=()=>finish(null);
  image.src='/scheduler/logo.png';
 });
}
function scheduleImage(snapshot,selection,logo){
 const canvas=document.createElement('canvas'),ctx=canvas.getContext('2d');if(!ctx)throw new Error('Image export is unavailable in this browser.');
 const days=exportDays(snapshot,selection.start,selection.end),weekly=selection.mode==='week',width=2100,pad=48,cell=weekly?248:276,gap=12,navy='#17324d',teal='#078897',muted='#536a82',border='#c9d5e2';
 const font=(size,bold=false)=>{ctx.font=(bold?'700 ':'400 ')+size+'px "Segoe UI",sans-serif'};
 function wrap(value,max,size,bold=false){font(size,bold);const lines=[];let line='';for(const ch of String(value??'')){if(ch==='\n'){lines.push(line);line='';continue}if(line&&ctx.measureText(line+ch).width>max){lines.push(line);line=''}line+=ch}lines.push(line);return lines}
 const time=value=>{if(!value)return null;const m=/^(\d{1,2}):(\d{2})/.exec(value);if(!m)return String(value);const h=+m[1];return (h%12||12)+(m[2]==='00'?'':':'+m[2])+(h<12?' AM':' PM')};
 const shift=a=>a.workingAtStore?'Working at\n'+a.workingAtStore:a.shiftStartTime&&a.shiftEndTime?time(a.shiftStartTime)+' – '+time(a.shiftEndTime):'Shift not assigned';
 const lunch=a=>a.lunchStartTime?'Lunch '+time(a.lunchStartTime)+' – '+time(scheduleLunchEnd(a)):'Lunch not set';
 const accent=a=>colors[Math.abs(Number(a.userId)||0)%colors.length];
 const employees=new Map();days.forEach(d=>d.assignments.forEach(a=>employees.set(String(a.userId),a)));
 const people=[...employees.values()].sort((a,b)=>String(a.displayName).localeCompare(String(b.displayName)));
 const dataLines=(a,w,withName)=>[...(withName?wrap(a.displayName,w,25,true).map(text=>({text,size:25,bold:true})):[]),...wrap(shift(a),w,23,true).map(text=>({text,size:23,bold:true})),...(a.workingAtStore?[]:wrap(lunch(a),w,21).map(text=>({text,size:21})))];
 const storeLines=wrap(selection.store,width-500,30,true),top=Math.max(220,167+(storeLines.length-1)*34+30);
 const headerHeight=Math.max(80,...days.map(d=>d.holiday?60+wrap(d.holiday,cell-28,18,true).length*21:80));
 const rows=people.map(person=>{const cells=days.map(d=>d.assignments.filter(a=>String(a.userId)===String(person.userId)).flatMap(a=>dataLines(a,cell-28,false)));return{person,cells,height:Math.max(136,wrap(person.displayName,240,30,true).length*37+32,...cells.map(lines=>lines.length*31+32))}});
 const offset=(days[0].date.getDay()+6)%7,slots=offset+days.length,semiRows=[];
 for(let i=0;i<Math.ceil(slots/7);i++){const entries=Array.from({length:7},(_,j)=>days[i*7+j-offset]);semiRows.push({entries,height:Math.max(210,...entries.filter(Boolean).map(d=>100+wrap(d.holiday||'',cell-32,21,true).length*(d.holiday?27:0)+d.assignments.reduce((n,a)=>n+dataLines(a,cell-40,true).length*31+22,0)))})}
 const contentHeight=weekly?headerHeight+Math.max(150,rows.reduce((sum,r)=>sum+r.height,0)):semiRows.reduce((sum,r)=>sum+r.height+gap,64);
 const height=top+contentHeight+110;if(height>16000||width*height>24000000)throw new Error('This schedule is too large for one image. Try a smaller period.');
 canvas.width=width;canvas.height=height;
 const box=(x,y,w,h,fill)=>{ctx.fillStyle=fill;ctx.fillRect(x,y,w,h)};
 const text=(value,x,y,size=24,bold=false,color=navy)=>{font(size,bold);ctx.fillStyle=color;ctx.fillText(value,x,y)};
 const lines=(items,x,y)=>items.forEach((line,i)=>text(line.text,x,y+i*31,line.size,line.bold,line.size===21?muted:navy));
 box(0,0,width,height,'#fff');
 if(logo){const scale=Math.min(340/logo.width,125/logo.height);ctx.drawImage(logo,pad,36,logo.width*scale,logo.height*scale)}
 const titleX=logo?440:pad;
 text('Employee Schedule',titleX,85,52,true);storeLines.forEach((line,i)=>text(line,titleX,133+i*34,30,true,teal));
 const dateFormat={month:'short',day:'numeric',year:'numeric'};
 text(selection.start.toLocaleDateString('en-GB',dateFormat)+' – '+selection.end.toLocaleDateString('en-GB',dateFormat),titleX,167+(storeLines.length-1)*34,26);
 box(pad,top-4,width-pad*2,4,teal);
 if(weekly){let y=top+20;box(pad,y,260+days.length*cell,headerHeight,teal);text('Employee',pad+20,y+49,28,true,'#fff');days.forEach((d,i)=>{const x=pad+260+i*cell;text(d.date.toLocaleDateString('en-GB',{weekday:'short',day:'numeric',month:'short'}),x+14,y+32,24,true,'#fff');if(d.holiday)wrap(d.holiday,cell-28,18,true).forEach((line,j)=>text(line,x+14,y+54+j*21,18,true,'#fff'))});y+=headerHeight;
  if(!rows.length)text('No employees scheduled for this period.',pad+20,y+70,28);
  rows.forEach(row=>{const color=accent(row.person);box(pad,y,8,row.height,color);wrap(row.person.displayName,230,30,true).forEach((line,i)=>text(line,pad+22,y+47+i*37,30,true));days.forEach((d,i)=>{const x=pad+260+i*cell;box(x,y,cell,row.height,color+'18');box(x,y,1,row.height,border);if(row.cells[i].length)lines(row.cells[i],x+14,y+42);else text('OFF',x+14,y+48,25,true,muted)});box(pad,y+row.height-1,260+days.length*cell,1,border);y+=row.height});
 }else{let y=top+20;for(let i=0;i<7;i++){box(pad+i*(cell+gap),y,cell,48,navy);text(['Monday','Tuesday','Wednesday','Thursday','Friday','Saturday','Sunday'][i],pad+i*(cell+gap)+14,y+33,24,true,'#fff')}y+=60;
  semiRows.forEach(row=>{row.entries.forEach((d,i)=>{if(!d)return;const x=pad+i*(cell+gap);box(x,y,cell,row.height,d.date.getDay()===0?'#f1f5f9':'#f8fafc');text(d.date.toLocaleDateString('en-GB',{day:'numeric',month:'short'}),x+14,y+36,27,true);let cy=y+70;if(d.holiday){const holiday=wrap(d.holiday,cell-32,21,true);holiday.forEach((line,k)=>text(line,x+14,cy+k*27,21,true,'#a22e91'));cy+=holiday.length*27}
   if(!d.assignments.length)text('Not scheduled',x+14,cy+28,23,false,muted);
   d.assignments.forEach(a=>{const items=dataLines(a,cell-40,true),h=items.length*31+14,color=accent(a);box(x+10,cy,cell-20,h,color+'18');box(x+10,cy,5,h,color);lines(items,x+22,cy+28);cy+=h+8})});y+=row.height+gap});
 }
 box(pad,height-84,width-pad*2,1,border);text(weekly?'OFF = Not scheduled':'Times shown are local store times.',pad,height-49,21,false,muted);text('Prepared with SmartStock',width-430,height-49,23,true,teal);text('Schedule is subject to change. Please check for updates before each shift.',pad,height-18,19,false,muted);return canvas;
}
let exportedImage=null;
$('#exportSchedule').onclick=async()=>{const button=$('#exportSchedule');button.disabled=true;notice('');try{const {exportPeriod:selection,snapshot}=state;if(!selection)throw new Error('Wait for the selected schedule to finish loading.');const canvas=scheduleImage(snapshot,selection,await exportLogo());const blob=await new Promise((resolve,reject)=>canvas.toBlob(value=>value?resolve(value):reject(new Error('Could not create the image.')),'image/png'));exportedImage={blob,name:`schedule-${selection.locationId}-${iso(selection.start)}-to-${iso(selection.end)}.png`};$('#exportPreview').src=canvas.toDataURL('image/png');$('#exportMessage').textContent='';$('#exportDialog').showModal()}catch(error){notice(error.message)}finally{button.disabled=!state.exportPeriod}};
$('#exportClose').onclick=()=>$('#exportDialog').close();
$('#exportDialog').addEventListener('close',()=>{exportedImage=null;$('#exportPreview').removeAttribute('src')});
$('#exportDownload').onclick=()=>{if(!exportedImage)return;const url=URL.createObjectURL(exportedImage.blob),link=document.createElement('a');link.href=url;link.download=exportedImage.name;link.click();setTimeout(()=>URL.revokeObjectURL(url),60000);$('#exportMessage').textContent='PNG download requested. You can open it from Downloads and save it to Photos.'};
$('#exportShare').onclick=async()=>{if(!exportedImage)return;const file=new File([exportedImage.blob],exportedImage.name,{type:'image/png'});try{if(navigator.canShare?.({files:[file]})){await navigator.share({files:[file],title:'Employee Schedule'})}else{$('#exportMessage').textContent='Sharing images is not supported here. Use Download PNG, or touch and hold the preview to save it.'}}catch(error){if(error.name!=='AbortError')$('#exportMessage').textContent='Could not open sharing. Use Download PNG instead.'}};
const state={csrf:'',locations:[],employees:[],shifts:[],editable:false,selfOnly:false,periodMode:localStorage.getItem('scheduler-period-v2')||'week',detailMode:localStorage.getItem('scheduler-layout')||'detailed',anchor:today(),device:localStorage.getItem('scheduler-device')||'auto'},pendingKeys=new Map();
function today(){const d=new Date();d.setHours(12,0,0,0);return d}function copy(d){return new Date(d.getFullYear(),d.getMonth(),d.getDate(),12)}function add(d,n){const x=copy(d);x.setDate(x.getDate()+n);return x}function monday(d){const x=copy(d);x.setDate(x.getDate()-((x.getDay()+6)%7));return x}function iso(d){return `${d.getFullYear()}-${String(d.getMonth()+1).padStart(2,'0')}-${String(d.getDate()).padStart(2,'0')}`}function esc(v){return String(v??'').replace(/[&<>"']/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]))}function uuid(){return crypto.randomUUID()}
function period(){if(state.periodMode==='week'){const start=monday(state.anchor);return{start,end:add(start,6)}}const first=state.anchor.getDate()<=15;return{start:new Date(state.anchor.getFullYear(),state.anchor.getMonth(),first?1:16,12),end:first?new Date(state.anchor.getFullYear(),state.anchor.getMonth(),15,12):new Date(state.anchor.getFullYear(),state.anchor.getMonth()+1,0,12)}}
function move(direction){const {start}=period();if(state.periodMode==='week')state.anchor=add(start,direction*7);else if(direction<0)state.anchor=start.getDate()===16?new Date(start.getFullYear(),start.getMonth(),1,12):new Date(start.getFullYear(),start.getMonth()-1,16,12);else state.anchor=start.getDate()===1?new Date(start.getFullYear(),start.getMonth(),16,12):new Date(start.getFullYear(),start.getMonth()+1,1,12)}
async function api(path,body={},mutate=false){if(!navigator.onLine)throw new Error('You are offline. No changes were saved. Reconnect before editing.');const headers={'Content-Type':'application/json'};if(state.csrf)headers['X-CSRF-Token']=state.csrf;const key=path+JSON.stringify(body);if(mutate){if(!pendingKeys.has(key))pendingKeys.set(key,uuid());headers['Idempotency-Key']=pendingKeys.get(key)}const response=await fetch('/scheduler/api/v1/'+path,{method:'POST',headers,credentials:'same-origin',body:JSON.stringify(body)}),json=await response.json().catch(()=>({error:{message:'The server returned an invalid response.'}}));if(!response.ok||!json.ok){if(response.status<500&&response.status!==429)pendingKeys.delete(key);if(['SESSION_REQUIRED','SESSION_EXPIRED','PREAUTH_EXPIRED','AUTH_FAILED','SCHEDULER_STOPPED','ACCOUNT_DENIED','SCHEDULER_WEB_DENIED'].includes(json.error?.code)){state.csrf='';show('login')}throw new Error(json.error?.message||'Request failed')}pendingKeys.delete(key);return json.data}
function show(id){['login','mfa','app'].forEach(x=>$('#'+x).classList.toggle('hidden',x!==id));$('#logout').classList.toggle('hidden',id!=='app')}function notice(message){$('#notice').textContent=message;$('#notice').classList.toggle('hidden',!message)}async function run(fn){notice('');try{return await fn()}catch(error){notice(error.message);throw error}}
function device(mode){state.device=mode;document.body.dataset.device=mode;localStorage.setItem('scheduler-device',mode);const phone=mode==='phone'||(mode==='auto'&&matchMedia('(max-width:760px)').matches);$('#phoneMode').classList.toggle('active',phone);$('#desktopMode').classList.toggle('active',!phone)}$('#desktopMode').onclick=()=>device('browser');$('#phoneMode').onclick=()=>device('phone');device(state.device);
$('#loginForm').onsubmit=e=>{e.preventDefault();run(async()=>{const d=await api('auth/login',{identifier:$('#identifier').value,password:$('#password').value});$('#password').value='';if(d.csrfToken){state.csrf=d.csrfToken;show('app');await bootstrap();return}state.preauth=d.preauth;$('#enroll').classList.toggle('hidden',!d.enrollmentRequired);$('#mfaHelp').textContent=d.enrollmentRequired?'Scan this code with an authenticator app, then enter the six-digit code.':'Enter the six-digit code from your authenticator app.';if(d.enrollmentRequired){$('#mfaQr').src=d.qrCode;$('#mfaSecret').textContent=d.secret}show('mfa')}).catch(()=>{})};
$('#mfaForm').onsubmit=e=>{e.preventDefault();run(async()=>{const d=await api('auth/verify',{preauth:state.preauth,code:$('#code').value});state.csrf=d.csrfToken;show('app');await bootstrap()}).catch(()=>{})};$('#logout').onclick=()=>run(async()=>{await api('auth/logout',{},true);state.csrf='';show('login')}).catch(()=>{});
async function bootstrap(){const d=await api('scheduler/bootstrap');state.locations=d.locations;state.editable=!!d.editable;state.selfOnly=!!d.selfOnly;$('#location').innerHTML=d.locations.map(x=>`<option value="${x.locationId}">${esc(x.name)}</option>`).join('');const defaultStore=d.locations.find(x=>Number(x.locationId)===Number(d.defaultLocationId));if(defaultStore)$('#location').value=String(defaultStore.locationId);$('#periodMode').value=state.periodMode;$('#detailMode').value=state.detailMode;$('#scheduleHelp').textContent=state.selfOnly?`Viewing ${d.displayName||'your'} schedule. This account has read-only access.`:'Assign employees to a shift and lunch time for each day.';['auto','shifts','clear','phoneShifts','phoneClear','holiday'].forEach(id=>$('#'+id)?.classList.toggle('hidden',!state.editable));document.querySelector('.phone-nav')?.classList.toggle('hidden',!state.editable);await load()}
async function load(){const ticket=state.loadTicket=(state.loadTicket||0)+1;$('#exportSchedule').disabled=true;state.exportPeriod=null;const p=period(),locationId=+$('#location').value,d=await run(()=>api('scheduler/snapshot',{locationId,start:iso(p.start),end:iso(p.end)}));if(ticket!==state.loadTicket)return;state.employees=d.employees;state.shifts=d.shifts;state.snapshot=d;state.exportPeriod={...p,locationId,mode:state.periodMode,store:$('#location').selectedOptions[0]?.textContent||''};$('#range').textContent=p.start.toLocaleDateString(undefined,{month:'short',day:'numeric'})+' – '+p.end.toLocaleDateString(undefined,{month:'short',day:'numeric',year:'numeric'});render();$('#exportSchedule').disabled=false}
function render(){
  const p=period(),holidays=new Map((state.snapshot.holidays||[]).map(h=>[h.holidayDate,h]));
  const byDate=new Map((state.snapshot.days||[]).map(d=>[d.date,d.assignments]));
  const count=Math.round((p.end-p.start)/86400000)+1,current=iso(today()),days=$('#days');
  const canTransfer=state.editable && state.locations.length>1;
  days.className=`days ${state.periodMode} ${state.detailMode==='compact'?'compact':''}`;
  days.innerHTML=Array.from({length:count},(_,i)=>{
    const date=add(p.start,i),key=iso(date),holiday=holidays.get(key),rows=byDate.get(key)||[];
    const cards=rows.map((a,j)=>{
      const hours=`${esc(a.shiftStartTime)}–${esc(a.shiftEndTime)}`;
      const details=a.workingAtStore
        ? `<small class="compact-time">At ${esc(a.workingAtStore)}</small><small>Working at ${esc(a.workingAtStore)}</small>`
        : `<small>${esc(a.shiftName)} · ${hours}</small><small>Lunch ${a.lunchStartTime?`${esc(a.lunchStartTime)}–${esc(scheduleLunchEnd(a))}`:'not set'}</small><small class="compact-time">${hours}</small>`;
      const attrs=`data-date="${key}" data-user="${a.userId}"`;
      const actions=state.editable && !a.workingAtStore
        ? `<div class="assignment-actions"><button class="edit" ${attrs}>Edit</button><button class="remove" ${attrs}>Remove</button>${canTransfer?`<button class="assign-store" ${attrs}>Assign to other store</button>`:''}</div>`
        : '';
      return `<div class="assignment" style="--employee:${colors[(Number(a.userId)||j)%colors.length]}"><strong>${esc(a.displayName)}</strong>${details}${actions}</div>`;
    }).join('');
    return `<section class="day${key===current?' today':''}${holiday?' holiday':''}"><div class="day-header"><div><h3>${date.toLocaleDateString(undefined,{weekday:'long'})}</h3><span class="day-date">${date.toLocaleDateString(undefined,{month:'short',day:'numeric'})}${date.getDay()===0?' · Manual only':''}${key===current?' · Today':''}</span>${holiday?`<span class="holiday-name">${esc(holiday.name)}</span>`:''}</div>${state.editable?`<button class="holiday-button" data-date="${key}" data-name="${esc(holiday?.name||'')}" aria-label="${holiday?'Edit':'Add'} holiday">▣</button>`:''}</div><div class="assignment-list">${cards||`<p class="empty">${holiday?'Closed · manual scheduling only':'Not scheduled'}</p>`}</div>${state.editable?`<button class="add" data-date="${key}">+ Add employee</button>`:''}</section>`;
  }).join('');
  const total=[...byDate.values()].reduce((sum,rows)=>sum+rows.filter(a=>!a.workingAtStore).length,0);
  $('#scheduleStatus').textContent=`${total} scheduled work day${total===1?'':'s'} · ${$('#location').selectedOptions[0]?.textContent||''}`;
  days.querySelectorAll('.add').forEach(b=>b.onclick=()=>assignmentDialog(b.dataset.date));
  days.querySelectorAll('.edit').forEach(b=>b.onclick=()=>assignmentDialog(b.dataset.date,b.dataset.user));
  days.querySelectorAll('.remove').forEach(b=>b.onclick=()=>removeAssignment(b.dataset.date,+b.dataset.user));
  days.querySelectorAll('.assign-store').forEach(b=>b.onclick=()=>assignStoreDialog(b.dataset.date,+b.dataset.user));
  days.querySelectorAll('.holiday-button').forEach(b=>b.onclick=()=>holidayDialog(b.dataset.date,b.dataset.name));
}
function assignStoreDialog(date,userId){
  const locationId=state.snapshot.scope.locationId;
  const stores=state.locations.filter(store=>store.locationId!==locationId);
  const preferred=stores.find(store=>store.name.toLowerCase().replace(/[^a-z]/g,'').includes('rosehall')) ?? stores[0];
  if(!preferred)return;
  const assignment=state.snapshot.days.find(day=>day.date===date)?.assignments.find(row=>row.userId===userId);
  if(!assignment)return;
  const options=stores.map(store=>`<option value="${store.locationId}" ${store===preferred?'selected':''}>${esc(store.name)}</option>`).join('');
  openDialog('Assign to other store',`<p>${esc(assignment.displayName)} · ${esc(date)}</p><label>Destination store<select id="destinationStore">${options}</select></label><p id="storeAssignmentError" role="alert" hidden></p>`,async()=>{
    const error=$('#storeAssignmentError');
    error.hidden=true;
    try{
      await mutate('ASSIGN_TO_STORE',{locationId,destinationLocationId:+$('#destinationStore').value,userId,date});
    }catch(failure){
      error.textContent=failure.message;
      error.hidden=false;
      throw failure;
    }
  },'Assign');
}
function removeAssignment(date, userId) {
  if (!confirm('Remove this employee and recalculate the remaining lunches for the day?')) return;
  mutate('REMOVE_EMPLOYEE', {locationId:+$('#location').value, userId, date}).catch(() => {});
}
function fields(employeeOptions, shiftId, lunch='12:30', duration=45) {
  const employees = employeeOptions.map(e => `<option value="${e.userId}">${esc(e.displayName)}</option>`).join('');
  const shifts = state.shifts.filter(s => s.active).map(s => `<option value="${s.shiftId}" ${String(s.shiftId) === String(shiftId) ? 'selected' : ''}>${esc(s.name)} (${esc(s.startTime)}–${esc(s.endTime)})</option>`).join('');
  const durations = [45, 30].map(value => `<option value="${value}" ${duration === value ? 'selected' : ''}>${value} minutes</option>`).join('');
  return `<label>Employee<select id="fEmployee">${employees}</select></label>
    <label>Shift<select id="fShift">${shifts}</select></label>
    <label>Lunch starts<input id="fLunch" type="time" value="${esc(lunch || '12:30')}" required></label>
    <label>Lunch duration<select id="fLunchDuration">${durations}</select></label>`;
}
function openDialog(title,html,save,saveLabel='Save'){state.editSnapshot=state.snapshot;$('#dialogTitle').textContent=title;$('#dialogBody').innerHTML=html;const dialog=$('#dialog'),button=$('#dialogSave');button.textContent=saveLabel;button.disabled=false;dialog.showModal();button.onclick=async e=>{e.preventDefault();button.disabled=true;try{await save();dialog.close()}catch(error){notice(error.message)}finally{button.disabled=false}}}
function assignmentDialog(date,userId){
  const rows=state.snapshot.days.find(x=>x.date===date)?.assignments||[];
  const old=rows.find(x=>String(x.userId)===String(userId));
  const employees=old?[old]:state.employees.filter(e=>!rows.some(row=>row.workingAtStore&&row.userId===e.userId));
  if(!employees.length){notice('No employees are available to schedule for this day.');return}
  openDialog(old?'Edit assignment':'Add employee',fields(employees,old?.shiftId,old?.lunchStartTime,old?.lunchDurationMinutes),()=>mutate(old?'UPDATE_ASSIGNMENT':'ADD_EMPLOYEES',{locationId:+$('#location').value,date,start:date,userId:+$('#fEmployee').value,employee:state.employees.find(e=>e.userId===+$('#fEmployee').value),shiftId:$('#fShift').value,lunchStart:$('#fLunch').value,lunchDurationMinutes:+$('#fLunchDuration').value}));
  if(old)$('#fEmployee').disabled=true;
}
async function mutate(action,data){const snapshot=$('#dialog').open?state.editSnapshot:state.snapshot;await run(()=>api('scheduler/update',{action,...data,scope:snapshot.scope,revision:snapshot.revision},true));await load()}
$('#location').onchange=load;$('#periodMode').onchange=()=>{state.periodMode=$('#periodMode').value;localStorage.setItem('scheduler-period-v2',state.periodMode);state.anchor=today();load()};$('#detailMode').onchange=()=>{state.detailMode=$('#detailMode').value;localStorage.setItem('scheduler-layout',state.detailMode);render()};$('#prev').onclick=()=>{move(-1);load()};$('#next').onclick=()=>{move(1);load()};$('#today').onclick=()=>{state.anchor=today();load()};
function holidayDialog(date=iso(period().start),name=''){openDialog('Manage holiday',`<label>Date<input id="hDate" type="date" value="${esc(date)}"></label><label>Name<input id="hName" value="${esc(name||'Holiday')}"></label><label>Action<select id="hAction"><option value="SAVE_HOLIDAY">Save holiday</option>${name?'<option value="REMOVE_HOLIDAY">Remove holiday</option>':''}</select></label>`,()=>mutate($('#hAction').value,{date:$('#hDate').value,name:$('#hName').value}))}$('#holiday').onclick=()=>holidayDialog();
function clearSchedule(){const p=period(),start=iso(p.start),end=iso(p.end);if(confirm(`Clear every assignment from ${start} through ${end}? Shifts and holidays will remain.`))mutate('CLEAR',{locationId:+$('#location').value,start,end,confirmation:`${start}/${end}`}).catch(()=>{})}$('#clear').onclick=clearSchedule;$('#phoneClear').onclick=clearSchedule;
function shiftDialog(){openDialog('Manage shifts',`<label>Shift<select id="sExisting"><option value="">Create new</option>${state.shifts.map(s=>`<option value="${s.shiftId}">${esc(s.name)}${s.active?'':' (inactive)'}</option>`).join('')}</select></label><label>Name<input id="sName" required></label><label>Start<input id="sStart" type="time" value="08:00"></label><label>End<input id="sEnd" type="time" value="17:00"></label><label>Action<select id="sAction"><option value="save">Save</option><option value="toggle">Activate / deactivate</option><option value="up">Move up</option><option value="down">Move down</option></select></label>`,async()=>{const id=$('#sExisting').value,action=$('#sAction').value,selected=state.shifts.find(s=>String(s.shiftId)===id);if(action==='save')return mutate('SAVE_SHIFT',{locationId:+$('#location').value,shiftId:id||null,name:$('#sName').value,startTime:$('#sStart').value,endTime:$('#sEnd').value,active:selected?selected.active:true,displayOrder:selected?.displayOrder||0});if(!selected)throw new Error('Select an existing shift.');if(action==='toggle')return mutate('SAVE_SHIFT',{locationId:+$('#location').value,shiftId:id,name:selected.name,startTime:selected.startTime,endTime:selected.endTime,active:!selected.active,displayOrder:selected.displayOrder});const ids=state.shifts.map(s=>s.shiftId),from=ids.findIndex(x=>String(x)===id),to=action==='up'?from-1:from+1;if(to<0||to>=ids.length)return;[ids[from],ids[to]]=[ids[to],ids[from]];return mutate('SHIFT_ORDER',{locationId:+$('#location').value,shiftIds:ids})});$('#sExisting').onchange=()=>{const s=state.shifts.find(x=>String(x.shiftId)===$('#sExisting').value);if(s){$('#sName').value=s.name;$('#sStart').value=s.startTime;$('#sEnd').value=s.endTime}}}$('#shifts').onclick=shiftDialog;$('#phoneShifts').onclick=shiftDialog;
const defaultFirstLunch = '11:30';
const defaultMinimumWorking = 1;
const firstLunchOptions = ['11:30','11:45','12:00','12:15','12:30','12:45','13:00','13:15','13:30','13:45','14:00'];
const autoDateLabel = date => new Date(`${date}T12:00`).toLocaleDateString(undefined, {weekday:'short', month:'short', day:'numeric'});
const autoLunchLabel = time => new Date(`2000-01-01T${time}`).toLocaleTimeString(undefined, {hour:'numeric', minute:'2-digit'});

function autoPreview({proposal}, settings) {
  const proposed = proposal.entries.filter(entry => entry.proposed);
  const lunchRows = proposed.map(entry => `<li>${esc(autoDateLabel(entry.workDate))} · ${esc(entry.displayName)} · ${entry.lunchStartTime ? `${esc(autoLunchLabel(entry.lunchStartTime))}–${esc(autoLunchLabel(scheduleLunchEnd(entry)))} (${entry.lunchDurationMinutes ?? 45} min)` : 'Lunch not set'}</li>`).join('');
  const coverage = proposal.dailyCoverage || [];
  const settingsChanges = coverage.filter(day => day.lunchSettingsChanged).length;
  const minimumRows = coverage.filter(day => day.minimumWorkingDuringLunch > defaultMinimumWorking)
    .map(day => `<li>${esc(autoDateLabel(day.workDate))} · At least ${esc(day.minimumWorkingDuringLunch)} working during lunch</li>`).join('');
  const warnings = proposal.warnings.map(warning => `<p><b>${esc(warning.level)}</b> ${warning.workDate ? `${esc(autoDateLabel(warning.workDate))} · ` : ''}${esc(warning.message)}</p>`).join('');
  openDialog('Auto Schedule preview', `<p>${proposed.length} proposed assignments</p>
    ${settingsChanges ? `<p>Lunch settings to save for ${settingsChanges} ${settingsChanges === 1 ? 'day' : 'days'}</p>` : ''}
    <button type="button" class="ghost" id="editAutoSettings">Adjust lunch settings by day</button>
    ${minimumRows ? `<ul>${minimumRows}</ul>` : ''}
    ${lunchRows ? `<details class="auto-lunches" open><summary>Proposed lunches</summary><ul>${lunchRows}</ul></details>` : ''}${warnings}`, async () => {
    await api('scheduler/auto-apply', {proposalId:proposal.proposalId}, true);
    await load();
  }, 'Apply schedule');
  $('#dialogSave').disabled = (!proposed.length && !settingsChanges) || proposed.some(entry => !entry.lunchStartTime)
    || coverage.some(day => day.lunchCoverageBlocked);
  $('#editAutoSettings').onclick = () => {
    $('#dialog').close();
    autoSchedule(settings);
  };
}

function autoSchedule(settings = {}) {
  const p = period();
  const locationId = +$('#location').value;
  const timeZone = state.locations.find(location => Number(location.locationId) === locationId)?.timezone || 'America/New_York';
  let storeToday = iso(today());
  try {
    const parts = new Intl.DateTimeFormat('en', {timeZone, year:'numeric', month:'2-digit', day:'2-digit'}).formatToParts();
    const date = Object.fromEntries(parts.map(part => [part.type, part.value]));
    storeToday = `${date.year}-${date.month}-${date.day}`;
  } catch (error) {
    if (!(error instanceof RangeError)) throw error;
  }
  const employeeIds = new Set(settings.employeeIds ?? state.employees.filter(employee => !employee.administrator).map(employee => employee.userId));
  const choices = state.employees.map(employee => `<label class="employee-choice"><input type="checkbox" name="autoEmployee" value="${employee.userId}" ${employeeIds.has(employee.userId) ? 'checked' : ''}><span>${esc(employee.displayName)}${employee.administrator ? ' <small>(administrator)</small>' : ''}</span></label>`).join('');
  const holidays = new Set((state.snapshot.holidays || []).map(holiday => holiday.holidayDate));
  const assignmentsByDate = new Map((state.snapshot.days || []).map(day => [day.date, day.assignments]));
  const lunchRows = [];
  for (let day = p.start; day <= p.end; day = add(day, 1)) {
    const date = iso(day);
    if (date < storeToday || day.getDay() === 0 || holidays.has(date)) continue;
    const dayAssignments = assignmentsByDate.get(date) || [];
    const savedFirstLunch = dayAssignments.map(entry => entry.dayFirstLunch).filter(Boolean).sort().at(-1);
    const savedMinimum = Math.max(defaultMinimumWorking, ...dayAssignments.map(entry => entry.dayMinimumWorking ?? defaultMinimumWorking));
    const selected = settings.firstLunchStarts?.[date] ?? savedFirstLunch ?? defaultFirstLunch;
    const options = firstLunchOptions.map(time => `<option value="${time}" ${time === selected ? 'selected' : ''}>${esc(autoLunchLabel(time))}</option>`).join('');
    const minimum = settings.minimumWorkingByDate?.[date] ?? savedMinimum;
    lunchRows.push(`<fieldset class="auto-lunch-day"><legend>${esc(autoDateLabel(date))}</legend>
      <label>First lunch<select name="firstLunch" data-date="${date}">${options}</select></label>
      <label>Minimum working<input type="number" name="minimumWorking" data-date="${date}" min="1" max="2147483647" step="1" value="${esc(minimum)}" required></label>
    </fieldset>`);
  }
  openDialog('Auto Schedule', `<p>Select the employees to include.</p><div class="employee-choices">${choices || '<p>No active employees are available.</p>'}</div>
    ${lunchRows.length ? `<details class="auto-lunches" ${settings.employeeIds ? 'open' : ''}><summary>Lunch settings by day</summary>
      <p>By default, lunch starts at ${esc(autoLunchLabel(defaultFirstLunch))} and at least one employee stays on duty.</p>${lunchRows.join('')}</details>` : ''}`, async () => {
    const employeeIds = [...document.querySelectorAll('input[name="autoEmployee"]:checked')].map(input => +input.value);
    if (!employeeIds.length) throw new Error('Select at least one employee.');
    const firstLunchStarts = Object.fromEntries([...document.querySelectorAll('select[name="firstLunch"]')]
      .map(input => [input.dataset.date, input.value]));
    const minimums = [...document.querySelectorAll('input[name="minimumWorking"]')];
    if (minimums.some(input => !input.validity.valid)) throw new Error('Enter a positive whole number for each staffing minimum.');
    const minimumWorkingByDate = Object.fromEntries(minimums.map(input => [input.dataset.date, input.valueAsNumber]));
    const preview = await run(() => api('scheduler/auto-generate', {
      locationId, start:iso(p.start), end:iso(p.end), employeeIds, firstLunchStarts, minimumWorkingByDate
    }, true));
    setTimeout(() => autoPreview(preview, {employeeIds, firstLunchStarts, minimumWorkingByDate}), 0);
  }, 'Generate preview');
}
$('#auto').onclick = () => autoSchedule();
(async()=>{if('serviceWorker'in navigator)navigator.serviceWorker.register('/scheduler/sw.js');try{const d=await api('auth/session');state.csrf=d.csrfToken;show('app');await bootstrap()}catch{show('login')}})();
