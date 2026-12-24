import {ArrowLeft,ArrowRight,Clock,MapPin,Minus,Plus,ShoppingBag} from 'lucide-react';
import type {Product} from './ProductPage';
import {ProductImage} from './ProductImage';
import {ShopLink,type ShopAction} from './StoreLink';
import type {ShopSelection} from './shop.mjs';

export type Quote={total:number;subtotal:number;discount:number;vat:number;currency:string;capturedAt:string};
type Props={
  lines:{id:number;quantity:number}[];products:Product[];quote:Quote|null;
  store:{name:string;address:string};storeId:number;pickupHours:number;busy:boolean;
  money:(n:number,currency?:string)=>string;selection:ShopSelection;
  shop:ShopAction;onStores:()=>void;onReview:()=>void;onConfirm:()=>void;
  onChange:(id:number,quantity:number)=>void;onProduct:(product:Product)=>void;
};

export function BagPage({lines,products,quote,store,storeId,pickupHours,busy,money,selection,
  shop,onStores,onReview,onConfirm,onChange,onProduct}:Props){
  const items=lines.map(line=>({...line,product:products.find(product=>product.id===line.id)}));
  const count=items.reduce((sum,item)=>sum+item.quantity,0);
  const subtotal=items.reduce((sum,item)=>sum+(item.product?.price||0)*item.quantity,0);
  const needsReview=items.some(item=>!item.product?.canOrder);
  return <section className="section bag-page">
    <div className="bag-title">
      <h1>{quote?'Review your pickup order':'Your shopping bag'}</h1>
      {count>0&&<ShopLink className="more-link" shop={shop} selection={selection}><ArrowLeft size={16}/> Continue shopping</ShopLink>}
    </div>
    {!count?<div className="empty">
      <ShoppingBag size={34}/><h2>Your bag is empty</h2>
      <p>Browse stationery, art materials and supplies for school and work.</p>
      <ShopLink className="button-solid" shop={shop} selection={selection}>Shop supplies <ArrowRight size={17}/></ShopLink>
    </div>:<div className="checkout-grid">
      <div>
        <div className="pickup-box"><MapPin/>
          <div><strong>Pickup at {store.name}</strong>
            <p>{store.address}</p>
            <button className="text-link" disabled={busy} onClick={onStores}>Change store</button>
          </div>
        </div>
        {items.map(({id,product,quantity})=><article className="bag-line" key={id}>
          <div className="bag-image">{product&&<ProductImage product={product} storeId={storeId}/>}</div>
          <div>
            <h3>{product?<button disabled={busy} onClick={()=>onProduct(product)}>{product.name}</button>:'Product unavailable at this store'}</h3>
            <p>{product?[product.size,product.color].filter(Boolean).join(' · '):'Remove this item or choose your previous store.'}</p>
            {product&&!product.canOrder&&<p className="out-of-stock-label">Unavailable for pickup</p>}
            <div className="quantity" role="group" aria-label={product?.name||'Unavailable item'}>
              <button aria-label="Decrease quantity" disabled={busy} onClick={()=>onChange(id,quantity-1)}><Minus size={14}/></button>
              <span>{quantity}</span>
              <button aria-label="Increase quantity" disabled={busy||!product?.canOrder||quantity>=999} onClick={()=>onChange(id,quantity+1)}><Plus size={14}/></button>
            </div>
            <button className="remove" disabled={busy} onClick={()=>onChange(id,0)}>Remove</button>
          </div>
          <strong>{product?money(product.price*quantity):'Unavailable'}</strong>
        </article>)}
      </div>
      <aside className="summary">
        <h2>Order summary</h2>
        <dl>
          <div><dt>{count} {count===1?'item':'items'}</dt><dd>{money(quote?.subtotal??subtotal,quote?.currency)}</dd></div>
          {quote&&quote.discount>0&&<div><dt>Customer discount</dt><dd>−{money(quote.discount,quote.currency)}</dd></div>}
          {quote&&<div><dt>Tax</dt><dd>{money(quote.vat,quote.currency)}</dd></div>}
          <div><dt>Pickup</dt><dd>Free</dd></div>
          <div className="total"><dt>{quote?'Total at pickup':'Subtotal'}</dt><dd>{money(quote?.total??subtotal,quote?.currency)}</dd></div>
        </dl>
        {needsReview?<p role="status">Remove unavailable items before continuing.</p>:
          <p className="fine">{quote?'Pay at the store when you collect your order.':'Review taxes, discounts and rounding before confirming.'}</p>}
        <button className="primary full" disabled={busy||needsReview} onClick={quote?onConfirm:onReview}>
          {busy?'Just a moment…':quote?'Confirm pickup order':'Review your order'}<ArrowRight size={18}/>
        </button>
        <p className="fine"><Clock size={14}/> Collect within {pickupHours} hours of your ready notification.</p>
        <p className="fine">If stock changes while a store is offline, our team will contact you about any unavailable items.</p>
      </aside>
    </div>}
  </section>;
}
