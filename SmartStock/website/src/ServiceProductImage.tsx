import React,{useEffect,useState} from 'react';
import {OutOfStockOverlay} from './ProductImage';
import type {CustomServiceItem} from './ServiceItemDetail';
import {serviceCover,serviceItemGallery} from './serviceItemGallery.mjs';

export function ServiceProductImage({item,storeId,variantId}:{item:CustomServiceItem;storeId:number;variantId?:number}){
  const [failed,setFailed]=useState(false);
  const gallery=serviceItemGallery(item,storeId);
  const variant=item.variants?.find(v=>v.id===variantId);
  const photo=variant?gallery.find(p=>p.variantId===variantId)||gallery.find(p=>p.variantId===null):serviceCover(item,gallery);
  const soldOut=variant?.outOfStock??item.outOfStock;
  useEffect(()=>setFailed(false),[photo?.src]);
  const showPhoto=photo&&!failed;
  if(!showPhoto&&!soldOut)return null;
  // The enclosing card already names the item and reports stock separately.
  return <div className="service-product-photo" aria-hidden="true">
    {showPhoto&&<img loading="lazy" src={photo.src} alt={item.name} onError={()=>setFailed(true)}/>}
    {soldOut&&<OutOfStockOverlay decorative/>}
  </div>;
}
