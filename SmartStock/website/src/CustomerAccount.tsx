import React, {useEffect, useState} from 'react';
import {ArrowUpRight, ChevronRight, CloudUpload, Gift, MapPin, ReceiptText, UserRound} from 'lucide-react';
import './customer-account.css';

export type CustomerProfile = {
  name:string; email:string; phone?:string; displayName?:string;
  contactPhone?:string; contactEmail?:string; balance?:number
};
export type Rewards = {
  unavailable?:boolean; points:number; pendingPoints:number; value:number; reservedPoints:number;
  localPendingDocuments:number; history:{kind:string; at:string; points:number}[]
};
type UploadReceipt = {id:string; storeName:string; count:number; submittedAt:number; expiresAt:number};
type Request = <T,>(path:string,body?:object)=>Promise<T>;
type Props = {
  profile:CustomerProfile; rewards?:Rewards; unavailable:string[];
  uploads:boolean; recent:{number:string; date:string; storeName?:string; total:number; currency?:string}[];
  balances:React.ReactNode; purchases:React.ReactNode; orders:React.ReactNode;
  request:Request; refresh:()=>Promise<void>; renew:(csrf:string)=>void;
  money:(amount:number,currency?:string)=>string; openUpload:()=>void; busy:boolean
};

function Settings({profile,request,refresh,renew}:Pick<Props,'profile'|'request'|'refresh'|'renew'>){
  const [mode,setMode]=useState<'profile'|'profile-confirm'|'password'>('profile');
  const [busy,setBusy]=useState(false),[note,setNote]=useState(''),[error,setError]=useState('');
  const [recipient,setRecipient]=useState('');
  function switchTo(next:typeof mode){setMode(next);setNote('');setError('');}
  async function save(e:React.FormEvent<HTMLFormElement>){
    e.preventDefault();
    const form=e.currentTarget, fields=Object.fromEntries(new FormData(form));
    setBusy(true);setError('');setNote('');
    try{
      const result=await request<{csrf?:string}>('auth/'+mode,fields);
      if(mode==='password'&&result.csrf){
        renew(result.csrf);form.reset();setNote('Password changed. Other sessions have been signed out.');
      }else if(mode==='profile'){
        setRecipient(String(fields.contactEmail));setMode('profile-confirm');
      }else{
        await refresh();setMode('profile');setNote('Your contact preferences have been saved.');
      }
    }catch(e){setError(e instanceof Error?e.message:'Please try again.');}
    finally{setBusy(false);}
  }
  return <div className="customer-settings">
    <section><h2>Account details</h2><p>{profile.name}</p><p>{profile.email}</p><p>{profile.phone}</p>
      <p>Your sign-in email and store phone number link your purchases. Ask your store to correct either one.</p>
      <button className="text-link" disabled={busy} onClick={()=>switchTo(mode==='password'?'profile':'password')}>
        {mode==='password'?'Contact preferences':'Change password'} <ChevronRight size={16}/>
      </button>
    </section>
    <form key={mode} onSubmit={save}>
      <h2>{mode==='password'?'Change password':mode==='profile'?'Contact preferences':'Verify your email'}</h2>
      {mode==='profile'&&<>
        <p>Choose how staff can contact you about uploads. We’ll send a code to the contact email below.</p>
        <label>Preferred name<input required name="displayName" maxLength={150} autoComplete="name" defaultValue={profile.displayName||profile.name}/></label>
        <label>Contact email<input required type="email" name="contactEmail" autoComplete="email" defaultValue={profile.contactEmail||profile.email}/></label>
        <label>Callback number<input required type="tel" name="contactPhone" autoComplete="tel" maxLength={32} defaultValue={profile.contactPhone||profile.phone}/></label>
      </>}
      {mode==='profile-confirm'?<>
        <p>Enter the six-digit code sent to {recipient}. It expires in ten minutes.</p>
        <label>Verification code<input name="code" required inputMode="numeric" autoComplete="one-time-code" pattern="[0-9]{6}"/></label>
        <button type="button" className="text-link" disabled={busy} onClick={()=>switchTo('profile')}>Edit details or request another code</button>
      </>:<label>Current password<input type="password" name="currentPassword" required maxLength={128} autoComplete="current-password"/></label>}
      {mode==='password'&&<label>New password (12 or more characters)<input type="password" name="password" required minLength={12} maxLength={128} autoComplete="new-password"/></label>}
      {error&&<p role="alert">{error}</p>}{note&&<p role="status">{note}</p>}
      <button className="primary" disabled={busy}>{busy?'Please wait…':mode==='profile'?'Send verification code':mode==='password'?'Update password':'Confirm changes'}</button>
    </form>
  </div>;
}

