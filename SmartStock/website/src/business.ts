import type {Product} from './ProductPage';
import type {CustomServiceItem} from './ServiceItemDetail';
import type {SearchGroup} from './search.mjs';
import type {Shirt} from './shirtDesign';
import {serviceCover,serviceItemGallery} from './serviceItemGallery.mjs';

export type BusinessItem={topic:string;item:CustomServiceItem};
export type PrintLink={topic:string;label:string;detail:string;art:'banner'|'billbook'|'cards'|'labels'};

// Use the selected store's active directory. Billbooks can be a custom
// category at one location and an enquiry under business printing at another.
export function printLinks(topics:string[],groups:SearchGroup[]){
  const printed:PrintLink[]=[];
  const add=(link:PrintLink)=>{if(topics.includes(link.topic))printed.push(link);};
  add({topic:'Large Format Printing',label:'Large format printing',art:'banner',
    detail:'Banners, posters and signs for your shop or event.'});
  const bills=groups.find(g=>topics.includes(g.topic)&&g.items.some(isBillbook));
  if(bills){
    const names=bills.items.filter(isBillbook).map(item=>item.name);
    const both=names.some(n=>/\bcarbonless\b/i.test(n))&&names.some(n=>/\bcarbon\b/i.test(n));
    add({topic:bills.topic,label:'Billbooks',art:'billbook',
      detail:both?'Choose carbon or carbonless copies for sales and receipts.':'Printed books for invoices and receipts.'});
  }else{
    add({topic:'Business Printing',label:'Billbooks & forms',art:'billbook',detail:'Ask about billbooks, receipt books and invoice forms.'});
  }
  add({topic:'Business Cards',label:'Business cards',art:'cards',detail:'Share your contact details at meetings and events.'});
  add({topic:'Stickers & Labels',label:'Stickers & labels',art:'labels',detail:'Add your logo to bags, boxes and product packaging.'});
  return printed;
}
function isBillbook(item:CustomServiceItem){
  return !unavailable(item)&&/\bbill[ -]?books?\b/i.test(item.name+' '+(item.itemType||''));
}
function unavailable(item:CustomServiceItem){
  return item.outOfStock||!!item.variants?.length&&item.variants.every(v=>v.outOfStock);
}

const serviceSections=[
  {name:'Print & stationery',topics:['Business Stationery','Business Printing','Business Cards','Stationery','Document Printing','Custom Printing']},
  {name:'Signs & packaging',topics:['Large Format Printing','Signs & Banners','Banner Printing','Signs','Stickers & Labels','Vinyl Cutting']},
  {name:'Team uniforms',topics:['Embroidery','Custom T-Shirts','Custom Apparel','Custom Apparel & Accessories']},
  {name:'Gifts & displays',topics:['Sublimation','Laser Engraving','Personalized Gifts','Photo Printing & Framing','3D Printing']}
];
export function businessServices(topics:string[]){
  return serviceSections.map((section,index)=>({...section,index,topics:section.topics.filter(name=>topics.includes(name))}))
    .filter(section=>section.topics.length);
}

// Both stores list the plain flask as "Flask" with the capacity in size.
// Some listings include it in the name. Do not substitute a two-tone or speaker style.
export function isStandardFlask(item:CustomServiceItem){
  const capacity=/\b20\s*oz\b/i;
  const size=item.size?.trim();
  const is20oz=size?/^20\s*oz$/i.test(size):capacity.test(item.name);
  return is20oz&&/^(?:(?:plain|standard|regular|white|sublimation)\s+)?flask$/i.test(item.name.replace(capacity,'').trim());
}

// Match by purpose, never by store-specific IDs. A missing slot stays empty
// instead of promoting an unrelated personal gift or another colour of a mug.
const gifts=[
  /\b(?:coffee|ceramic|branded|printed|custom|plain) mugs?\b|^mugs?$/i,/\bmouse[ -]?pads?\b/i,/\bnotebooks?\b/i,
  isStandardFlask,/\bkey[ -]?(?:chains?|rings?)\b/i,/\bwater bottles?\b/i,
  /\b(?:phone holders?|phone stands?)\b/i,/\b(?:desk |branded )?calendars?\b/i
];
const workplace=[
  /\bname[ -]?(?:tags?|badges?|plates?)\b/i,/\b(?:rubber |custom |self[ -]inking )?stamps?\b/i,
  /\b(?:regular plaque|award|trophy|engraved plaque)s?\b/i,/\bdisplay stands?\b/i
];
const personal=/\b(?:baby|kids?|children|hearts?|wedding|birthday|valentine|speaker|glitter|glittery)\b/i;
function pickItems(candidates:BusinessItem[],patterns:(RegExp|((item:CustomServiceItem)=>boolean))[]){
  const result:BusinessItem[]=[];
  for(const pattern of patterns){
    const matches=typeof pattern==='function'?pattern:(item:CustomServiceItem)=>pattern.test(item.name);
    const match=candidates.find(row=>matches(row.item)&&!result.some(other=>other.item.id===row.item.id));
    if(match)result.push(match);
  }
  return result;
}

export function businessItems(groups:SearchGroup[],storeId:number){
  const available=groups.flatMap(({topic,items})=>items.flatMap(item=>{
    if(unavailable(item)||personal.test(item.name))return [];
    const cover=serviceCover(item,serviceItemGallery(item,storeId));
    if(!cover||item.variants?.some(v=>v.id===cover.variantId&&v.outOfStock))return [];
    return [{topic,item}];
  }));
  return {gifts:pickItems(available,gifts),workplace:pickItems(available,workplace)};
}

export function staffShirt(shirts:Shirt[]){
  const available=shirts.filter(s=>!s.outOfStock&&s.variants.some(v=>!v.outOfStock));
  const polo=available.filter(s=>s.config.shirtType==='COLLARED');
  const neutral=(s:Shirt)=>/\b(black|navy|white|dark blue|charcoal)\b/i.test(s.name);
  return polo.find(neutral)||polo[0]||available.find(neutral);
}

export function officePicks(products:Product[]){
  const available=products.filter(p=>p.image&&['In Stock','Low Stock'].includes(p.availability));
  const picks:Product[]=[];
  for(const pattern of [
    /\b(?:desk|desktop|printing) calculator\b/i,/\b(?:cash )?receipt book\b/i,/\b(?:ledgers?|account books?)\b/i,
    /\bdesk organi[sz]er\b/i,/\b(?:ring binders?|expanding files?)\b/i,/\b(?:full strip )?stapler\b/i,
    /\b(?:window|white|business) envelopes?\b/i,/\b(?:stamp pads?|hole punch)\b/i
  ]){
    const matches=available.filter(p=>pattern.test(p.name)&&!picks.some(other=>p.id===other.id||p.groupId&&p.groupId===other.groupId));
    const pick=matches.find(p=>p.availability==='In Stock')||matches[0];
    if(pick)picks.push(pick);
    if(picks.length===4)break;
  }
  return picks;
}
