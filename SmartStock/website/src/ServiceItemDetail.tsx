import {StockLine,TransferEnquiry} from './StockNotice';
import {servicePriceLabel} from './servicePrice.mjs';
import React,{useEffect,useRef,useState} from 'react';
import {X,ChevronLeft,ChevronRight,ImageOff} from 'lucide-react';
import {OutOfStockOverlay} from './ProductImage';
import {PlaqueDesigner,type PlaqueVariant} from './PlaqueDesigner';
import {templateInches} from './plaqueGeometry.mjs';
import {isPlaqueItem,serviceCover,serviceItemGallery,variantDimensions,selectVariantOption} from './serviceItemGallery.mjs';

import type {Listing} from './branchStock';
export type CustomServiceItem=Listing&{id:number;name:string;price?:number|null;priceFrom?:boolean;description?:string;size?:string;color?:string;itemType?:string;image?:boolean;photoCount?:number;designer?:string;outOfStock?:boolean;variants?:(PlaqueVariant&{photoCount?:number})[]};
export function ServiceItemDetail({item,storeId,initialVariantId,related,onRelated,onClose,onRequest,sharedAt}:{item:CustomServiceItem;storeId:number;initialVariantId?:number;related:CustomServiceItem[];onRelated:(item:CustomServiceItem,variantId:number)=>void;onClose:()=>void;onRequest:(variant?:PlaqueVariant)=>void;sharedAt?:string}){
  const dialog=useRef<HTMLDialogElement>(null),photos=serviceItemGallery(item,storeId);
  const startingVariant=initialVariantId??serviceCover(item,photos)?.variantId;
  const [selected,setSelected]=useState(startingVariant?String(startingVariant):'');
  const [index,setIndex]=useState(()=>startingVariant?photos.findIndex(p=>p.variantId===startingVariant):photos.length?0:-1);
  const [designing,setDesigning]=useState(false),[failed,setFailed]=useState(false);
  const options=variantDimensions(item.variants||[]);
  const variant=item.variants?.find(v=>String(v.id)===selected),photo=photos[index],plaque=isPlaqueItem(item);
  const outOfStock=variant?.outOfStock??item.outOfStock;
  useEffect(()=>{const node=dialog.current;node?.showModal();return()=>{node?.close();};},[]);
  useEffect(()=>{setFailed(false);},[photo?.src]);
  const choose=(value:string)=>{setSelected(value);setDesigning(false);const found=photos.findIndex(p=>value?p.variantId===Number(value):p.variantId===null);setIndex(found);};
  const show=(next:number)=>{setIndex(next);setSelected(photos[next]?.variantId?String(photos[next].variantId):'');};
  return <dialog className="service-item-dialog" data-no-photos={!photos.length&&!designing||undefined} ref={dialog} aria-label={`${item.name} details`} onCancel={onClose} onClick={e=>{if(e.target===e.currentTarget)onClose();}}><button className="service-detail-close" aria-label="Close item details" onClick={onClose}><X/></button>
    {designing&&variant?<><button className="home-inline" onClick={()=>setDesigning(false)}>← Back to item photos</button><PlaqueDesigner item={item} storeId={storeId} initialVariantId={variant.id} onClose={()=>setDesigning(false)}/></>:<>
    <div className="service-detail-heading"><p className="home-overline">{item.itemType||'Custom item'}</p><h2>{item.name}</h2><p>{item.description}</p>
      {sharedAt&&<p>Shared Deckers catalogue. Confirm availability with {sharedAt}.</p>}
    </div>
    <div className="service-detail-layout">{photos.length>0&&<div className="service-detail-gallery"><div className="service-detail-main-photo">{photo&&!failed?<img src={photo.src} alt={photo.label} onError={()=>setFailed(true)}/>:<div className="product-image-fallback"><ImageOff/><span>{variant?'No photo for this variant':'Photo unavailable'}</span></div>}{outOfStock&&<OutOfStockOverlay/>}{photos.length>1&&<><button className="gallery-previous" aria-label="Previous photo" onClick={()=>show((Math.max(0,index)-1+photos.length)%photos.length)}><ChevronLeft/></button><button className="gallery-next" aria-label="Next photo" onClick={()=>show((Math.max(-1,index)+1)%photos.length)}><ChevronRight/></button></>}</div>
    {(photos.length>1||!!variant&&photos.length===1)&&<><p className="service-photo-count" role="status">{index>=0?`${index+1} of ${photos.length} photos`:'No photo for this selection'}</p><div className="service-photo-thumbnails" aria-label="All item photos">{photos.map((p,i)=><button key={p.key} aria-label={`Show ${p.label}`} aria-pressed={i===index} onClick={()=>show(i)}><img loading="lazy" src={p.src} alt=""/></button>)}</div></>}
    </div>}
    <div className="service-detail-description">
      {variant&&<h3>{variant.name}</h3>}
      <strong>{servicePriceLabel(variant||item)}</strong>
      <StockLine stock={variant?.stock||item.stock}/>
      {(!item.variants?.length||variant)&&<TransferEnquiry key={variant?.id||item.id} item={variant?{
        ...variant,size:variant.size||item.size,color:variant.color||item.color,
        name:variant.name===item.name?item.name:item.name+' · '+variant.name
      }:item}/>}
      {!item.stock&&!photos.length&&outOfStock&&<p role="status">Out of stock</p>}
      <dl>
        {(variant?.size||item.size)&&<><dt>Size</dt><dd>{variant?.size||item.size}</dd></>}
        {(variant?.color||item.color)&&<><dt>Colour</dt><dd>{variant?.color||item.color}</dd></>}
      </dl>
      {!!item.variants?.length&&<p>{photos.length?'Choose an option below to check the photos and price.':'Choose an option below to check pricing.'}</p>}
      {plaque&&variant&&templateInches(variant)
        ?<><button className="campaign-primary" onClick={()=>setDesigning(true)}>Design this plaque</button>
          <button className="more-link plaque-enquiry" onClick={()=>onRequest(variant)}>Ask about this plaque</button></>
        :<button className="campaign-primary" onClick={()=>onRequest(variant)}>Discuss this item</button>}
    </div></div>
    {!!item.variants?.length&&<div className="service-variant-options">{photos.some(photo=>photo.variantId===null)&&<button className="home-inline" onClick={()=>choose('')}>View main item photo</button>}<div className="service-option-selectors">{options.color&&<label>Colour<select aria-label="Colour" value={variant?.color?.trim()||''} onChange={e=>{const next=selectVariantOption(item.variants||[],variant,'color',e.target.value);if(next)choose(String(next.id));}}><option value="">Choose colour</option>{options.colors.map(color=><option key={color}>{color}</option>)}</select></label>}{options.size&&<label>Size<select aria-label="Size" value={variant?.size?.trim()||''} onChange={e=>{const next=selectVariantOption(item.variants||[],variant,'size',e.target.value);if(next)choose(String(next.id));}}><option value="">Choose size</option>{options.sizes.filter(size=>!variant?.color||!options.color||item.variants?.some(v=>v.color?.trim()===variant.color?.trim()&&v.size?.trim()===size)).map(size=><option key={size}>{size}</option>)}</select></label>}{(options.named||plaque)&&<label>Choose a variant<select aria-label="Choose a variant" value={selected} onChange={e=>choose(e.target.value)}><option value="">Main item</option>{item.variants.map(v=><option key={v.id} value={v.id}>{v.name}{v.color?` · ${v.color}`:''}{v.size?` · ${v.size}`:''}</option>)}</select></label>}</div><div className="service-variant-swatches">{item.variants.map(v=>{const thumb=photos.find(p=>p.variantId===v.id);return <button key={v.id} aria-pressed={String(v.id)===selected} onClick={()=>choose(String(v.id))} aria-label={`Select ${v.name}${v.color?` ${v.color}`:''}`}>{thumb&&<img loading="lazy" src={thumb.src} alt=""/>}<span>{v.name}</span>{v.color&&<small>{v.color}</small>}<StockLine stock={v.stock}/></button>;})}</div></div>}
    {plaque&&<section className="service-related-plaques"><h3>Explore other plaques</h3><div>{related.filter(isPlaqueItem).flatMap(other=>(other.variants||[]).map(v=>{const thumb=serviceItemGallery(other,storeId).find(p=>p.variantId===v.id);return <button key={`${other.id}:${v.id}`} aria-label={`View ${v.name}`} aria-pressed={other.id===item.id&&String(v.id)===selected} onClick={()=>other.id===item.id?choose(String(v.id)):onRelated(other,v.id)}>{thumb&&<img loading="lazy" src={thumb.src} alt=""/>}<span>{v.name}</span></button>;}))}</div></section>}
    </>}
  </dialog>;
}
