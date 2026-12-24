import {StockLine} from './StockNotice';
import {useState} from 'react';
import {ArrowRight,Search,X} from 'lucide-react';
import {groupServiceItems,layoutServiceGroups} from './serviceItemGroups.mjs';
import {isPlaqueItem} from './serviceItemGallery.mjs';
import {servicePriceLabel} from './servicePrice.mjs';
import {matchCustomItem} from './search.mjs';
import {PlaqueGallery} from './PlaqueDesigner';
import {ServiceProductImage} from './ServiceProductImage';
import type {CustomServiceItem} from './ServiceItemDetail';

type Props={
  title:string;items:CustomServiceItem[];storeId:number;shared?:boolean;
  onOpen:(item:CustomServiceItem,variantId?:number)=>void;
};

export function ServiceCatalog({title,items,storeId,shared,onOpen}:Props) {
  const [query,setQuery]=useState('');
  const [typeKey,setTypeKey]=useState('');
  const types=groupServiceItems(items);
  const single=items.length===1&&!!items[0].image;
  const needle=query.trim().toLowerCase().split(/\s+/).filter(Boolean);
  const filtered=types.filter(type=>!typeKey||'type-'+type.key===typeKey).map(type=>({
    ...type,items:type.items.filter(item=>!needle.length||matchCustomItem(item,needle))
  })).filter(group=>group.items.length);
  return <section className="shirt-catalog service-catalog" aria-label={title}>
    <div className="service-catalog-bar">
      <h2>{items.length===1?(shared||items[0].stock||items[0].source?'Item details':'Available at this store'):'Choose an item'}</h2>
      {(items.length>6||query)&&<label className="query-field"><Search size={18}/>
        <input aria-label="Find a custom item" type="search" value={query} onChange={e=>setQuery(e.target.value)} placeholder="Find a custom item"/>
        {query&&<button aria-label="Clear item search" onClick={()=>setQuery('')}><X size={17}/></button>}
      </label>}
      {(types.length>2||typeKey)&&<select aria-label="Item type" value={typeKey} onChange={e=>setTypeKey(e.target.value)}>
        <option value="">All item types</option>
        {types.map(type=><option key={type.key} value={'type-'+type.key}>{type.name}</option>)}
      </select>}
    </div>
    <div className="service-type-sections">
      {layoutServiceGroups(filtered).map(type=>{
        const cards=type.items.filter(item=>!isPlaqueItem(item)||!item.variants?.length);
        const plaques=type.items.filter(item=>isPlaqueItem(item)&&item.variants?.length);
        return <section key={type.key} style={{gridColumn:'span '+type.span}} data-shared-row={type.span<12}
          data-columns={type.items.length} className="service-item-type" aria-label={title+': '+type.name}>
          {types.length>1&&(cards.length>0||plaques.length>1)&&<h3 className="service-item-type-heading">{type.name}</h3>}
          {cards.length>0&&<div className={'product-grid'+(single?' single-custom-item':'')}>
            {cards.map(item=>{
              const variantId=needle.length?matchCustomItem(item,needle)?.variantId:undefined;
              const variant=item.variants?.find(v=>v.id===variantId);
              return <article className="product-card" key={item.id}>
              <button className="service-card-open" aria-label={'View '+item.name}
                aria-description={(variant?.outOfStock??item.outOfStock)?'Out of stock':undefined} onClick={()=>onOpen(item,variantId)}>
                <ServiceProductImage item={item} storeId={storeId} variantId={variantId}/>
                {!single&&<h4>{item.name}</h4>}
              </button>
              <div className="service-product-copy">
                {single&&<h3>{item.name}</h3>}
                {(item.size||item.color)&&<p>{[item.size,item.color].filter(Boolean).join(' · ')}</p>}
                {item.description&&<p>{item.description}</p>}
                <p className="service-product-price"><strong>{servicePriceLabel(item)}</strong></p>
                {variant&&<p>{[variant.name,variant.size,variant.color].filter(Boolean).join(' · ')}</p>}
                <StockLine stock={variant?.stock||item.stock}/>
                <button className="campaign-primary" onClick={()=>onOpen(item,variantId)}>View item <ArrowRight size={16}/></button>
              </div>
            </article>;
            })}
          </div>}
          {plaques.map(item=><PlaqueGallery key={item.id} item={item} storeId={storeId} onOpen={id=>onOpen(item,id)}/>)}
        </section>;
      })}
    </div>
    {!filtered.length&&<div className="empty"><p>No items match those filters.</p>
      <button className="more-link" onClick={()=>{setQuery('');setTypeKey('');}}>Show all items <ArrowRight size={16}/></button></div>}
  </section>;
}
