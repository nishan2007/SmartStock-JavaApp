'use strict';
(() => {
  const $ = id => document.getElementById(id);
  const mobile = location.pathname.startsWith('/mobile-management/');
  const scheduler = location.pathname.startsWith('/scheduler/');
  const api = mobile ? '/api/v1/' : scheduler ? '/scheduler/api/v1/' : '/employees/api/v1/';
  const launcher='/employees/mobile-management/';
  const host=new URL(location.href).hostname;
  const companyApproval=host==='deckersapps.deckers.gy'&&!!document.querySelector?.('meta[name="deckers-company-device-approval"]');
  const storeSelection=!mobile&&!scheduler&&(host==='deckersapps.deckers.gy'||/^store-[1-9][0-9]{0,8}-web\.deckers\.gy$/.test(host));
  if (mobile) {
    $('identifier').parentElement.firstChild.textContent = 'Username, email or badge';
    $('passwordLabel').firstChild.textContent = 'Password or PIN';
    $('password').required = false;
  }

  let rememberDevice=false;
  let accountProfile=null,lastDeviceReport=0;
  let sharedSession=null, disposeScreen=null, activeApp=null;
  let csrf = '', preauth = '', workspace = null, busy = false, revision = 0;
  let localStore=null,homeBranch=null,activeBranch=null,branchPrompt=null;
  const branches=new Map();
  function panel(name) {
    const heading=name==='screenPanel'?activeApp?.name:name==='account'?'Your account':name==='home'?'Your workspace':'';
    $('workspaceTitle').textContent=heading||'';$('workspaceTitle').hidden=!heading;
    $('workspaceTitle').classList.toggle('long-title',(heading||'').length>12);
    $('screenPanel').setAttribute('data-app',activeApp?.key||'');
    $('accountTitle').hidden=name==='account';
    ['approval','loginPanel','home','account','confirmation','screenPanel'].forEach(id => { $(id).hidden = id !== name; });
    $('navigation').hidden = $('profile').hidden = !['home','account','screenPanel'].includes(name);
    for (const tab of ['home','account']) {
      $(tab+'Tab').removeAttribute('aria-current');
      if (name === tab || (name === 'screenPanel' && tab === 'home')) $(tab+'Tab').setAttribute('aria-current','page');
    }
  }
  function notice(message = '', error = false) { $('status').textContent = message; $('status').classList.toggle('error', error); }
  function clearPrivate() {
    clearAccount(); closeScreen(true); sharedSession=null; revision++; workspace = null; csrf = ''; preauth = '';
    localStore=null;homeBranch=null;branches.clear();$('nextStore').value='';$('workspaceStores').hidden=true;
    networkCheckRevision++;
    if(branchPrompt){branchPrompt=null;$('storeSignIn').close();}
    $('apps').replaceChildren(); $('employeeName').textContent = $('deviceName').textContent = $('profile').textContent = '';
    $('password').value = $('code').value = $('search').value = ''; $('mfaSecret').textContent = '';
    $('mfaQr').removeAttribute('src'); $('mfaQr').hidden = true; $('networkDialog').close();
    $('connection').classList.remove('connected'); $('connectionText').textContent = 'Store connection checked when needed';
  }
  function avatar(target,name,photo) {
    const initials=(name||'Employee').trim().split(/\s+/).slice(0,2).map(word=>word[0]).join('').toLocaleUpperCase();
    target.textContent=initials;
    if(!photo||!/^data:image\/(jpeg|png);base64,/.test(photo))return;
    const image=document.createElement('img');image.alt='';
    image.onerror=()=>{target.textContent=initials;};
    image.src=photo;target.replaceChildren(image);
  }
  const platforms=['Instagram','Facebook','TikTok','LinkedIn'];
  let editingPlatform;
  function renderSocial(profiles) {
    $('socialSection').hidden=!Array.isArray(profiles);
    for(const platform of platforms){
      const saved=profiles?.find(p=>p.platform===platform);
      const value=$('value'+platform),button=$('edit'+platform);
      value.replaceChildren();
      button.textContent=saved?'Edit':'Add';
      button.setAttribute('aria-label',button.textContent+' '+platform+' profile');
      if(!saved)continue;
      const link=document.createElement('a');
      link.href=saved.url;link.target='_blank';link.rel='noopener noreferrer';link.textContent=saved.handle||'Open shared link';
      value.append(link,!saved.allowTag?'\nTagging off':saved.handle?'\nTagging allowed':'\nAdd your username or direct profile link to enable tagging.');
    }
  }
  for(const platform of platforms)$('edit'+platform).onclick=()=>{
    editingPlatform=platform;
    const saved=accountProfile?.socialProfiles?.find(p=>p.platform===platform);
    $('socialTitle').textContent=(saved?'Edit ':'Add ')+platform;
    $('socialInput').value=saved?.url||'';
    $('socialTag').checked=saved?.allowTag===true;
    $('socialTag').disabled=!saved;
    $('socialStatus').textContent=saved&&!saved.handle?'Open the shared link and enter your profile username here for tagging.':'';
    $('socialDialog').showModal();$('socialInput').focus();
  };
  $('socialInput').oninput=()=>{
    $('socialStatus').textContent='';
    $('socialTag').disabled=!$('socialInput').value.trim();
  };
  $('cancelSocial').onclick=()=>$('socialDialog').close();
  $('socialForm').onsubmit=event=>{
    event.preventDefault();
    accountSubmit($('socialForm'),$('socialStatus'),async version=>{
      const profile=$('socialInput').value.trim();
      const updated=await accountRequest('social',{platform:editingPlatform,profile,allowTag:!!profile&&$('socialTag').checked});
      if(version!==revision)return;
      const saved=updated.socialProfiles?.find(p=>p.platform===editingPlatform);
      renderProfile(updated);$('socialDialog').close();
      notice(!profile?'Social profile removed.':saved&&!saved.handle?'Shared link saved.':'Social profile saved.');
    });
  };
  function renderProfile(profile) {
    accountProfile=profile;
    renderSocial(profile.socialProfiles);
    $('employeeName').textContent=profile.name||workspace?.employeeName||'Employee';
    $('nicknameValue').textContent=profile.nickname||'Not set';
    $('emailValue').textContent=profile.email||'Not available';
    $('phoneValue').textContent=profile.phone||'Not available';
    $('nicknameInput').value=profile.nickname||'';
    avatar($('profile'),profile.name,profile.photo);avatar($('accountPhoto'),profile.name,profile.photo);
  }
  const accountRequest=(route,body={})=>request('/employees/api/v1/account/'+route,body,{auth:true,timeout:60000});
  async function loadProfile() {
    // Legacy LAN/Scheduler sessions have their own authentication. Keep them usable
    // without sending their CSRF token to a different employee session.
    if(mobile||scheduler){
      renderProfile({name:workspace?.employeeName});
      $('accountAvailability').hidden=false;
      for(const id of ['editNickname','editNicknamePrimary','changePassword'])$(id).disabled=true;
      return;
    }
    const version=revision;
    const profile=await accountRequest('profile');
    if(version===revision&&workspace)renderProfile(profile);
  }
  function clearAccount() {
    accountProfile=null;
    renderSocial(null);$('socialDialog').close();$('socialInput').value='';$('socialTag').checked=false;
    for(const id of ['nicknameInput','currentPassword','newPassword','confirmPassword','passwordCode'])$(id).value='';
    for(const id of ['nicknameValue','emailValue','phoneValue','accountPhoto','nicknameStatus','passwordStatus'])$(id).textContent='';
    $('nicknameDialog').close();$('passwordDialog').close();
  }
  function signedOut() { clearPrivate(); panel('loginPanel'); $('loginForm').hidden = false; $('mfaForm').hidden = true; }
  async function request(url, body = {}, options = {}) {
    const controller = new AbortController(), timer = setTimeout(() => controller.abort(), options.timeout || 25000);
    try {
      const headers = {'Content-Type':'application/json'};
      const token=options.csrfToken??csrf;
      if (token && options.auth) headers['X-CSRF-Token'] = token;
      if(options.store)headers['X-Deckers-Workspace-Store']=String(options.store);
      if(options.key)headers['Idempotency-Key']=options.key;
      const response = await fetch(url, {method:'POST', credentials:options.credentials || 'same-origin', redirect:options.store||options.credentials==='omit'?'error':'follow', cache:'no-store', headers, body:JSON.stringify(body), signal:options.signal?AbortSignal.any([controller.signal,options.signal]):controller.signal});
      const result = await response.json();
      if (!response.ok || !result.ok) {
        const error = new Error(result.error?.message || 'The store could not complete this request.');
        error.code = result.error?.code; error.status = response.status; throw error;
      }
      return result.data;
    } catch (error) {
      if (error.name === 'AbortError') throw new Error('The store took too long to respond. Please try again.');
      throw error;
    } finally { clearTimeout(timer); }
  }
  const call = (route, body) => request(route, body, {auth:route==='screen-api'});
  const auth = (route, body) => request(api + (mobile ? route : 'auth/' + route), body, {auth:true});
  function branchRequest(branch,path,body,options={}) {
    if(!branch)return request(path.startsWith(launcher)?path.slice(launcher.length):path,body,options);
    return request(branch.origin+path,body,{...options,credentials:'include',csrfToken:branch.session?.csrfToken||'',store:branch.id}).catch(error=>{
      if(error.name==='TypeError'||error.name==='SyntaxError')error=new Error(`Could not connect to ${branch.name}. Check the store connection and try again.`);
      error.branch=branch;throw error;
    });
  }
  const branchCall=(branch,route,body,options={})=>branchRequest(branch,launcher+route,body,{auth:!!branch||route==='screen-api',...options});
  const branchAuth=(branch,route,body)=>branchRequest(branch,`/employees/api/v1/auth/${route}`,body,{auth:true});
  async function sessionFor(branch) {
    if(!branch){if(!sharedSession){sharedSession=await auth('session');csrf=sharedSession.csrfToken;}return {...sharedSession,csrfToken:csrf};}
    if(branch.session)return branch.session;
    if(!branch.sessionRequest)branch.sessionRequest=(async()=>{
      try {
        const base=await sessionFor(null),session=await branchAuth(branch,'session');
        if(Number(session.locationId)!==branch.id||!base.employeeKey||!session.employeeKey)throw new Error('Update both store servers before switching stores.');
        if(session.employeeKey!==base.employeeKey){const error=new Error('Sign in at this store with your current employee account.');error.status=401;error.branch=branch;throw error;}
        branch.session=session;
        return session;
      } finally {branch.sessionRequest=null;}
    })();
    return branch.sessionRequest;
  }
  function selectableStore(value) {
    const id=Number(value),store=localStore?.assigned?.find(row=>Number(row.id)===id);
    if(!store||id===Number(localStore.id)||!/^\d{1,9}$/.test(String(id))||id<1)return null;
    if(!branches.has(id))branches.set(id,{id,name:store.name,origin:companyApproval?`/employees/stores/${id}`:`https://store-${id}-web.deckers.gy`,session:null});
    return branches.get(id);
  }
  function renderStores(){
    const controls=$('workspaceStores');controls.hidden=!storeSelection||!localStore?.name;
    if(controls.hidden)return;
    const home=$('workspaceStore'),next=$('nextStore'),previous=next.value,current=homeBranch?.id||localStore.id;
    function option(label,id){const entry=document.createElement('option');entry.textContent=label;entry.value=String(id);return entry;}
    const assigned=localStore.assigned||[],alternatives=assigned.filter(row=>Number(row.id)!==Number(current));
    home.replaceChildren(option(localStore.name,localStore.id),...assigned.filter(row=>Number(row.id)!==Number(localStore.id)).map(row=>option(row.name,row.id)));
    home.value=String(current);home.disabled=home.children.length<2;
    next.replaceChildren(option('Workspace store',''),...alternatives.map(row=>option(row.name,row.id)));
    next.value=alternatives.some(row=>String(row.id)===previous)?previous:'';
    $('nextStoreLabel').hidden=!alternatives.length;
  }
  function showStoreLogin(branch,retry){
    if(branchPrompt?.branch===branch&&$('storeSignIn').open)return;
    branch.session=null;
    branchPrompt={branch,retry,preauth:''};
    $('storeSignInTitle').textContent=`Sign in to ${branch.name}`;
    $('storeSignInStatus').textContent='Use the same employee account as this workspace.';
    $('storeIdentifier').value=$('identifier').value;
    $('storeLoginForm').hidden=false;$('storeMfaForm').hidden=true;
    if(!$('storeSignIn').open)$('storeSignIn').showModal();
  }
  function storeError(error,branch,retry){
    if(!error.branch){handleError(error);return;}
    if(error.code==='COMPANY_SESSION_REQUIRED'){signedOut();notice(error.message,true);return;}
    if(['DEVICE_REQUIRED','DEVICE_REVOKED','ACTIVATION_REQUIRED'].includes(error.code)){
      notice(companyApproval?'This browser needs company approval. Ask a device manager for a Deckers Apps pairing QR.':
        `Pair this device at ${branch.name} using its Mobile Management QR, then try again.`,true);return;
    }
    if(error.status===401){showStoreLogin(branch,retry);return;}
    notice(error.message,true);
  }
  async function storeSignIn(form,work){
    const pending=branchPrompt;if(!pending||pending.submitting)return;
    pending.submitting=true;
    const buttons=[...form.querySelectorAll('button')];buttons.forEach(button=>{button.disabled=true;});
    try{
      const result=await work(pending);
      if(branchPrompt!==pending)return;
      if(result.mfaRequired){
        pending.preauth=result.preauth;$('storeLoginForm').hidden=true;$('storeMfaForm').hidden=false;
        $('storeMfaQr').hidden=!result.qrCode;if(result.qrCode)$('storeMfaQr').src=result.qrCode;
        $('storeMfaSecret').textContent=result.secret||'';$('storeMfaCode').focus();return;
      }
      await sessionFor(pending.branch);
      if(branchPrompt!==pending)return;
      $('storeSignIn').close();await pending.retry();
    }catch(error){if(branchPrompt===pending){
      $('storeSignInStatus').textContent=error.message;
      $('storeLoginForm').hidden=false;$('storeMfaForm').hidden=true;
    }}finally{pending.submitting=false;buttons.forEach(button=>{button.disabled=false;});}
  }
  function connection(connected, storeName) {
    $('connection').classList.toggle('connected', connected);
    $('connectionText').textContent = connected
      ? (storeName ? `${storeName} network reached` : 'Connected to store')
      : (storeName ? `Could not verify the ${storeName} network` : 'Could not verify the store network');
  }
  function handleError(error) {
    if(error.code==='ALREADY_PAIRED')window.DeckersReconnect?.show();
    if (['DEVICE_REQUIRED','DEVICE_REVOKED','ACTIVATION_REQUIRED'].includes(error.code)) { clearPrivate(); panel('approval'); }
    else if (error.code === 'DEVICE_APP_DISABLED') { clearPrivate(); panel('approval'); $('approvalTitle').textContent = 'No apps enabled'; $('approvalMessage').textContent = 'This device is approved, but no apps are enabled here. Ask a device manager to update its apps in Device Management → Mobile Management, then check again.'; }
    else if (error.status === 401) signedOut();
    if (['SESSION_REQUIRED','LOGIN_REQUIRED'].includes(error.code)) { notice(); return; }
    notice(error.message || 'Could not connect to the store. Please try again.', true);
  }
  function renderApps() {
    const query = $('search').value.trim().toLocaleLowerCase();
    const apps = (workspace?.apps || []).filter(app => app.name.toLocaleLowerCase().includes(query));
    $('apps').replaceChildren();
    for (const app of apps) {
      const button = document.createElement('button'); button.className = 'app'; button.type = 'button'; button.dataset.app = app.key;
      const icon = document.createElement('span'); icon.className = 'app-icon';
      const image = document.createElement('img'); image.src = 'icons/' + app.key + '.png'; image.alt = ''; image.decoding = 'async'; icon.append(image);
      if (app.localOnly) {
        const badge = document.createElement('span'); badge.className = 'network-badge'; badge.title = 'Store network required';
        const network = document.createElement('i'); network.className = 'glyph glyph-network'; network.setAttribute('aria-hidden','true'); badge.append(network); icon.append(badge);
        button.setAttribute('aria-label', app.name + ', store network required');
      }
      const label = document.createElement('span'); label.className = 'app-label'; label.textContent = app.name;
      button.append(icon, label); button.addEventListener('click', () => openApp(app, button)); $('apps').append(button);
    }
    $('empty').hidden = apps.length > 0;
    $('empty').textContent = workspace?.apps.length ? 'No apps match your search.' : 'No apps are available for both this device and your employee role. Ask your manager to review access.';
  }
  async function load() {
    if(!closeScreen())return;
    if(workspace)panel('home');
    const version=++revision,branch=homeBranch;
    if(branch)await sessionFor(branch);
    const state=await branchCall(branch,'state');
    if (version !== revision) return;
    if(!homeBranch) localStore=state.store;
    workspace = state; $('employeeName').textContent = state.employeeName; $('deviceName').textContent = state.name;
    avatar($('profile'),state.employeeName,'');
    loadProfile().catch(error=>{if(error.status===401||error.code==='DEVICE_REVOKED')handleError(error);});
    renderStores();renderApps();panel('home');notice();
    if(!mobile&&!scheduler&&window.DeckersDeviceInfo&&Date.now()-lastDeviceReport>300000) {
      lastDeviceReport=Date.now();
      window.DeckersDeviceInfo.collect().then(info=>{if(version===revision&&workspace)return accountRequest('device-info',info);}).catch(()=>{});
    }
    networkCheckRevision++;$('connection').classList.remove('connected');
    $('connectionText').textContent='Store connection checked when needed';
    const localApp=state.apps.find(app=>app.localOnly);
    if(localApp)refreshStoreConnection(localApp,branch).catch(()=>{});
  }
  async function changeHomeStore(id){
    if(busy){renderStores();return;}
    const branch=selectableStore(id),previous=homeBranch,version=revision;
    if(!branch&&Number(id)!==Number(localStore?.id)){renderStores();notice('That store is no longer available to your account.',true);return;}
    if(branch===previous)return;
    busy=true;
    try{
      await sessionFor(branch);
      if(version!==revision)return;
      homeBranch=branch;await load();$('nextStore').value='';
    }catch(error){homeBranch=previous;renderStores();storeError(error,branch,()=>changeHomeStore(id));}
    finally{busy=false;}
  }
  async function openApp(app, button, screenPath, selectedBranch=undefined) {
    if (busy) return;
    const chosen=$('nextStore').value;
    const branch=selectedBranch!==undefined?selectedBranch:chosen?selectableStore(chosen):homeBranch;
    if(selectedBranch===undefined&&chosen&&!branch&&Number(chosen)!==Number(localStore?.id)){
      notice('That store is no longer available to your account.',true);return;
    }
    busy = true; button.disabled = true; notice();
    const version = revision;
    try {
      if(branch)await sessionFor(branch);
      const challenge=await localChallenge(app,branch);
      if(version!==revision)return;
      if(!workspace.screens)throw new Error('Open the updated Deckers workspace to use these screens.');
      const packet=await branchCall(branch,'screen',{app:app.key,...(challenge?{challenge}:{})});
      if(version!==revision)return;
      if(screenPath)packet.path=screenPath;
      await mountScreen(app,packet,branch);
      $('nextStore').value='';
      return true;
    } catch (error) {
      if(version!==revision)return;
      if (error.code === 'LAN_ONLY') {
        showNetworkDialog(branch);
        if(storeSelection&&selectedBranch===undefined&&!chosen){
          const nearby=await discoverStore();
          if(version===revision&&$('networkDialog').open&&nearby&&nearby.id!==Number(branch?.id||localStore?.id)){
            $('networkMessage').textContent=`Found ${nearby.name} on this network. Switch the workspace to ${nearby.name} to use its apps.`;
            const switchButton=document.createElement('button');
            switchButton.id='networkStoreSwitch';
            switchButton.type='button';switchButton.className='primary';switchButton.textContent=`Switch to ${nearby.name}`;
            switchButton.onclick=()=>{
              $('networkDialog').close();
              return changeHomeStore(nearby.id);
            };
            $('networkMessage').after(switchButton);
          }
        }
      }
      else if(branch)storeError(error,branch,()=>openApp(app,button,screenPath,branch));
      else { handleError(error); if (error.status === 403 && workspace) await load().catch(handleError); }
    } finally { busy = false; button.disabled = false; }
  }
  function closeScreen(force=false){if(!force&&disposeScreen?.canLeave&&!disposeScreen.canLeave())return false;disposeScreen?.();disposeScreen=null;activeApp=null;activeBranch=null;$('screenHost').replaceChildren();return true;}
  function showNetworkDialog(branch){
    const name=branch?.name||localStore?.name;
    connection(false,name);
    $('networkStoreSwitch')?.remove();
    $('networkMessage').textContent=`Could not verify the ${name||'store'} network. Check store Wi-Fi and allow local network access if your browser asks, then try again.`;
    if(!$('networkDialog').open)$('networkDialog').showModal();
  }
  async function discoverStore(){
    if(!storeSelection||!localStore?.id)return null;
    const candidates=new Map();
    for(const store of [...(localStore.assigned||[]),localStore]){
      const id=Number(store.id);
      if(/^[1-9][0-9]{0,8}$/.test(String(id)))candidates.set(id,{id,name:store.name});
    }
    const found=await Promise.all([...candidates.values()].map(async store=>{
      const controller=new AbortController(),timer=setTimeout(()=>controller.abort(),3000);
      try{
        const response=await fetch(`https://store-${store.id}-lan.deckers.gy:8444/mobile-management/network-location`,{
          credentials:'omit',redirect:'error',cache:'no-store',targetAddressSpace:'local',signal:controller.signal
        });
        if(response.ok&&(await response.json()).storeId===store.id)return store;
      }catch{
        // Missing DNS, local-network permission, or a disconnected listener.
      }finally{clearTimeout(timer);}
      return null;
    }));
    const matches=found.filter(Boolean);
    return matches.length===1?matches[0]:null;
  }
  async function refreshStoreConnection(app,branch){
    const check=++networkCheckRevision;
    const nearby=await discoverStore();
    if(check!==networkCheckRevision)return;
    if(nearby){
      connection(true,nearby.name);
      return;
    }
    await localChallenge(app,branch);
  }
  let networkCheckRevision=0;
  async function localChallenge(app,branch){
    if(!app.localOnly)return null;
    const check=++networkCheckRevision;
    for(let attempt=0;attempt<2;attempt++){
      const probe=await branchCall(branch,'network-challenge',{app:app.key}),url=new URL(probe.probeUrl);
      if(url.protocol!=='https:'||url.pathname!=='/mobile-management/network-probe')throw new Error('The store connection address is invalid.');
      try{
        await request(url.href,{challenge:probe.challenge},{credentials:'omit',timeout:10000});
        if(check===networkCheckRevision)connection(true,branch?.name||localStore?.name);
        return probe.challenge;
      }catch(cause){
        // Retry only the credential-free proof, before any item operation is sent.
        // Safari may need to reconnect its LAN socket after the app resumes.
        if(attempt===0){await new Promise(resolve=>setTimeout(resolve,250));continue;}
        if(check===networkCheckRevision)connection(false,branch?.name||localStore?.name);
        const error=new Error('Cannot reach the store network. Check store Wi-Fi and try again.');error.code='LAN_ONLY';error.cause=cause;throw error;
      }
    }
  }
  async function mountScreen(app,packet,branch){
    if(!closeScreen())return;activeApp=app;activeBranch=branch;$('screenTitle').textContent=app.name;
    $('screenStore').textContent=branch?.name||localStore?.name||'';$('screenStore').hidden=!$('screenStore').textContent;
    panel('screenPanel');
    const host=document.createElement('div');$('screenHost').append(host);
    const version=revision;
    if(app.key==='CUSTOM_ORDER_DESIGN'&&!new URL(packet.path,location.origin).searchParams.has('orderId')) {
      const form=document.createElement('form'),label=document.createElement('label'),input=document.createElement('input'),button=document.createElement('button'),message=document.createElement('p');
      form.className='auth';label.textContent='Custom order number';input.required=true;input.maxLength=160;input.autocomplete='off';label.append(input);button.type='submit';button.className='primary';button.textContent='Open order design';message.setAttribute('role','status');form.append(label,button,message);host.append(form);
      form.onsubmit=async event=>{event.preventDefault();button.disabled=true;message.textContent='Finding order...';try {
        const challenge=await localChallenge(app,branch),data=await branchCall(branch,'screen-api',{app:app.key,route:'mobile/orders/lookup',payload:{barcode:input.value.trim()},challenge});
        if(!data.found)throw new Error('No custom order matches that number at this store.');
        if(version!==revision||activeApp!==app)return;
        await mountScreen(app,{...packet,path:'/design.html?orderId='+encodeURIComponent(data.order.orderId)},branch);
      }catch(error){message.textContent=error.message;}finally{button.disabled=false;}};
      disposeScreen=()=>host.remove();return;
    }
    const dispose=await window.DeckersScreens.mount(host,packet,{
      session:()=>sessionFor(branch),
      ...(app.key==='PAYROLL'&&storeSelection?{switchPayrollStore:async (id,period)=>{
        const target=selectableStore(id);
        if(!target&&Number(id)!==Number(localStore?.id))throw new Error('This store is unavailable to your account.');
        return openApp(app,$('screenHome'),'/employees/payroll.html?period='+encodeURIComponent(period),target);
      }}:{}),
      ...(app.key==='INVENTORY_EXPENSE'?{inventoryExpense:{
        current:branch||localStore,
        stores:storeSelection?[localStore,...(localStore?.assigned||[]).filter(store=>store.id!==localStore.id)]:[branch||localStore],
        switchStore:async id=>{
          const target=selectableStore(id);
          if(!target&&Number(id)!==Number(localStore?.id))return;
          await openApp(app,$('screenHome'),undefined,target);
        },
        home:returnHome
      }}:{}),
      api:async(route,payload,key,signal)=>{
        let challenge=await localChallenge(app,branch);
        if(!storeSelection&&app.key==='PAYROLL'&&route==='payroll/dashboard'&&payload?.detectStore){
          try{challenge=await localChallenge({...app,localOnly:true},branch);}catch{connection(false);}
        }
        if(version!==revision||activeApp!==app)throw new DOMException('Screen closed','AbortError');
        return branchCall(branch,'screen-api',{app:app.key,route,payload,...(challenge?{challenge}:{})},{key,signal,timeout:180000});
      },
      error:error=>{
        if(error.code==='LAN_ONLY'){showNetworkDialog(branch);}
        else if(branch&&error.branch){
          if(app.key!=='INVENTORY_EXPENSE'||[401,403].includes(error.status))storeError(error,branch,async()=>{});
          if(error.status===401)error.status=409;
        }
        else if(error.status===401||['DEVICE_REVOKED','DEVICE_REQUIRED'].includes(error.code))handleError(error);
        else if(error.status===403&&['DEVICE_APP_DISABLED','ACCESS_DENIED'].includes(error.code)){returnHome();notice(error.message,true);}
      },
      home:returnHome,logout:async()=>{if(branch){await branchAuth(branch,'logout');branch.session=null;returnHome();}else{await auth('logout');signedOut();}},reload:()=>openApp(app,$('screenHome'),undefined,branch),
      navigate:url=>{
        const mapping={'/orders.html':'ORDERS','/employees/orders.html':'ORDERS','/inventory.html':'INVENTORY','/employees/inventory.html':'INVENTORY','/edit-items.html':'EDIT_ITEMS','/receiving.html':'RECEIVING','/background-remover.html':'IMAGE_STUDIO','/design.html':'CUSTOM_ORDER_DESIGN','/scheduler/':'SCHEDULER'};
        const target=workspace?.apps.find(candidate=>candidate.key===mapping[url.pathname]);
        if(target)openApp(target,$('screenHome'),url.pathname+url.search,branch);else returnHome();
      }
    });
    if(version!==revision||activeApp!==app)dispose();else disposeScreen=dispose;
  }
  async function submit(form, work) {
    const buttons = [...form.querySelectorAll('button')]; buttons.forEach(button => { button.disabled = true; });
    try { notice(); await work(); } catch (error) { handleError(error); } finally { buttons.forEach(button => { button.disabled = false; }); }
  }
  let loginPending=false, startup=Promise.resolve();
  $('loginForm').addEventListener('submit', event => {
    event.preventDefault();
    if(loginPending)return;
    loginPending=true;
    // Finish the initial session probe before starting a new login. Otherwise its
    // late 401 can clear the password or replace a successful sign-in screen.
    submit($('loginForm'), async () => {
      await startup;
      // iPhone Password AutoFill can submit before committing both DOM values.
      // Read on the next task; input/change events are not guaranteed.
      await new Promise(resolve=>setTimeout(resolve,0));
      const identifier=$('identifier').value.trim(),secret=$('password').value;
      if(!identifier || (!mobile && !secret)) {
        notice('Your saved login is ready to fill. Check the username and password, then tap Sign in.');
        return;
      }
      const result = await auth('login', {identifier, [mobile ? 'secret' : 'password']:secret});
      $('password').value = '';
      if (result.mfaRequired) {
        preauth = result.preauth; $('loginForm').hidden = true; $('mfaForm').hidden = false;
        if (result.qrCode) { $('mfaQr').src = result.qrCode; $('mfaQr').hidden = false; }
        $('mfaSecret').textContent = result.secret || ''; $('code').focus();
      } else { rememberDevice=result.rememberDevice===true; csrf = result.csrfToken; sharedSession=null; await load(); }
    }).finally(()=>{loginPending=false;});
  });
  $('mfaForm').addEventListener('submit', event => {
    event.preventDefault(); submit($('mfaForm'), async () => {
      const code = $('code').value; $('code').value = '';
      try { const result = await auth('verify', {preauth, code}); rememberDevice=result.rememberDevice===true; csrf = result.csrfToken; preauth = ''; $('mfaQr').removeAttribute('src'); $('mfaQr').hidden = true; $('mfaSecret').textContent = ''; await load(); }
      catch (error) { signedOut(); throw error; }
    });
  });
  $('restartLogin').onclick = () => { signedOut(); notice(); };
  function returnHome(){
    const branch=homeBranch;
    return load().catch(error=>branch?storeError(error,branch,returnHome):handleError(error));
  }
  $('screenHome').onclick = $('homeTab').onclick = returnHome;
  $('workspaceStore').onchange=()=>changeHomeStore($('workspaceStore').value);
  $('cancelStoreSignIn').onclick=()=>$('storeSignIn').close();
  $('storeSignIn').addEventListener('close',()=>{
    branchPrompt=null;
    for(const id of ['storePassword','storeMfaCode'])$(id).value='';
    $('storeMfaSecret').textContent='';$('storeMfaQr').removeAttribute('src');$('storeMfaQr').hidden=true;
  });
  $('storeLoginForm').onsubmit=event=>{
    event.preventDefault();
    const identifier=$('storeIdentifier').value.trim(),password=$('storePassword').value;
    $('storePassword').value='';
    storeSignIn($('storeLoginForm'),pending=>branchAuth(pending.branch,'login',{identifier,password}));
  };
  $('storeMfaForm').onsubmit=event=>{
    event.preventDefault();
    const code=$('storeMfaCode').value;$('storeMfaCode').value='';
    storeSignIn($('storeMfaForm'),pending=>branchAuth(pending.branch,'verify',{preauth:pending.preauth,code}));
  };
  $('accountTab').onclick = $('profile').onclick = () => { if(closeScreen()){panel('account');loadProfile().catch(handleError);} };
  $('editNickname').onclick=$('editNicknamePrimary').onclick=()=>{$('nicknameStatus').textContent='';$('nicknameInput').value=accountProfile?.nickname||'';$('nicknameDialog').showModal();$('nicknameInput').focus();};
  $('cancelNickname').onclick=()=>$('nicknameDialog').close();
  $('changePassword').onclick=()=>{$('passwordForm').reset();$('passwordStatus').textContent='';$('passwordDialog').showModal();$('currentPassword').focus();};
  $('cancelPassword').onclick=()=>{$('passwordDialog').close();$('passwordForm').reset();};
  $('passwordDialog').addEventListener('close',()=>{$('passwordForm').reset();});
  async function accountSubmit(form,status,work) {
    const version=revision,buttons=[...form.querySelectorAll('button')];buttons.forEach(button=>button.disabled=true);status.textContent='';
    try{await work(version);}catch(error){if(version===revision){status.textContent=error.message;if(['SESSION_REQUIRED','SESSION_EXPIRED','DEVICE_REVOKED','DEVICE_REQUIRED','DEVICE_APP_DISABLED'].includes(error.code))handleError(error);}}
    finally{buttons.forEach(button=>button.disabled=false);}
  }
  $('nicknameForm').onsubmit=event=>{event.preventDefault();accountSubmit($('nicknameForm'),$('nicknameStatus'),async version=>{
    const profile=await accountRequest('nickname',{nickname:$('nicknameInput').value.trim()});
    if(version!==revision)return;renderProfile(profile);$('nicknameDialog').close();notice('Nickname saved.');
  });};
  $('passwordForm').onsubmit=event=>{event.preventDefault();accountSubmit($('passwordForm'),$('passwordStatus'),async version=>{
    if($('newPassword').value!==$('confirmPassword').value)throw new Error('The new passwords do not match.');
    await accountRequest('password',{currentPassword:$('currentPassword').value,newPassword:$('newPassword').value,code:$('passwordCode').value.trim()});
    if(version!==revision)return;$('passwordForm').reset();$('passwordDialog').close();notice('Password updated. Your other Deckers workspace sessions have been signed out.');
  });};
  $('search').oninput = renderApps;
  $('refresh').onclick = () => submit($('account'), returnHome);
  $('logout').onclick = () => submit($('account'), async () => {
    await Promise.allSettled([...branches.values()].filter(branch=>branch.session).map(branch=>branchAuth(branch,'logout')));
    const session=await auth('session');csrf=session.csrfToken;await auth('logout');signedOut();notice('Signed out. This device remains approved.');
  });
  $('repairDevice').onclick=()=>window.DeckersReconnect?.show();
  $('retryApproval').onclick = () => start().catch(handleError);
  // Hiding the app for camera use or app switching must not sign the employee out.
  window.addEventListener('pagehide', () => {
    for(const branch of branches.values())if(branch.session&&!branch.session.rememberDevice)fetch(branch.origin+'/employees/api/v1/auth/logout',{
      method:'POST',credentials:'include',redirect:'error',keepalive:true,headers:{'Content-Type':'application/json','X-CSRF-Token':branch.session.csrfToken,'X-Deckers-Workspace-Store':String(branch.id)},body:'{}'}).catch(()=>{});
    if (mobile || scheduler || !workspace || rememberDevice || !csrf) return;
    fetch(api + (mobile ? 'logout' : 'auth/logout'), {method:'POST',credentials:'same-origin',keepalive:true,headers:{'Content-Type':'application/json','X-CSRF-Token':csrf},body:'{}'}).catch(()=>{});
    clearPrivate();
  });
  window.addEventListener('pageshow', event => { if(event.persisted)start().catch(handleError); });
  window.addEventListener('offline', () => { networkCheckRevision++;connection(false); });
  window.addEventListener('online', () => {
    if(!workspace||busy||branchPrompt)return;
    const app=activeApp||workspace.apps.find(app=>app.localOnly);
    if(app?.localOnly)refreshStoreConnection(app,activeApp?activeBranch:homeBranch).catch(()=>{});
  });
  document.addEventListener('visibilitychange', () => {
    if(document.hidden||!workspace||busy||branchPrompt)return;
    if(activeApp){
      const branch=activeBranch,opened=activeApp;
      branchCall(branch,'state').then(state=>{if(activeApp===opened&&activeBranch===branch&&!state.apps.some(app=>app.key===opened.key))returnHome();})
        .catch(error=>branch?storeError(error,branch,async()=>{}):handleError(error));
    }else if(!$('account').hidden)loadProfile().catch(handleError);
    else returnHome();
  });
  async function start() {
    const fragment = new URLSearchParams(location.hash.slice(1)), confirmationUrl = location.href;
    history.replaceState(null, '', location.pathname);
    if (fragment.has('link')) {
      panel('confirmation');
      try {
        const requestId = fragment.get('link'), info = await call('link-info', {requestId});
        notice(`Connect ${info.appName} to ${info.deviceName}? Only confirm a request you started on this phone.`);
        const confirm = document.createElement('button'); confirm.className = 'primary'; confirm.textContent = 'Connect this app';
        confirm.onclick = () => submit($('confirmation'), async () => { await call('approve-link', {requestId}); confirm.remove(); notice('Connected. Return to your home-screen app.'); });
        $('confirmation').replaceChildren(confirm);
      } catch (error) {
        notice(error.message + ' Open this link in the Safari browser where you paired this phone.', true);
        const link = document.createElement('a'); link.href = confirmationUrl; link.textContent = 'Open this confirmation link in your paired Safari browser'; $('confirmation').replaceChildren(link);
      }
      return;
    }
    if(fragment.has('repair')){try{await call('repair',{token:fragment.get('repair')});}catch(error){window.DeckersReconnect?.show();throw error;}}
    if (fragment.has('pair')) await call('pair', {token:fragment.get('pair')});
    if (fragment.has('handoff')) { const result = await call('redeem', {token:fragment.get('handoff')}); location.replace(result.url); return; }
    // Native authentication retains existing MFA, session expiry and CSRF checks.
    const session = await auth('session'); sharedSession=session; rememberDevice=session.rememberDevice===true; csrf = session.csrfToken;
    await load();
  }
  startup=start().catch(error=>{
    // The initial unauthenticated probe must not erase credentials being filled
    // by the password manager. It has no private workspace to clear yet.
    if(error.status===401 && !workspace) {
      panel('loginPanel');$('loginForm').hidden=false;$('mfaForm').hidden=true;
      if(!['SESSION_REQUIRED','LOGIN_REQUIRED'].includes(error.code))notice(error.message,true);
    } else handleError(error);
  });
})();
