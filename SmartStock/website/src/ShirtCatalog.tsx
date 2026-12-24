import {StockLine} from './StockNotice';
import {useState} from 'react';
import {ArrowRight,Search,SlidersHorizontal,X} from 'lucide-react';
import {shirtStyle,type Shirt,type ShirtVariant} from './shirtDesign';
import {stocked} from './branchStock';
import {matchCustomItem} from './search.mjs';
import {ShirtCatalogPreview} from './ShirtCatalogPreview';

type Props={
  shirts:Shirt[];storeId:number;shared?:boolean;onStores:()=>void;
}&(
  |{embroidery:true;onChoose:(shirt:ReturnType<typeof shirtForEnquiry>)=>void}
  |{embroidery?:false;onChoose:(shirt:Shirt,variant?:ShirtVariant)=>void}
);
const pageSize=12;
const sizeOrder=['xxs','xs','s','small','m','medium','l','large','xl','extra large','xxl','2xl','xxxl','3xl','4xl','5xl'];
function sizesFor(variants:ShirtVariant[]){
  const rank=(size:string)=>sizeOrder.indexOf(size.trim().toLowerCase());
  return [...new Set(variants.map(v=>v.size).filter(Boolean))]
    .sort((a,b)=>rank(a)-rank(b)||a.localeCompare(b,'en',{numeric:true}));
}

// Lead with a mix of colours and cuts. Leave the rest of the published range in catalogue order.
export function embroideryRange(shirts:Shirt[]){
  const range=shirts.filter(shirt=>shirt.variants.length);
  const available=range.filter(shirt=>!shirt.outOfStock&&shirt.variants.some(v=>!v.outOfStock));
  const colours=new Set<string>();
  const picks=new Set<Shirt>();
  const colour=(s:Shirt)=>s.variants[0].color?.trim().toLowerCase();
  for(const cut of ['COLLARED','TEE','COLLARED','TEE']){
    const choices=available.filter(s=>s.config.shirtType===cut&&!colours.has(colour(s)));
    const shirt=choices.find(s=>s.stock?.local&&stocked(s.stock.local.status))||choices[0];
    if(shirt){picks.add(shirt);colours.add(colour(shirt));}
  }
  return [...picks,...range.filter(s=>!picks.has(s))];
}

export function shirtForEnquiry(shirt:Shirt,variants=shirt.variants){
  // A style with several options is a valid enquiry. Don't silently select a size or colour.
  const common=(field:'size'|'color')=>{
    const values=new Set(variants.map(v=>v[field]));
    return values.size===1?variants[0][field]:'';
  };
  return {id:variants.length===1?variants[0].id:shirt.id,name:shirt.name,description:shirt.description,
    size:common('size'),color:common('color')};
}

export function ShirtCatalog({shirts,storeId,shared,onChoose,onStores,embroidery}:Props){
  const [filtersOpen,setFiltersOpen]=useState(false);
  const [query,setQuery]=useState('');
  const [cut,setCut]=useState('');
  const [size,setSize]=useState('');
  const [limit,setLimit]=useState(pageSize);
  const cuts=[...new Set(shirts.map(shirtStyle))];
  const sizes=sizesFor(shirts.flatMap(shirt=>shirt.variants));
  const words=query.trim().toLowerCase().split(/\s+/).filter(Boolean);
  const matches=shirts.flatMap(shirt=>{
    if(cut&&cut!==shirtStyle(shirt))return [];
    const variants=size?shirt.variants.filter(v=>v.size===size):shirt.variants;
    if(!variants.length)return [];
    const hit=matchCustomItem({...shirt,variants},words);
    if(!hit)return [];
    // A search hit identifies a preview, but more than one size or colour may match it.
    const options=embroidery&&hit.variantId!==undefined?variants.filter(v=>matchCustomItem({...shirt,variants:[v]},words)):variants;
    const variant=hit.variantId!==undefined?options.find(v=>v.id===hit.variantId)
      :size?options.find(v=>!v.outOfStock)||options[0]:undefined;
    return [{shirt,variant,options}];
  });
  const change=(set:(value:string)=>void,value:string)=>{set(value);setLimit(pageSize);};
  const reset=()=>{setQuery('');setCut('');setSize('');setLimit(pageSize);};
  const title=embroidery?'Explore our shirts':shared||shirts.some(shirt=>shirt.stock)?'Shirt styles':'Available shirts';
  return <section className="shirt-catalog shirt-browser" aria-label={title}>
    <div className="service-catalog-bar">
      <h2>{title}</h2>
      {embroidery&&<button type="button" className="shirt-filters-toggle" aria-expanded={filtersOpen}
        onClick={()=>setFiltersOpen(!filtersOpen)}><SlidersHorizontal size={16}/>Filters</button>}
      <label className="query-field"><Search size={18}/>
        <input type="search" aria-label="Find a shirt" placeholder="Style or colour" value={query}
          onChange={e=>change(setQuery,e.target.value)}/>
        {query&&<button aria-label="Clear shirt search" onClick={()=>change(setQuery,'')}><X size={17}/></button>}
      </label>
      {(cuts.length>1||cut)&&<select aria-label="Shirt cut" value={cut} onChange={e=>change(setCut,e.target.value)}>
        <option value="">All styles</option>
        {cuts.map(value=><option key={value}>{value}</option>)}
      </select>}
      {(sizes.length>1||size)&&<select aria-label="Shirt size" value={size} onChange={e=>change(setSize,e.target.value)}>
        <option value="">All sizes</option>
        {sizes.map(value=><option key={value}>{value}</option>)}
      </select>}
    </div>
    {!embroidery&&<p>Choose a shirt to try out your design. Contact your store to confirm sizes and printing.</p>}
    <div className="catalog-status">
      <span role="status">{matches.length===1?'1 shirt':matches.length+' shirts'}</span>
      {(query||size||cut)&&<button className="clear-filters" onClick={reset}>Clear filters</button>}
    </div>
    {!matches.length&&<p className="empty">No matching shirts. Try another style, colour or size.</p>}
    <div className="product-grid">{matches.slice(0,limit).map(({shirt,variant,options})=>{
      const choose=()=>embroidery?onChoose(shirtForEnquiry(shirt,options)):onChoose(shirt,variant);
      return <article key={shirt.id} className="product-card">
        <button className="product-open" aria-label={(embroidery?'Ask about embroidery on ':'Customize ')+shirt.name}
          aria-description={shirt.outOfStock||variant?.outOfStock?'Out of stock':undefined} onClick={choose}>
          <ShirtCatalogPreview shirt={shirt} variantId={variant?.id} storeId={storeId}/>
        </button>
        <h3>{shirt.name}</h3>
        <p>{shirtStyle(shirt)}{shirt.config.fabric==='DRY_FIT'?' · Dry-fit':embroidery?'':' · Normal fabric'}</p>
        {shirt.description&&<p>{shirt.description}</p>}
        <p>{variant&&(!embroidery||options.length===1)?[variant.color,variant.size].filter(Boolean).join(' · ')
          :'Sizes — '+(sizesFor(options).join(', ')||'Ask your store')}</p>
        <StockLine stock={variant?.stock||shirt.stock}/>
        <button className="more-link" onClick={choose}>{embroidery?'Ask about this shirt':'Try your design'} <ArrowRight size={16}/></button>
      </article>;
    })}</div>
    {matches.length>limit&&<button className="button-outline load-more" onClick={()=>setLimit(limit+pageSize)}>Show more shirts</button>}
    {!embroidery&&<button className="campaign-primary" onClick={onStores}>Contact your store <ArrowRight size={18}/></button>}
  </section>;
}
