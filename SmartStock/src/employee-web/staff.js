(() => {
 const $=id=>document.getElementById(id), view=$('view'), feedback=$('feedback');
 const esc=v=>String(v??'').replace(/[&<>"']/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
 const paths={plus:'M12 3v18M3 12h18',next:'m8 4 8 8-8 8',back:'m16 4-8 8 8 8',
  search:'M18 10a8 8 0 1 1-16 0 8 8 0 1 1 16 0Zm-2 6 6 6',
  filter:'M3 6h4m5 0h9M3 18h9m5 0h4M12 6a2.5 2.5 0 1 1-5 0 2.5 2.5 0 1 1 5 0ZM17 18a2.5 2.5 0 1 1-5 0 2.5 2.5 0 1 1 5 0Z'};
 const icon=k=>`<svg aria-hidden="true" viewBox="0 0 24 24"><path d="${paths[k]}"/></svg>`;
 const btn=(cmd,label,style='soft',id='')=>`<button type="button" class="${style}" data-cmd="${cmd}" data-id="${esc(id)}">${label}</button>`;
 const options=(items,v)=>items.map(([k,label])=>`<option value="${esc(k)}" ${String(k)===String(v)?'selected':''}>${esc(label)}</option>`).join('');
 const select=(id,label,items,v,attr='')=>`<label>${label}<select id="${id}" name="${id}" ${attr}>${options(items,v)}</select></label>`;
 const input=(k,label,v='',type='text',attr='')=>`<label>${label}<input type="${type}" name="${k}" id="${k}" value="${esc(v)}" ${attr}></label>`;
 const statuses={PENDING:'Submitted',UNDER_REVIEW:'Under review',INTERVIEW:'Interview',INFORMATION_REQUESTED:'Information requested',APPROVING:'Hiring in progress',APPROVED:'Hired',REJECTED:'Not selected',WITHDRAWN:'Withdrawn'};
 const pending=a=>!['APPROVED','REJECTED','WITHDRAWN'].includes(a.status);
 const filters={store:'',role:'',status:'',review:'',query:'',appQuery:''}, photos=new Map();
 let data,detail,applicant,application,apps=false,dirty=false,busy=false,source,draft,timer;
 const uid=()=>({userId:detail.employee.userId}), reg=()=>({registrationId:applicant.id});
 const stores=ids=>data.stores.filter(s=>ids.includes(s.locationId)).map(s=>s.name).join(', ');
 const status=active=>`<span class="status ${active?'active':''}">${active?'Active':'Inactive'}</span>`;
 const back=(cmd='list',label=apps?'Applications':'Employees')=>btn(cmd,icon('back')+esc(label),'back');
 function notice(message,error=false){
   clearTimeout(timer);feedback.hidden=!message;feedback.className=error?'error':'';feedback.textContent=message||'';
   if(message&&!error)timer=setTimeout(()=>feedback.hidden=true,4000);
 }
 async function api(action,body={}){
   const response=await fetch('/employees/api/v1/staff',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({action,...body})});
   const result=await response.json();
   if(!result.ok)throw Error(result.error?.message||'Could not reach the store.');
   return result.data;
 }
 async function run(work){
   if(busy)return;
   busy=true;notice();view.inert=true;
   const wait=setTimeout(()=>notice('Working…'),450);
   try{await work();if(feedback.textContent==='Working…')notice();}
   catch(e){if(e.name!=='AbortError')notice(e.message,true);}
   finally{clearTimeout(wait);busy=false;view.inert=false;}
 }
 function page(html){dirty=false;view.innerHTML=html;window.scrollTo(0,0);portraits();}
 window.addEventListener('beforeunload',e=>{if(dirty||busy)e.preventDefault();});
 function portrait(name,id){
   return `<span class="portrait" ${id?'data-photo="'+Number(id)+'"':''}>${esc(name.split(/\s+/).map(p=>p[0]).slice(0,2).join('').toUpperCase())}</span>`;
 }
 function portraits(){
   const queue=[...view.querySelectorAll('[data-photo]')];
   async function load(){
     while(queue.length){
       const node=queue.shift(),id=Number(node.dataset.photo);
       if(!node.isConnected)continue;
       if(!photos.has(id))photos.set(id,api('PHOTO',{userId:id}).catch(()=>null));
       const photo=await photos.get(id);
       if(photo?.image&&node.isConnected){
         const img=document.createElement('img');img.alt='';img.src=photo.image;node.replaceChildren(img);
       }
     }
   }
   for(let i=0;i<3;i++)load();
 }
 async function refresh(){data=await api('LIST');photos.clear();directory();}
 function directory(){
   applicant=application=detail=source=draft=null;
   const count=data.applications.filter(pending).length;
   const filtered=apps?filters.review:filters.store||filters.role||filters.status;
   page(`<div class="line"><h1>Employees</h1>${btn('add',icon('plus')+'Add','primary')}</div>
     <div class="tabs"><button data-cmd="directory" aria-pressed="${!apps}">Directory</button>
     <button data-cmd="applications" aria-pressed="${apps}">Applications <span class="count">${count}</span></button></div>
     <div class="tools"><div class="search">${icon('search')}<input type="search" id="query" aria-label="Search" placeholder="Search ${apps?'applications':'employees'}" value="${esc(apps?filters.appQuery:filters.query)}"></div>
     <button class="filter" aria-label="Filters" aria-expanded="false" aria-pressed="${!!filtered}" data-cmd="filter">${icon('filter')}</button></div>
     <div id="filters" class="card stack" hidden>${apps?select('review','Status',[['','All applications'],...Object.entries(statuses)],filters.review):
       select('store','Store',[['','All stores'],...data.stores.map(s=>[s.locationId,s.name])],filters.store)+
       select('role','Role',[['','All roles'],...data.roles.map(r=>[r,r])],filters.role)+
       select('status','Status',[['','All employees'],['true','Active'],['false','Inactive']],filters.status)}
       <div class="tools">${btn('reset','Reset')}${btn('filter','Done','primary')}</div></div>
     ${apps?`<div class="actions">${btn('link','Registration link / QR')}</div>`:''}
     <div id="rows" class="list"></div><div class="actions">${btn('refresh','Refresh','back')}</div>`);
   $('query').oninput=()=>{filters[apps?'appQuery':'query']=$('query').value;rows();};
   $('filters').onchange=e=>{filters[e.target.name]=e.target.value;rows();};
   rows();
 }
 function rows(){
   const q=$('query').value.trim().toLowerCase();
   const match=(...v)=>v.join(' ').toLowerCase().includes(q);
   const html=apps?data.applications.filter(a=>(!filters.review||a.status===filters.review)&&match(a.firstName,a.lastName,a.email,a.phone)).map(a=>
     btn('application',`<span class="info"><b>${esc(a.firstName+' '+a.lastName)}</b><small>${esc(a.email)}</small><small>${esc(a.submittedAt.slice(0,10))}</small></span><span class="appStatus">${esc(statuses[a.status])}</span>${icon('next')}`,'row',a.id)):
     data.employees.filter(e=>(!filters.store||e.locations.includes(+filters.store))&&(!filters.role||e.role===filters.role)&&
       (!filters.status||String(e.active)===filters.status)&&match(e.name,e.username,e.nickname,e.role,stores(e.locations))).map(e=>
       btn('profile',`${portrait(e.name,e.photo&&e.userId)}<span class="info"><b>${esc(e.name)}</b><small>${esc(e.role)}</small><small>${esc(stores(e.locations)||'Unassigned')}</small></span>${status(e.active)}${icon('next')}`,'row',e.userId));
   $('rows').innerHTML=html.join('')||'<p class="empty">No matching records.</p>';portraits();
 }
 async function profile(userId){
   detail=await api('DETAIL',{userId});
   const e=detail.employee;
   const item=(key,label,sub)=>btn(key,`<span>${label}<small>${esc(sub)}</small></span>${icon('next')}`,'pair');
   page(`${back()}<div class="line"><h1>Employee details</h1>${btn('edit','Edit','primary')}</div>
     <div class="card stack"><div class="tools">${portrait(e.fullName,e.photoUrl&&e.userId)}<div><h2>${esc(e.fullName)}</h2><small>${esc(e.role)} · ${esc(e.username)}</small>${status(e.active)}</div></div>
     <div>${esc(e.email)}<br>${esc(e.phone)}</div></div>
     ${e.socialProfiles?.length?`<div class="card stack"><h2>Social profiles</h2>
       ${e.socialProfiles.map(p=>`<div><a href="${esc(p.url)}" target="_blank" rel="noopener noreferrer">${esc(p.platform)} · ${esc(p.handle)}</a>
       <small>${e.active&&p.allowTag?'Tagging allowed':'Do not tag'}</small>
       ${e.active&&p.allowTag?btn('copySocial',['Instagram','TikTok'].includes(p.platform)?'Copy tag':'Copy profile link','soft',p.platform):''}</div>`).join('')}</div>`:''}
     <div class="card">${item('edit','Personal details','Contact, photo and identification')}
     ${item('employment','Employment',e.role+' · Hired '+(e.hireDate||'—'))}
     ${item('stores','Assigned stores',stores(detail.stores.filter(s=>s.assigned).map(s=>s.locationId)))}
     ${item('pay','Pay settings',e.compensationType.toLowerCase())}
     ${item('badge','Employee badge','Preview, print, PDF and Apple Wallet')}
     ${item('access','Account access',e.active?'Login attempts and deactivation':'Inactive since '+(e.deactivationDate||'—'))}</div>`);
 }
 function edit(section){
   const e=detail?.employee||applicant||{},pay=detail?.payroll,setting=pay?.pending||pay?.current;
   const field=(k,label,type='text',attr='')=>input(k,label,e[k],type,attr);
   const assignments=detail?.stores||data.stores;
   source=null;draft={};
   page(`${detail?back('profile',e.fullName):applicant?back('application','Application'):back()}
   <h1>${detail?'Edit employee':applicant?'Hire applicant':'Add employee'}</h1>
   <form id="employee">
    <section class="card fields"><h2 class="wide">Personal details</h2>
    ${field('firstName','First name','text','required')}${field('lastName','Last name','text','required')}
    ${field('middleName','Middle name')}${field('nickname','Nickname')}
    ${field('dateOfBirth','Date of birth','date',applicant?'required':'')}
    ${field('phone','Phone','tel',detail?'':'required')}
    <div class="wide">${field('email','Email','email',applicant?'readonly required':'required')}</div>
    ${field('username','Username','text','required autocomplete="off"')}
    ${applicant?'':field('password',detail?'New password (optional)':'Password','password','minlength="8" autocomplete="new-password" '+(detail?'':'required'))}
    </section>
    <section class="card stack"><h2>Photo &amp; ID</h2>
     ${e.photoUrl?`<div class="tools" id="existing">${portrait(e.fullName,e.userId)}${btn('reframe','Reframe')}</div>`:''}
     ${input('photo','Badge photo','','file','accept="image/jpeg,image/png"')}
     <div class="stack" id="frame" hidden><canvas id="preview" width="660" height="760"></canvas>
       ${input('zoom','Zoom',.85,'range','min=".1" max="6" step=".01"')}
       ${input('x','Horizontal position',0,'range','min="-3" max="3" step=".01"')}
       ${input('y','Vertical position',0,'range','min="-3" max="3" step=".01"')}</div>
     ${btn('clearPhoto','Clear photo')}
     ${applicant?'<small>Identification will be attached from the application.</small>':
       input('document','ID card document','','file','accept="application/pdf,image/jpeg,image/png"')+
       `<div class="tools">${e.idCardUrl?btn('id','Open existing ID'):''}${btn('clearDocument','Clear ID')}</div>`}
    </section>
    <section class="card fields" id="employment"><h2 class="wide">Employment</h2>
      ${select('role','Role',[['','Select role'],...data.roles.map(r=>[r,r])],e.role,'required')}
      ${input('hireDate','Hire date',e.hireDate||data.today,'date','required')}
      ${applicant?'':`<label class="check"><input type="checkbox" id="active" ${e.active!==false?'checked':''}>Active</label>`}
    </section>
    <section class="card stack" id="stores"><h2>Assigned stores</h2>
     <input type="search" id="storeSearch" aria-label="Search stores" placeholder="Search stores">
     ${assignments.map(s=>`<label class="check"><input type="checkbox" name="locations" value="${s.locationId}" ${(detail?s.assigned:s.locationId===(e.locationId||data.store))?'checked':''}><span>${esc(s.name)}<small>${esc(s.address)}</small></span></label>`).join('')}
    </section>
    <section class="card stack" id="pay"><h2>Pay settings</h2>
     ${select('compensationType','Pay type',[['HOURLY','Hourly'],['SALARY','Salary per pay period'],['DAILY','Daily']],e.compensationType)}
     ${input('salary','Pay rate',e.salary,'number','min="0" step=".01" required')}
     ${select('payrollPeriodType','Pay period',[['SEMI_MONTHLY','Semi-monthly'],['WEEKLY','Weekly'],['FOUR_MONTH_BLOCKS','Four blocks per month']],setting?.periodType)}
     ${input('workHourLimit','Work hour limit',setting?.workHourLimit||80,'number','min=".01" step=".01" required')}
     <small id="rules"></small>
     ${pay?.current?`<small>Current period · ${esc(pay.current.periodType.replaceAll('_',' ').toLowerCase())} since ${esc(pay.current.effectiveFrom)}</small>`:''}
     ${pay?.pending?`<small>Scheduled change · ${esc(pay.pending.effectiveFrom)}</small>`:''}
    </section>
    <div class="actions">${btn('clear','Reset')}<button class="primary" type="submit">${applicant?'Hire employee':detail?'Save changes':'Add employee'}</button></div>
   </form>`);
   const form=$('employee');
   form.oninput=()=>dirty=true;
   $('storeSearch').oninput=()=>form.querySelectorAll('[name=locations]').forEach(n=>n.parentElement.hidden=!n.parentElement.textContent.toLowerCase().includes($('storeSearch').value.toLowerCase()));
   let generated='';
   if(!detail)$('firstName').oninput=$('lastName').oninput=()=>{
     if(!$('username').value||$('username').value===generated){
       const first=$('firstName').value.trim(),last=$('lastName').value.trim();
       generated=first&&last?first[0].toUpperCase()+'-'+last:'';
       $('username').value=generated;
     }
   };
   if(applicant)$('firstName').oninput();
   function rules(){
     const kind=$('compensationType').value;
     $('salary').parentElement.firstChild.textContent={HOURLY:'Hourly rate',SALARY:'Salary per period',DAILY:'Daily rate'}[kind];
     $('payrollPeriodType').parentElement.hidden=kind==='DAILY';
     $('workHourLimit').parentElement.hidden=kind!=='HOURLY';
     $('rules').textContent=kind==='HOURLY'?'Hour limit changes apply to the current pay period.':kind==='DAILY'?'Semi-monthly · No overtime':'Paid in full each period · No overtime';
   }
   $('compensationType').onchange=rules;rules();
   $('payrollPeriodType').onchange=()=>$('workHourLimit').value=$('payrollPeriodType').value==='SEMI_MONTHLY'?80:40;
   $('photo').onchange=()=>run(async()=>{if($('photo').files.length)await frame(await readFile($('photo').files[0]));});
   form.onsubmit=event=>{
     event.preventDefault();
     run(async()=>{
       const employee={...draft};
       for(const key of ['firstName','lastName','middleName','nickname','email','phone','username','hireDate','compensationType','salary','role','payrollPeriodType','workHourLimit'])employee[key]=$(key).value.trim();
       if($('password')?.value)employee.password=$('password').value;
       employee.active=$('active')?.checked??true;
       employee.dateOfBirth=$('dateOfBirth').value||null;
       employee.locationIds=[...form.querySelectorAll('[name=locations]:checked')].map(n=>+n.value);
       if(!employee.locationIds.length)throw Error('Assign at least one store.');
       if(employee.compensationType==='DAILY')employee.payrollPeriodType='SEMI_MONTHLY';
       employee.payrollSettingChanged=!setting||employee.payrollPeriodType!==setting.periodType||+employee.workHourLimit!==+setting.workHourLimit;
       if(source){employee.image=source.src.split(',')[1];employee.photoFrame=JSON.stringify(framing());}
       if($('document')?.files.length)employee.document=(await readFile($('document').files[0])).split(',')[1];
       if((employee.image?.length||0)+(employee.document?.length||0)>17*1024*1024)throw Error('Choose smaller files, up to 12 MB combined.');
       if(detail&&e.active&&!employee.active&&!window.confirm('Deactivate '+e.fullName+' and disable sign-in?'))return;
       await api(applicant?'APPROVE':detail?'UPDATE':'CREATE',{employee,...(applicant?reg():detail?uid():{})});
       await saved('Employee saved.');
     });
   };
   if(['pay','employment','stores'].includes(section))$(section).scrollIntoView({block:'center'});
 }
 function readFile(file){
   if(file.size>12*1024*1024)throw Error('Choose a file up to 12 MB.');
   return new Promise((resolve,reject)=>{
     const reader=new FileReader();reader.onload=()=>resolve(reader.result);
     reader.onerror=()=>reject(Error('Could not read this file.'));reader.readAsDataURL(file);
   });
 }
 const framing=()=>({zoom:+$('zoom').value,x:+$('x').value,y:+$('y').value});
 async function frame(url,initial={zoom:.85,x:0,y:0}){
   const image=new Image();image.src=url;await image.decode();
   source=image;dirty=true;delete draft.clearPhoto;
   $('frame').hidden=false;
   if($('existing'))$('existing').hidden=true;
   function draw(){
     const ctx=$('preview').getContext('2d'),f=framing();
     const scale=Math.min(660/image.width,760/image.height)*f.zoom,w=image.width*scale,h=image.height*scale;
     ctx.fillStyle='#f7f5f0';ctx.fillRect(0,0,660,760);
     ctx.drawImage(image,(660-w)/2+660*f.x,(760-h)/2+760*f.y,w,h);
   }
   for(const k of ['zoom','x','y']){$(k).value=initial[k];$(k).oninput=draw;}
   draw();
 }
 async function saved(message){
   dirty=false;page('<p>Changes saved.</p>'+btn('refresh','Reload directory'));
   await refresh();notice(message);
 }
 async function review(id){
   applicant=data.applications.find(a=>a.id===id);
   application=await api('APPLICATION',reg());
   const a=applicant;
   const fields=Object.entries(application.form).map(([k,v])=>`<div><small>${esc(k.replace(/([a-z])([A-Z])/g,'$1 $2'))}</small>${esc(v||'—')}</div>`).join('');
   const history=application.history.map(h=>`<div><b>${esc(statuses[h.status])}</b><small>${esc(h.at)}</small><p>${esc(h.message)}</p>${h.internalNote?'<small>Internal · '+esc(h.internalNote)+'</small>':''}</div>`).join('');
   const canHire=['PENDING','UNDER_REVIEW','INTERVIEW','APPROVING'].includes(a.status);
   page(`${back()}<h1>${esc(a.firstName+' '+a.lastName)}</h1><p>${esc(statuses[a.status])} · ${esc(a.email)}</p>
    <div class="actions">${canHire?btn(a.status==='APPROVING'?'retry':'hire',a.status==='APPROVING'?'Finish activation':'Hire employee','primary'):''}
    ${!['APPROVED','APPROVING'].includes(a.status)?btn('review','Update status'):''}</div>
    <section class="card stack"><h2>Application</h2>${fields}
    ${application.attachments.map(f=>btn('attachment',esc(f.filename)+' · '+esc(f.category),'soft',f.id)).join('')}
    ${a.hasDocument?btn('legacy','Open existing ID'):''}</section>
    <section class="card stack"><h2>Review history</h2>${history||'No reviews yet.'}</section>`);
 }
 function changeStatus(){
   const reopen=['REJECTED','WITHDRAWN'].includes(applicant.status);
   const choices=Object.entries(statuses).filter(([k])=>reopen?k==='INFORMATION_REQUESTED':['UNDER_REVIEW','INTERVIEW','INFORMATION_REQUESTED','REJECTED'].includes(k));
   page(`${back('application','Application')}<h1>Update status</h1>
     <form class="card stack" id="review">${select('next','Application status',choices,applicant.status==='REJECTED'?'INFORMATION_REQUESTED':'')}
     <label>Message to applicant<textarea id="message" rows="4" maxlength="2000"></textarea></label>
     <label>Internal note · Managers only<textarea id="note" rows="4" maxlength="4000"></textarea></label>
     <button type="submit" class="primary">Save review</button></form>`);
   $('review').oninput=()=>dirty=true;
   $('review').onsubmit=e=>{
     e.preventDefault();run(async()=>{
       const status=$('next').value,message=$('message').value.trim();
       if(status==='INFORMATION_REQUESTED'&&!message)throw Error('Tell the applicant what information to provide.');
       await api('REVIEW',{...reg(),status,message,note:$('note').value});await saved('Review saved.');
     });
   };
 }
 function download(doc,name){
   const mime=doc.contentType,ext={'application/pdf':'pdf','image/png':'png','image/jpeg':'jpg'}[mime];
   if(!ext)throw Error('Unsupported document type.');
   const url=URL.createObjectURL(new Blob([Uint8Array.from(atob(doc.base64),c=>c.charCodeAt(0))],{type:mime}));
   const a=document.createElement('a');a.href=url;a.download=name+'.'+ext;a.click();
   globalThis.setTimeout(()=>URL.revokeObjectURL(url),60000);
 }
 async function badge(settings={}){
   const e=detail.employee,b=await api('BADGE',{...uid(),...settings});
   page(`${back('profile',e.fullName)}<h1>Employee badge</h1>
    <div class="card stack"><h2>${esc(e.fullName)}</h2><small>Badge ID · ${esc(e.badgeId)} · Printed ${e.badgePrintCount} times</small>
    ${select('template','Template',b.templates.map((t,i)=>[i,t]),b.template)}
    ${input('expiry','Expiry date',b.expiry,'date','required')}
    ${select('side','Print sides',[['BOTH','Front and back'],['FRONT','Front only'],['BACK','Back only']],settings.sideChoice)}
    <img id="front" alt="Badge front" src="${esc(b.front)}"><img id="rear" alt="Badge back" src="${esc(b.back)}">
    ${btn('pdf','Save PDF / Print','primary')}
    <small>Open the PDF and choose Print. Confirm only after printing.</small>${btn('printed','Confirm printed')}</div>
    <div class="card stack"><h2>Apple Wallet</h2>${btn('ENROLL','Enroll Apple Wallet')}
    ${btn('REPLACE','Replace Wallet badge')}${btn('REVOKE','Revoke Wallet badge','danger')}</div>
    <div class="card stack"><h2>Physical badge</h2><p>Use Employee Management on the register connected to the stripe writer or NFC reader to write a stripe, program NFC/RFID or test NFC.</p>
    ${btn('rotate','Rotate badge ID','danger')}</div>`);
   $('expiry').onchange=$('template').onchange=()=>run(()=>badge({...badgeSettings(),sideChoice:$('side').value}));
   $('side').onchange=()=>{$('front').hidden=$('side').value==='BACK';$('rear').hidden=$('side').value==='FRONT';};
   $('side').onchange();
 }
 const badgeSettings=()=>({expiry:$('expiry').value,template:+$('template').value});
 function access(){
   const e=detail.employee;
   page(`${back('profile',e.fullName)}<h1>Account access</h1><div class="card stack"><h2>${esc(e.username)}</h2>${status(e.active)}
     ${btn('attempts','Clear login attempts')}${e.active?btn('deactivate','Deactivate employee','danger'):btn('employment','Edit active status')}</div>`);
 }
 async function link(action){
   const wallet=action!=='LINK';
   if(wallet&&action!=='ENROLL'&&!window.confirm('Disable the current Wallet badge for '+detail.employee.fullName+'?'))return;
   const result=await api(action,wallet?uid():{});
   if(action==='REVOKE'){notice('Wallet badge revoked.');return;}
   page(`${wallet?back('badge','Employee badge'):back()}<h1>${wallet?'Apple Wallet':'Registration link'}</h1>
   <div class="card stack">${result.enabled===false?'Registration is stopped. Open registration settings at the store.':
   `<p>${wallet?'One-time enrollment link. Open on the employee’s iPhone within 10 minutes.':'Scan to apply or share the application link.'}</p>
    <img alt="QR code" src="${esc(result.qr)}"><input id="link" aria-label="Link" readonly value="${esc(result.url)}">
    ${btn('copy','Copy link','primary')}${wallet?'':`<a class="action soft" rel="noopener noreferrer" target="_blank" href="${esc(new URL('/health',result.url).href)}">Check portal health</a>`}`}</div>`);
 }
 async function act(cmd,id){
   if(['list','application','profile','clear'].includes(cmd)&&dirty&&!window.confirm('Discard unsaved changes?'))return;
   switch(cmd){
     case 'refresh':return refresh();
     case 'list':return directory();
     case 'directory':case 'applications':apps=cmd==='applications';return directory();
     case 'filter':{
       const panel=$('filters');panel.hidden=!panel.hidden;
       const filter=view.querySelector('.filter');filter.setAttribute('aria-expanded',!panel.hidden);
       filter.setAttribute('aria-pressed',!!(apps?filters.review:filters.store||filters.role||filters.status));return;
     }
     case 'reset':for(const key in filters)filters[key]='';return directory();
     case 'profile':return profile(+id||uid().userId);
     case 'application':return review(id||applicant.id);
     case 'review':return changeStatus();
     case 'retry':await api('APPROVE',reg());return saved('Employee activated.');
     case 'attachment':return download(await api('ATTACHMENT',{...reg(),attachmentId:id}),'application');
     case 'legacy':return download(await api('LEGACY',reg()),'identification');
     case 'id':return download(await api('ID',uid()),'identification');
     case 'clearDocument':$('document').value='';draft.clearDocument=true;dirty=true;notice('ID will be removed on save.');return;
     case 'clearPhoto':$('photo').value='';$('frame').hidden=true;if($('existing'))$('existing').hidden=true;
       source=null;draft.clearPhoto=true;dirty=true;notice('Photo will be removed on save.');return;
     case 'reframe':{
       const e=detail.employee,file=await api(e.photoSourceUrl?'ORIGINAL':'ORIGINAL_DISPLAY',uid());
       return frame('data:'+file.contentType+';base64,'+file.base64,e.photoFrame?JSON.parse(e.photoFrame):undefined);
     }
     case 'link':return link('LINK');
     case 'copySocial':{
       const current=(await api('DETAIL',uid())).employee;
       const saved=current.socialProfiles?.find(p=>p.platform===id);
       if(!current.active||!saved?.allowTag)throw new Error('Tagging is unavailable for this profile.');
       const mention=['Instagram','TikTok'].includes(id);
       await navigator.clipboard.writeText(mention?'@'+saved.handle:saved.url);
       notice(mention?'Tag copied.':'Profile link copied.');return;
     }
     case 'copy':await navigator.clipboard.writeText($('link').value);notice('Link copied.');return;
     case 'ENROLL':case 'REPLACE':case 'REVOKE':return link(cmd);
     case 'add':case 'hire':case 'clear':case 'edit':case 'pay':case 'stores':case 'employment':return edit(cmd);
     case 'access':return access();
     case 'badge':return badge();
     case 'pdf':return download(await api('BADGE',{...uid(),...badgeSettings(),side:$('side').value}),'badge');
     case 'printed':case 'attempts':case 'deactivate':case 'rotate':{
       const [action,message]={printed:['PRINTED','Record one successful badge print?'],attempts:['CLEAR_LOGIN_ATTEMPTS','Clear failed login attempts?'],
         deactivate:['DEACTIVATE','Deactivate this employee and disable sign-in?'],rotate:['ROTATE_BADGE','Rotate badge ID? Existing barcode, stripe and NFC badges will stop working immediately.']}[cmd];
       if(!window.confirm(detail.employee.fullName+' · '+message))return;
       await api(action,uid());return saved('Employee updated.');
     }
   }
 }
 view.addEventListener('click',event=>{
   const target=event.target.closest('[data-cmd]');
   if(target)run(()=>act(target.dataset.cmd,target.dataset.id));
 });
 page(btn('refresh','Retry loading employees'));
 run(refresh);
})();
