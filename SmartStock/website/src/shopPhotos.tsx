import {useState} from 'react';
import type {Product} from './ProductPage';
import type {Shirt} from './shirtDesign';
import type {SearchGroup} from './search.mjs';
import {departments,inDepartment} from './shop.mjs';
import {serviceItemGallery} from './serviceItemGallery.mjs';
import type {Listing} from './branchStock';
import {isStandardFlask} from './business';

type Photo=Listing&{name:string;src:string;id:number};
// One subject per position, in order of preference. Keep the mix of products
// even when a store has many different sizes or colours of a single item.
const departmentMixes:Record<string,RegExp[][]>={
  stationery:[
    [/^notebook\b/i,/\bs\.note\b/i,/fibre tip pen/i,/journal/i],
    [/inkjoy gel/i,/dispenser note/i,/\bgel pens?\b/i,/ball ?point/i],
    [/sticky notes? pastel/i,/glowline highlighter/i,/sticky notes?/i,/highlighter/i]
  ],
  'arts-crafts':[
    [/^water paint/i,/\boil paint/i,/crayons/i,/oil pastels/i],
    [/^paint brush/i,/school glue stick/i,/glue stick/i],
    [/foam rose/i,/modell?ing clay/i,/glitter glue/i,/craft foam/i]
  ],
  school:[
    [/pencil case/i,/^exercise book/i,/composition book/i,/pencil box/i],
    [/wood ruler/i,/clear ruler/i,/geometry set/i],
    [/neon.*sharpener/i,/sharpener/i,/erasers?\b/i]
  ],
  office:[
    [/hard cover file blue/i,/^manila file\b/i,/ring binder/i,/folder/i],
    [/^stapler\b/i,/stapler/i,/hole punch/i],
    [/colou?red paper clips/i,/colou?r binder clips/i,/binder clips?/i,/paper clips/i]
  ]
};
const firstMatch=<T extends {name:string},>(list:T[],patterns:RegExp[])=>{
  for(const pattern of patterns){
    const hit=list.find(item=>pattern.test(item.name));
    if(hit)return hit;
  }
};
const sameProduct=(a:Product,b:Product)=>a.id===b.id||a.name.toLowerCase()===b.name.toLowerCase()
  ||(!!a.groupId&&a.groupId===b.groupId);

