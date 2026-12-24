import React,{useEffect,useState} from 'react';
import {ImageOff} from 'lucide-react';
import {StockLine} from './StockNotice';
import type {Product} from './ProductPage';

export function isOutOfStock(product:Product){
  return product.availability==='Out of Stock';
}

export function ProductAvailability({product}:{product:Product}){
  if(product.stock)return <StockLine stock={product.stock}/>;
  return isOutOfStock(product)
    ? <span className="out-of-stock-label">Out of stock</span>
    : product.availability;
}

export function OutOfStockOverlay({decorative=false}:{decorative?:boolean}){
  return <span className="out-of-stock-watermark" aria-hidden={decorative||undefined}>Out of stock</span>;
}

export function ProductImage({product,storeId,large=false,showStockWatermark=false}:{product:Product;storeId:number;large?:boolean;showStockWatermark?:boolean}){
  const [failed,setFailed]=useState(false);
  useEffect(()=>setFailed(false),[product.id,product.image,storeId]);
  const source=product.photoSource||product.source||{storeId,id:product.id};
  const image=!product.image||failed ? <span className="product-image-fallback" aria-label="Product photo unavailable"><ImageOff aria-hidden="true"/><span>Photo coming soon</span></span>
    : <img loading={large?'eager':'lazy'} src={`/shop/image?storeId=${source.storeId}&id=${source.id}`} alt={product.name} onError={()=>setFailed(true)}/>;
  return <>{image}{showStockWatermark&&isOutOfStock(product)&&<OutOfStockOverlay decorative/>}</>;
}
