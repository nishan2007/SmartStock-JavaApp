export const uploadScript=String.raw`
'use strict';
const $=id=>document.getElementById(id);
const show=(id,visible=true)=>{$(id).hidden=!visible};
const text=(id,value)=>{$(id).textContent=value};
const format=n=>n>=1e9?(n/1e9).toFixed(2)+' GB':n>=1e6?(n/1e6).toFixed(2)+' MB':n>=1e3?(n/1e3).toFixed(1)+' KB':n+' B';
const date=n=>new Date(n).toLocaleString('en-GY',{dateStyle:'medium',timeStyle:'short',timeZone:'America/Guyana'})+' GYT';
const hash=async bytes=>Array.from(new Uint8Array(await crypto.subtle.digest('SHA-256',bytes)),v=>v.toString(16).padStart(2,'0')).join('');
const total=()=>files.reduce((n,f)=>n+f.size,0);
const store=()=>account.stores.find(s=>s.id===Number(document.querySelector('input[name=store]:checked')?.value));
let account,files=[],progress=[],urls=[],jobId,previous,busy=false,controller,receiptText,localKey;
function remember(value){
  try{if(value)localStorage.setItem(localKey,value);else localStorage.removeItem(localKey);}catch{}
}
async function api(route,data={},digest){
  const response=await fetch('/'+route,{method:'POST',credentials:'same-origin',signal:controller?.signal,
    headers:{'X-Deckers-Upload':'1','Content-Type':digest?'application/octet-stream':'application/json',...(digest?{'X-Part-Digest':digest}:{})},
    body:digest?data:JSON.stringify(data)});
  const result=await response.json().catch(()=>({message:'Upload service unavailable. Please retry.'}));
  if(!response.ok)throw Object.assign(new Error(result.message||'Please retry.'),{status:response.status});
  return result;
}
function message(value){
  text('error',value);show('error',!!value);
  if(value)$('error').scrollIntoView({block:'nearest'});
}
function summary(){
  text('storeName',store()?.name||'Choose a store');
  text('count',files.length);text('size',format(total()));
}
function render(){
  urls.forEach(url=>URL.revokeObjectURL(url));urls=[];
  $('list').replaceChildren();progress=[];
  files.forEach((file,i)=>{
    const row=document.createElement('li');row.className='file';
    const ext=file.name.split('.').pop().toLowerCase();
    const badge=document.createElement('span');badge.textContent=ext.toUpperCase().slice(0,5);
    row.append(badge);
    if(['jpg','jpeg','webp','png','gif','heic','heif'].includes(ext)&&file.size<=24000000){
      const img=new Image();img.alt='';img.loading='lazy';img.decoding='async';
      const url=URL.createObjectURL(file);urls.push(url);img.onerror=()=>img.replaceWith(badge);img.src=url;badge.replaceWith(img);
    }
    const info=document.createElement('div'),title=document.createElement('b'),size=document.createElement('small');
    title.textContent=file.name;title.title=file.name;size.textContent=format(file.size);
    const bar=document.createElement('progress');bar.max=file.size;bar.value=0;bar.hidden=true;
    bar.setAttribute('aria-label',file.name);progress.push(bar);
    info.append(title,size,bar);
    const remove=document.createElement('button');remove.type='button';remove.textContent='×';remove.setAttribute('aria-label','Remove '+file.name);
    remove.onclick=()=>{files.splice(i,1);render();message('');};
    row.append(info,remove);$('list').append(row);
  });
  summary();
}
function add(selected){
  if(busy||!account)return;
  const next=Array.from(selected);
  let size=total();
  if(files.length+next.length>100)return message('Choose up to 100 files.');
  for(const f of next){
    if(!f.name.includes('.')||!account.extensions.split(' ').includes(f.name.split('.').pop().toLowerCase()))return message('Unsupported file. Check the supported formats below the file picker.');
    if(!f.size||f.size>2e9)return message('Select non-empty files of 2 GB or less.');
    size+=f.size;
    if(size>3e9)return message('This would exceed 3 GB. Send the remaining files separately.');
  }
  message('');files.push(...next);render();
}
for(const [button,picker] of [['choose','pick'],['photos','gallery'],['camera','take']]){
  $(button).onclick=()=>$(picker).click();
  $(picker).onchange=()=>{add($(picker).files);$(picker).value='';};
}
for(const event of ['dragover','drop','dragleave']){
  $('drop').addEventListener(event,e=>{
    e.preventDefault();$('drop').classList.toggle('drag',event==='dragover');
    if(event==='drop')add(e.dataTransfer.files);
  });
}
for(const event of ['dragover','drop'])window.addEventListener(event,e=>e.preventDefault());
$('notes').oninput=()=>text('counter',$('notes').value.length+' / 2,000');
function receipt(r){
  remember(null);files=[];render();show('workspace',false);show('done');show('welcome',false);
  show('return',!account.guest);
  $('notes').value='';$('name').value='';$('phone').value='';previous=null;
  text('reference',r.id);$('receipt').replaceChildren();
  const fields=[['Store',r.storeName],['Files',r.count],['Submitted',date(r.submittedAt)],['Expires',date(r.expiresAt)]];
  for(const [key,value] of fields){
    const term=document.createElement('dt'),detail=document.createElement('dd');
    term.textContent=key;detail.textContent=value;$('receipt').append(term,detail);
  }
  receiptText='Deckers upload '+r.id+'\n'+fields.map(pair=>pair.join(' · ')).join('\n');
  $('success').focus();window.scrollTo(0,0);
}
$('copy').onclick=async()=>{try{await navigator.clipboard.writeText(receiptText);text('copy','Copied');}catch{text('copy','Select and copy the reference above');}};
$('print').onclick=()=>window.print();
$('another').onclick=()=>location.reload();
$('discard').onclick=()=>{if(!busy){remember(null);location.reload();}};
$('exit').onclick=async()=>{controller?.abort();controller=null;try{await api('exit');location.replace('/');}catch{alert('Could not close this session. Please reconnect and retry.');}};
$('pause').onclick=()=>controller?.abort();
window.addEventListener('beforeunload',e=>{if(busy){e.preventDefault();e.returnValue='';}});
function setBusy(value){
  busy=value;
  for(const id of ['destination','files','instructions','discard','submit','exit'])$(id).disabled=value;
  if(previous){$('destination').disabled=true;$('instructions').disabled=true;}
  show('pause',value);
  if(value){text('submit','Sending…');show('progress');}
  else{text('submit','Retry upload');}
}
async function transfer(){
  const destination=store();
  if(!destination)return message('Choose a store before sending.');
  if(!files.length)return message('Add at least one file.');
  if(account.guest&&!$('name').value.trim()&&!previous)return message('Enter your name.');
  if(!jobId)jobId=crypto.randomUUID();
  const body={id:jobId,storeId:destination.id,name:$('name').value,phone:$('phone').value,notes:$('notes').value,
    files:files.map(f=>({size:f.size,name:f.name}))};
  setBusy(true);message('');controller=new AbortController();
  try{
    text('status','Checking your files…');
    const job=previous?await api('resume',{id:jobId}):await api('begin',body);
    if(job.receipt){receipt(job.receipt);return;}
    previous=job;remember(jobId);
    if(job.storeId!==destination.id||job.notes!==body.notes)throw Error('Start over to change the store or instructions.');
    if(job.files.length!==files.length)throw Error('Reselect all original files or start over.');
    const selected=files.slice(),ordered=[];
    for(const original of job.files){
      const i=selected.findIndex(f=>f.name===original.name&&f.size===original.size);
      if(i<0)throw Error('Reselect the original file named '+original.name+' or start over.');
      ordered.push(selected.splice(i,1)[0]);
    }
    files=ordered;render();
    let sent=0;
    const all=total();
    $('bar').max=all;$('bar').value=0;
    for(let i=0;i<files.length;i++){
      const f=files[i],saved=job.files[i];
      progress[i].hidden=false;
      for(let offset=0,part=0;offset<f.size;offset+=job.chunkSize,part++){
        const bytes=await f.slice(offset,offset+job.chunkSize).arrayBuffer();
        const digest=await hash(bytes);
        if(controller.signal.aborted)throw new DOMException('Paused','AbortError');
        if(saved.digests[part]&&saved.digests[part]!==digest)throw Error('The selected file has changed. Select the original or start over.');
        const resend=!saved.complete&&offset+job.chunkSize>=f.size;
        if(!saved.digests[part]||resend){
          for(let attempt=0;;attempt++){
            try{await api('part?id='+jobId+'&index='+i+'&part='+part,bytes,digest);break;}
            catch(error){
              if(attempt>=2||error.status<500||controller.signal.aborted)throw error;
              text('status','Connection interrupted. Retrying…');
              await new Promise(resolve=>setTimeout(resolve,1000*(attempt+1)));
            }
          }
        }
        sent+=bytes.byteLength;progress[i].value=offset+bytes.byteLength;$('bar').value=sent;
        text('status','File '+(i+1)+' of '+files.length+' · '+Math.floor(100*sent/all)+'%');
      }
    }
    text('status','Confirming receipt…');
    const result=await api('submit',{id:jobId});receipt(result.receipt);
  }catch(error){
    if(previous)resumeNotice(previous);
    else jobId=null;
    if(error.status===401&&!account.guest)show('again');
    message(error.name==='AbortError'?'Upload paused. Retry to continue.':error.message);
    text('status','Upload not confirmed.');
  }finally{controller=null;setBusy(false);}
}
$('transfer').onsubmit=e=>{e.preventDefault();if(!busy)transfer();};
function resumeNotice(job){
  show('resume');text('resumeText',files.length?'Retry to continue, or start over to change your submission.':'Reselect these original files to continue. '+job.files.map(f=>f.name).join(', '));
  for(const input of document.querySelectorAll('input[name=store]'))input.checked=Number(input.value)===job.storeId;
  $('notes').value=job.notes;$('notes').oninput();summary();
  $('name').required=false;show('guest',false);
  $('destination').disabled=true;$('instructions').disabled=true;
}
async function start(){
  const pass=new URLSearchParams(location.hash.slice(1)).get('pass');
  history.replaceState(null,'','/');
  if(pass)await api('redeem',{pass});
  account=await api('session');
  text('identity',account.guest?'Guest':account.name);show('exit');
  localKey='deckers.upload.'+account.resumeKey;
  if(account.guest)text('storePrompt','Confirm this store');
  else text('exit','Exit uploads');
  show('guest',account.guest);$('name').required=account.guest;
  text('formats',account.extensions.toUpperCase().replaceAll(' ',' · '));
  for(const store of account.stores){
    const label=document.createElement('label'),input=document.createElement('input'),title=document.createElement('div'),address=document.createElement('small');
    input.type='radio';input.name='store';input.value=store.id;input.required=true;input.onchange=summary;
    title.textContent=store.name;address.textContent=store.address||'Deckers · '+store.name;
    title.append(address);label.append(input,title);$('stores').append(label);
  }
  try{jobId=localStorage.getItem(localKey);}catch{}
  if(jobId){
    try{
      previous=await api('resume',{id:jobId});
      if(previous.receipt)return receipt(previous.receipt);
      resumeNotice(previous);text('submit','Resume upload');
    }catch(error){
      if(![403,410].includes(error.status))throw error;
      remember(null);jobId=null;
    }
  }
  show('welcome',false);show('workspace');
}
start().catch(error=>text('start',error.message));
`;
