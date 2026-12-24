import {useEffect,useMemo,useState,type ReactNode} from 'react';
import {ArrowRight,ChevronDown,Search,SlidersHorizontal,X} from 'lucide-react';
import type {Product} from './ProductPage';
import {ShopLink,StoreLink,type ShopAction} from './StoreLink';
import {departments,departmentFor,filterProducts,inDepartment,type ShopSelection} from './shop.mjs';
import {brandKey,catalogueBrands} from './BrandsMenu';

type Props={
  products:Product[];picks?:Product[];selection:ShopSelection;onShop:ShopAction;onFilter:ShopAction;
  card:(product:Product)=>ReactNode;loading:boolean;store?:string;
  onServices:()=>void;onStores:()=>void;
};

const pageSize=24;
export function Shop({products,picks,selection,onShop,onFilter,card,loading,store,onServices,onStores}:Props){
  const {category='',brand='',sort='featured',query='',tags=[]}=selection;
  const department=departmentFor(selection.department);
  const [limit,setLimit]=useState(pageSize);
  const [expanded,setExpanded]=useState(false);
  useEffect(()=>setLimit(pageSize),[selection]);
  const choices=useMemo(()=>{
    const scope=department?products.filter(item=>inDepartment(item,department)):products;
    return {
      categories:[...new Set(scope.map(p=>p.category).filter(Boolean))].sort((a,b)=>a.localeCompare(b)),
      brands:catalogueBrands(scope),
      tags:[...new Set(scope.flatMap(p=>p.tags||[]))].sort((a,b)=>a.localeCompare(b))
    };
  },[products,department]);
  const visible=useMemo(()=>filterProducts(products,selection,picks),[products,selection,picks]);
  const selectedBrand=choices.brands.find(name=>brandKey(name)===brandKey(brand))||brand;
  const update=(changes:ShopSelection)=>onFilter({...selection,...changes});
  const toggleTag=(tag:string)=>update({tags:tags.includes(tag)?tags.filter(t=>t!==tag):[...tags,tag]});
  const filterCount=Number(!!category)+Number(!!brand)+Number(!!query)+tags.length;
  const hasFilters=filterCount>0;
  const clear=()=>onFilter({department:department?.id});
  return <section className="site-width store-catalog">
    <div className="catalog-title">
      <h1>{department?.name||selectedBrand||category||'Shop all products'}</h1>
      <StoreLink className="more-link" href="/shop/services" follow={onServices}>Looking for custom items? <ArrowRight size={16}/></StoreLink>
    </div>
    <nav className="department-tabs" aria-label="Departments">
      <ShopLink shop={onShop} aria-current={!department&&!brand?'page':undefined}>All products</ShopLink>
      {departments.map(item=><ShopLink key={item.id} shop={onShop} selection={{department:item.id}}
        aria-current={department?.id===item.id?'page':undefined}>{item.name}</ShopLink>)}
    </nav>
    <div className="catalog-tools">
      <button className="filter-toggle" aria-expanded={expanded} aria-controls="catalog-filters" onClick={()=>setExpanded(value=>!value)}>
        <SlidersHorizontal size={17}/> Filters{hasFilters?' ('+filterCount+')':''}<ChevronDown size={16}/>
      </button>
      <div id="catalog-filters" className={expanded?'expanded':''}>
        <label className="query-field"><Search size={19}/>
          <input type="search" value={query} placeholder={'Search '+(department?.name.toLowerCase()||'products')} aria-label="Search products"
            onChange={event=>update({query:event.target.value})}/>
          {query&&<button onClick={()=>update({query:''})} aria-label="Clear product search"><X size={17}/></button>}
        </label>
        <select aria-label="Department" className="choose-department" value={department?.id||''}
          onChange={event=>onShop({department:event.target.value})}>
          <option value="">All departments</option>
          {departments.map(item=><option key={item.id} value={item.id}>{item.name}</option>)}
        </select>
        {(choices.categories.length>0||category)&&<select aria-label="Category" value={category} onChange={e=>update({category:e.target.value})}>
          <option value="">All categories</option>
          {[...new Set([...choices.categories,category])].filter(Boolean).map(value=><option key={value}>{value}</option>)}
        </select>}
        {(choices.brands.length>0||brand)&&<select aria-label="Brand" value={selectedBrand} onChange={e=>update({brand:e.target.value})}>
          <option value="">All brands</option>
          {[...new Set([...choices.brands,selectedBrand])].filter(Boolean).map(value=><option key={value}>{value}</option>)}
        </select>}
        {choices.tags.length>0&&<details className="tag-filters">
          <summary><SlidersHorizontal size={16}/>Product tags {tags.length>0&&'('+tags.length+')'}<ChevronDown size={15}/></summary>
          <div role="group" aria-label="Product tags">{choices.tags.map(tag=>
            <button key={tag} aria-pressed={tags.includes(tag)} onClick={()=>toggleTag(tag)}>{tag}</button>)}
          </div>
        </details>}
      </div>
      <select aria-label="Sort products" value={sort} onChange={e=>update({sort:e.target.value})}>
        <option value="featured">Featured first</option><option value="name">Name, A–Z</option>
        <option value="price-low">Price, low to high</option><option value="price-high">Price, high to low</option>
      </select>
    </div>
    <div className="catalog-status">
      <span role="status">{loading?'Loading products…':`${visible.length.toLocaleString()} ${visible.length===1?'product':'products'}`}{store&&' · '+store}</span>
      {query&&<button className="filter-summary" onClick={()=>update({query:''})}>“{query}” <X size={14}/></button>}
      {brand&&<button className="filter-summary" onClick={()=>update({brand:''})}>{brand} <X size={14}/></button>}
      {category&&<button className="filter-summary" onClick={()=>update({category:''})}>{category} <X size={14}/></button>}
      {tags.map(tag=><button key={tag} onClick={()=>toggleTag(tag)}>{tag} <X size={14}/></button>)}
      {hasFilters&&<button className="clear-filters" onClick={clear}>Clear filters</button>}
    </div>
    <div className="product-grid">{visible.slice(0,limit).map(card)}</div>
    {visible.length>limit&&<button className="button-outline load-more" onClick={()=>setLimit(limit+pageSize)}>
      Show more products <ChevronDown size={17}/></button>}
    {!loading&&!products.length&&store?<div className="empty">
      <h2>{store==='All stores'?'The catalogue is temporarily unavailable':store+' has no products listed online yet'}</h2>
      <p>{store==='All stores'?'Contact either store to check what’s available.':'Choose another store to browse its catalogue, or ask the team at '+store+' about availability.'}</p>
      <button className="button-solid" onClick={onStores}>Choose another store <ArrowRight size={17}/></button>
    </div>:!loading&&!visible.length&&<div className="empty">
      <Search size={28}/><h2>{hasFilters?'No matching products':'No products listed here yet'}</h2>
      <p>{hasFilters?'Try another search or clear the filters.':'Check another department or ask your store about availability.'}</p>
      {hasFilters?<button className="button-solid" onClick={clear}>Reset search and filters</button>
        :department?<ShopLink shop={onShop} className="button-solid">Shop all products <ArrowRight size={17}/></ShopLink>
        :<button className="button-solid" onClick={onStores}>Find a store <ArrowRight size={17}/></button>}
    </div>}
  </section>;
}
