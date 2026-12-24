import {useEffect,useRef,useState} from 'react';
import {ArrowRight,ArrowUp,Check,Copy,Mail,MapPin,Phone,X} from 'lucide-react';
import {storeLabel} from './shop.mjs';
import {serviceAvailable} from './services.mjs';
import type {ProjectOption} from './serviceGuides';

type ContactStore={
  store:{id:number;name:string;address?:string};
  branding?:{
    addressLine1?:string;addressLine2?:string;phoneLine1?:string;phoneLine2?:string;emailLine1?:string;emailLine2?:string;
  };
  unavailableServices?:string[];
};
type Props={
  topic:string;option:ProjectOption;item?:{name:string;size:string;color:string}|null;
  catalog:ContactStore;peers:ContactStore[];allStores:boolean;onStores:()=>void;onClear:()=>void;
};

// Preferences contain display text. Only build links from a single plain address or phone number.
function contactFor({store,branding}:ContactStore){
  const lines=(...values:(string|undefined)[])=>[...new Set(values.map(value=>value?.trim()).filter((s):s is string=>!!s))];
  const email=lines(branding?.emailLine1,branding?.emailLine2).find(value=>/^[\w.+-]+@[\w.-]+\.[a-z]+$/i.test(value));
  const phone=lines(branding?.phoneLine1,branding?.phoneLine2).map(value=>value.replace(/[ ().-]/g,'')).find(value=>/^\+?\d{7,15}$/.test(value));
  const address=lines(store.address,branding?.addressLine1,branding?.addressLine2).join(' ');
  return {id:store.id,name:storeLabel(store.name),email,phone,address};
}

export function PricingContact({topic,option,item,catalog,peers,allStores,onStores,onClear}:Props){
  const [notes,setNotes]=useState('');
  const [copied,setCopied]=useState<'done'|'manual'>();
  const fallback=useRef<HTMLTextAreaElement>(null);
  const local=contactFor(catalog);
  const other=peers.filter(peer=>serviceAvailable(topic,peer.unavailableServices||[])).map(contactFor).filter(s=>s.email||s.phone);
  const contacts=allStores?[local,...other]:local.email||local.phone?[local]:[local,...other.slice(0,1)];
  const direct=contacts.some(s=>s.email);
  const selection=item&&[item.name,item.size,item.color].filter(Boolean).join(' · ');
  const subject=(topic+' pricing'+(allStores?'':' at '+local.name)).replace(/[\r\n]/g,' ');
  const opening='Hello Deckers, could you quote for '+option.request+'?'+(allStores?'':' My preferred store is '+local.name+'.');
  const message=[opening,selection,notes.trim()].filter(Boolean).join('\n\n');
  useEffect(()=>setCopied(undefined),[message]);
  const backToOptions=()=>{
    const choice=document.querySelector<HTMLButtonElement>('.project-choices [aria-pressed=true]');
    choice?.focus({preventScroll:true});
    choice?.scrollIntoView({block:'center'});
  };
  const copy=async()=>{
    try{
      await navigator.clipboard.writeText(message);
      setCopied('done');
    }catch{
      setCopied('manual');
      requestAnimationFrame(()=>fallback.current?.select());
    }
  };
  return <section className="store-enquiry pricing-contact" aria-label="Contact us for pricing" tabIndex={-1}>
    <div>
      <h2>Tell us about your project</h2>
      <p>Share what you know, even if it’s just an idea. We’ll talk through options, pricing and timing with you.</p>
      <div className="enquiry-draft">
        <p>{opening}</p>
        {selection&&<div><strong>{selection}</strong><button type="button" aria-label="Remove selected item" onClick={onClear}><X size={17}/></button></div>}
        <label>Add details to your enquiry <span>(optional)</span>
          <textarea maxLength={800} rows={3} placeholder={option.example} value={notes} onChange={event=>setNotes(event.target.value)}/>
        </label>
      </div>
      <div className="enquiry-tools">
        <button className="more-link" type="button" onClick={copy}>{copied==='done'?<Check size={17}/>:<Copy size={17}/>}Copy enquiry</button>
        {(option.kind==='store'||item)&&<button className="more-link" type="button" onClick={backToOptions}>Back to options <ArrowUp size={16}/></button>}
      </div>
      <span role="status">{copied==='done'?'Enquiry copied':copied==='manual'?'Select and copy the message below.':''}</span>
      {copied==='manual'&&<textarea ref={fallback} rows={4} aria-label="Enquiry to copy" readOnly value={message}/>}
    </div>
    <div className="contact-stores">
      <h3>{direct?'Send your enquiry':'Talk to our team'}</h3>
      <p>{direct?'Open a draft in your email app and attach a photo or sketch if you have one.':'Copy your enquiry or show it to us in store. Bring a photo or sketch if you have one.'}</p>
      {contacts.map(store=><div className="contact-store" key={store.id}>
        {!allStores&&store.id!==local.id&&<p>For help with your {local.name} enquiry, you can also contact our team in {store.name}.</p>}
        {store.address&&<p><MapPin size={16}/><span><strong>{store.name}</strong> · {store.address}</span></p>}
        <div>
          {store.email&&<a className="button-solid" href={'mailto:'+store.email+'?subject='+encodeURIComponent(subject)+'&body='+encodeURIComponent(message)}>
            <Mail size={17}/>Email {store.name}</a>}
          {store.phone&&<a className="button-outline" href={'tel:'+store.phone}><Phone size={17}/>Call {store.name}</a>}
        </div>
        {store.email&&<small>{store.email}</small>}
        {store.phone&&<small>{store.phone}</small>}
      </div>)}
      <button className="more-link" type="button" onClick={onStores}>Find your store <ArrowRight size={16}/></button>
    </div>
  </section>;
}