function Uploads({request,openUpload,busy}:Pick<Props,'request'|'openUpload'|'busy'>){
  const [receipts,setReceipts]=useState<UploadReceipt[]>(),[error,setError]=useState('');
  useEffect(()=>{
    let live=true;
    request<{receipts:UploadReceipt[]}>('upload-receipts').then(r=>{if(live)setReceipts(r.receipts);})
      .catch(e=>{if(live)setError(e.message);});
    return ()=>{live=false;};
  },[]);
  return <section><button className="primary" onClick={openUpload} disabled={busy}>Upload documents <ArrowUpRight size={18}/></button>
    <h2>Upload receipts</h2><p>Originals expire after 14 days unless staff save or archive them.</p>
    {error?<p role="alert">{error}</p>:!receipts?<p>Loading receipts…</p>:!receipts.length?<p>No uploads yet.</p>:
      receipts.map(r=><article className="customer-row" key={r.id}><div><strong>{r.storeName} · {r.count} {r.count===1?'file':'files'}</strong>
        <small>{new Date(r.submittedAt).toLocaleString()} · {r.id}</small></div>
        <span>{Date.now()>=r.expiresAt?'Expired':'Expires'} {new Date(r.expiresAt).toLocaleString()}</span></article>)}
  </section>;
}

export function CustomerAccount(props:Props){
  const {profile,rewards,unavailable,uploads,balances,purchases,orders,recent,money,openUpload,busy}=props;
  const [page,setPage]=useState('Overview');
  const links=['Overview','Purchases',...(rewards?['Rewards']:[]),'Orders',...(uploads?['Uploads']:[]),'Account'];
  const active=links.includes(page)?page:'Overview';
  return <div className="customer-dashboard">
    <nav aria-label="Account sections">{links.map(link=><button key={link} aria-current={active===link?'page':undefined} onClick={()=>setPage(link)}>{link}</button>)}</nav>
    {!!unavailable.length&&<p role="status">History is temporarily unavailable for {unavailable.join(', ')}. Check again later.</p>}
    {active==='Overview'&&<>
      <div className="customer-grid">
        <article><UserRound/><h2>{profile.displayName||profile.name}</h2><p>{profile.contactEmail||profile.email}</p>
          <button className="text-link" onClick={()=>setPage('Account')}>Manage account <ChevronRight size={16}/></button></article>
        {rewards&&<article><Gift/><h2>{rewards.unavailable?'Rewards unavailable':rewards.points.toLocaleString()+' points'}</h2>
          {!rewards.unavailable&&<p>{money(rewards.value)} available · {rewards.pendingPoints} pending</p>}
          <button className="text-link" onClick={()=>setPage('Rewards')}>View rewards <ChevronRight size={16}/></button></article>}
        {uploads&&<article className="customer-send"><CloudUpload/><h2>Send files to a store</h2><p>Choose Skeldon or Rose Hall and add instructions.</p>
          <button className="primary" disabled={busy} onClick={openUpload}>Upload documents <ArrowUpRight size={18}/></button></article>}
      </div>
      <h2><ReceiptText/> Recent purchases</h2>
      {!recent.length&&<p>No purchases available yet.</p>}
      {recent.map((r,i)=><div className="customer-row" key={i}><div><strong>{r.storeName}</strong>
        <small>{new Date(r.date).toLocaleDateString()} · {r.number}</small></div><strong>{money(r.total,r.currency)}</strong></div>)}
      <button className="text-link" onClick={()=>setPage('Purchases')}>View all receipts <ChevronRight size={16}/></button>
      <h2><MapPin/> Store balances</h2>{balances}
    </>}
    {active==='Purchases'&&purchases}
    {active==='Orders'&&orders}
    {active==='Rewards'&&rewards&&(rewards.unavailable?<p>We couldn’t reach the loyalty service. Please check back later.</p>:<>
      <h2>{rewards.points.toLocaleString()} available points · {money(rewards.value)}</h2>
      <p>{rewards.pendingPoints} pending · {rewards.reservedPoints} reserved</p>
      {rewards.localPendingDocuments>0&&<p>Recent purchases are still syncing.</p>}
      <h2>Points history</h2>
      {!rewards.history.length&&<p>No points activity yet.</p>}
      {rewards.history.map((m,i)=><div className="customer-row" key={i}><div><strong>{m.kind.replaceAll('_',' ')}</strong>
        {m.at&&<small>{new Date(m.at).toLocaleString()}</small>}</div><span>{m.points.toLocaleString()} points</span></div>)}
    </>)}
    {active==='Account'&&<Settings {...props}/>}
    {active==='Uploads'&&<Uploads {...props}/>}
  </div>;
}
