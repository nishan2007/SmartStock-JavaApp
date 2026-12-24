import {useState} from 'react';
import {ArrowRightLeft,Check,Copy,Mail,MapPin} from 'lucide-react';
import {isTransfer,soldEverywhere,stocked,stockedElsewhere,type Stock} from './branchStock';

export function stockText(stock:Stock){
  const {local,locations}=stock;
  const available=locations.filter(s=>stocked(s.status));
  const elsewhere=stockedElsewhere(stock);
  const names=elsewhere.map(s=>s.name).join(' and ');
  if(soldEverywhere(stock))return {tone:'out',text:'Out of stock at all stores'};
  if(!local){
    if(available.length===locations.length)return {tone:'in',text:locations.length===2?'In stock at both stores':'In stock at all stores'};
    return names?{tone:'in',text:'Available at '+names}:{tone:'check',text:'Check store availability'};
  }
  if(stocked(local.status))return {tone:'in',text:(local.status==='Low Stock'?'Low stock at ':'In stock at ')+local.name};
  const unknown=locations.filter(s=>s.id!==local.id&&s.status==='Unknown').map(s=>s.name).join(' and ');
  return {
    tone:local.status==='Unknown'?'check':'local-out',
    text:local.status==='Unknown'?'Check stock at '+local.name:'Out of stock at '+local.name,
    other:names?'Available at '+names:unknown?'Check stock at '+unknown:undefined,
    transfer:!!names
  };
}

export function StockLine({stock}:{stock?:Stock}){
  if(!stock)return null;
  const {tone,text,other,transfer}=stockText(stock);
  return <span className="branch-stock" data-state={tone}>
    <span>{text}</span>
    {other&&<span className={transfer?'other-stock':'check-stock'}><MapPin size={13} aria-hidden="true"/>{other}</span>}
  </span>;
}

type Details={stock?:Stock;name:string;size?:string;color?:string;sku?:string};
export function TransferEnquiry({item}:{item:Details}){
  const stock=item.stock;
  if(!stock?.local||!isTransfer(stock))return null;
  const from=stockedElsewhere(stock)[0],to=stock.local;
  const contact=to.email?to:from;
  const description=[item.name,item.size,item.color,item.sku?'SKU '+item.sku:''].filter(Boolean).join(' · ');
  const message='Hello Deckers, could you confirm availability of '+description+' for pickup at '+to.name+
    '? I saw it listed at '+from.name+'. If needed, could you transfer it and let me know the price and pickup date?';
  return <TransferMessage key={message} message={message} destination={to.name} contact={contact}/>;
}

function TransferMessage({message,destination,contact}:{message:string;destination:string;contact:{email?:string;name:string}}){
  const [copied,setCopied]=useState('');
  const copy=async()=>{
    try{await navigator.clipboard.writeText(message);setCopied('Message copied');}
    catch{setCopied('Select the message above to copy it.');}
  };
  return <details className="transfer-enquiry">
    <summary><ArrowRightLeft size={16} aria-hidden="true"/>Ask about a transfer</summary>
    <p>Show or send this message to our team. We’ll confirm stock and pickup at {destination}.</p>
    <p className="transfer-message">{message}</p>
    <div>
      <button type="button" onClick={copy}>{copied==='Message copied'?<Check size={15}/>:<Copy size={15}/>}Copy message</button>
      {contact.email&&<a href={'mailto:'+contact.email+'?subject='+encodeURIComponent('Transfer enquiry for '+destination)+'&body='+encodeURIComponent(message)}>
        <Mail size={15}/>Email {contact.name}</a>}
    </div>
    {copied&&<small role="status">{copied}</small>}
  </details>;
}
