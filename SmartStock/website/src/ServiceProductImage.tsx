import React,{useEffect,useState} from 'react';
import {OutOfStockOverlay} from './ProductImage';
import type {CustomServiceItem} from './ServiceItemDetail';

export function ServiceProductImage({item,storeId}:{item:CustomServiceItem;storeId:number}){
  const [failed,setFailed]=useState(false);
  useEffect(()=>setFailed(false),[item.id,item.image,storeId]);
  const showPhoto=item.image&&!failed;
  if(!showPhoto&&!item.outOfStock)return null;
  return <div className="service-product-photo">
    {showPhoto&&<img loading="lazy" src={`/shop/image?storeId=${storeId}&kind=custom-item&id=${item.id}`} alt={item.name} onError={()=>setFailed(true)}/>}
    {item.outOfStock&&<OutOfStockOverlay decorative/>}
  </div>;
}