// Match the current branch's catalogue by product type. Stock, photos, local
// IDs and selections can all change without having to republish the website.
export function shopPhotos(storeId:number,products:Product[],groups:SearchGroup[],shirts:Shirt[]){
  const available=products.filter(p=>p.image&&p.availability!=='Out of Stock');
  const image=(item?:Listing&{id:number;name:string},kind=''):Photo|undefined=>{
    if(!item)return;
    const source=item.photoSource||item.source||{storeId,id:item.id};
    return {id:item.id,name:item.name,stock:item.stock,src:'/shop/image?storeId='+source.storeId+(kind?'&kind='+kind:'')+'&id='+source.id};
  };
  const scene=(photos:(Photo|undefined)[])=>photos.length===3&&photos.every(p=>p!==undefined)
    &&new Set(photos.map(p=>p.src)).size===3?photos:undefined;
  const supplies=[
    firstMatch(available,[/^notebook$/i,/^exercise book$/i,/sketchbook/i]),
    firstMatch(available,[/neon gel pen/i,/highlighter purple/i,/highlighters?/i]),
    firstMatch(available,[/premium acrylic paint/i,/fabric paint/i,/oil pastels/i])
  ];
  const collages:Record<string,Photo[]|undefined>={};
  for(const department of departments){
    let choices=available.filter(p=>inDepartment(p,department))
      .map(product=>({product,name:[product.name,product.color].filter(Boolean).join(' ')}));
    const selected:Product[]=[];
    for(const patterns of departmentMixes[department.id]||[]){
      // Prefer a different photo from the main banner when there is a choice.
      const alternatives=choices.filter(({product})=>!supplies.includes(product));
      const match=firstMatch(alternatives,patterns)||firstMatch(choices,patterns);
      if(!match)break;
      selected.push(match.product);
      choices=choices.filter(({product})=>!sameProduct(product,match.product));
    }
    collages[department.id]=scene(selected.map(p=>image(p)));
  }
  // Respect the store's own picks before filling open places with examples
  // from the four core departments. Don't feature several sizes of one item.
  const picks:Product[]=[];
  const add=(item?:Product)=>{
    if(item&&picks.length<4&&!picks.some(p=>sameProduct(p,item)))picks.push(item);
  };
  available.filter(p=>p.featured).forEach(add);
  for(const [i,patterns] of [
    [/^notebook$/i,/highlighter purple/i,/highlighters?/i,/gel pen/i],
    [/premium acrylic paint/i,/fabric paint/i,/oil pastels/i,/crayons/i],
    [/^exercise book$/i,/math set/i,/pencil case/i],
    [/4-in-1 stapler/i,/full strip stapler \w+/i,/stapler/i,/ring binder/i]
  ].entries()){
    const choices=available.filter(p=>inDepartment(p,departments[i]));
    add(firstMatch(choices,patterns)||choices[0]);
  }
  if(picks.length<4)available.forEach(add);
  if(picks.length<4)products.filter(p=>p.availability!=='Out of Stock').forEach(add);
  if(!picks.length)products.forEach(add);

  const clothing=shirts.filter(s=>s.image&&!s.outOfStock);
  const prints=(topic:string)=>groups.find(g=>g.topic===topic)?.items.filter(i=>i.image&&!i.outOfStock)||[];
  const mugs=prints('Sublimation');
  const laser=prints('Laser Engraving');
  const plaque=firstMatch(laser,[/plaque/i]);
  const shapes=plaque?.variants?.filter(v=>v.image&&!v.outOfStock)||[];
  const variant=firstMatch(shapes,[/blue flame/i,/diamond/i,/star/i]);
  const plaquePhoto=plaque&&variant&&serviceItemGallery(plaque,storeId).find(p=>p.variantId===variant.id);
  const tiles:Record<string,Photo|undefined>={};
  tiles['Custom T-Shirts']=image(firstMatch(clothing,[/cyan blue t-shirt/i,/blue t-shirt/i,/t-shirt/i]),'shirt');
  // An unprinted polo is a garment example, not a completed embroidery job.
  tiles.Embroidery=image(firstMatch(clothing,[/light pink collar/i,/polo shirt/i,/collar shirt/i]),'shirt');
  tiles['Laser Engraving']=plaquePhoto&&plaque?{id:plaque.id,src:plaquePhoto.src,name:plaquePhoto.label}:image(laser[0],'custom-item');
  tiles.Sublimation=image(firstMatch(mugs,[/colou?r inside/i,/tea cup/i,/mug/i]),'custom-item');
  const custom=[
    image(firstMatch(clothing,[/black polo/i,/green t-shirt/i,/polo shirt/i]),'shirt'),
    image(mugs.find(isStandardFlask)||firstMatch(mugs,[/bottle/i]),'custom-item'),
    image(firstMatch(mugs,[/coffee mug/i,/tea cup/i]),'custom-item')
  ];
  return {tiles,collages,picks,supplies:scene(supplies.map(item=>image(item))),custom:scene(custom)};
}
export type ShopPhotos=ReturnType<typeof shopPhotos>;

export function DepartmentCollage({department,photos,cover}:{department:string;photos?:Photo[];cover:string}){
  const [failed,setFailed]=useState('');
  if(!photos||photos.some(photo=>photo.src===failed))return <PhotoTile cover={cover} lazy={false}/>;
  return <div className="department-collage" data-department={department} aria-hidden="true">
    {photos.map(photo=><img key={photo.src} src={photo.src} alt="" loading="lazy" decoding="async"
      onError={()=>setFailed(photo.src)}/>)}
  </div>;
}

export function PhotoTile({photo,cover,lazy=true}:{photo?:Photo;cover:string;lazy?:boolean}){
  const [failed,setFailed]=useState('');
  const show=photo&&failed!==photo.src;
  return <div className={show?'catalog-tile':undefined}>
    <img width={800} height={600} loading={lazy?'lazy':'eager'} alt=""
      src={show?photo.src:cover} onError={show?()=>setFailed(photo.src):undefined}/>
  </div>;
}

export function FeaturePhotos({photos,cover}:{photos?:Photo[];cover:string}){
  const [failed,setFailed]=useState('');
  if(!photos||photos.some(p=>p.src===failed))return <img className="feature-photo" src={cover} alt="" width={2172} height={724} fetchPriority="high"/>;
  return <figure className="catalog-scene" aria-label={photos.map(p=>p.name).join(', ')}>
    {photos.map(photo=><img key={photo.src} src={photo.src} alt="" fetchPriority="high" onError={()=>setFailed(photo.src)}/>)}
    <svg viewBox="0 0 600 380" aria-hidden="true" fill="none" stroke="currentColor" strokeWidth="5" strokeLinecap="round" strokeLinejoin="round">
      <path d="M55 77 30 64m42-9L61 28M48 100l-26 1"/>
      <path d="M357 261q-15 22-42 24t-17-16c4-12 27-7 16 13-11 22-38 40-56 45m24 8-25-8 15-21"/>
      <path d="m512 37 6 17 18 6-18 5-6 18-6-18-18-5 18-6Z"/>
    </svg>
  </figure>;
}
