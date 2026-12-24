import {useEffect,useRef,useState} from 'react';
import {ArrowRight,Search,X} from 'lucide-react';
import type {Product} from './ProductPage';
import {StockLine} from './StockNotice';
import type {Project} from './Made';
import {departments,departmentSearchKey} from './shop.mjs';
import {searchCatalog,serviceTopics,searchCustomItems,type CustomHit,type SearchGroup} from './search.mjs';
import type {Shirt} from './shirtDesign';
import {serviceLabel} from './imagery';
import {ServiceLink,ShopLink,StoreLink,type ShopAction} from './StoreLink';

const businessTerms=['business','business branding','business services','branding','corporate gifts','branded gifts',
  'customer appreciation','customer gifts','client gifts','staff uniforms'];

type Props={
  products:Product[];topics:string[];projects:Project[];
  groups:SearchGroup[];shirts:Shirt[];onCustomItem:(hit:CustomHit)=>void;
  onServices:()=>void;onBusiness:()=>void;
  shop:ShopAction;explore:(name:string)=>void;onProduct:(product:Product)=>void;
  onProject:(id:string)=>void;money:(n:number)=>string;
};

export function StoreSearch({products,topics,projects,groups,shirts,onCustomItem,onServices,onBusiness,shop,explore,onProduct,onProject,money}:Props) {
  const [query,setQuery]=useState('');
  const [open,setOpen]=useState(false);
  const input=useRef<HTMLInputElement>(null);
  const form=useRef<HTMLFormElement>(null);
  const needle=query.trim();
  const ready=open&&needle.length>0;
  const services=topics.map(name=>({name,terms:serviceLabel(name)+' '+(serviceTopics.find(topic=>topic.name===name)?.terms||'')}));
  const results=searchCatalog(ready?needle:'',products,services,projects);
  const custom=searchCustomItems(ready?needle:'',groups,shirts);
  const departmentQuery=departmentSearchKey(needle);
  const matchingDepartments=departments.filter(item=>!needle||departmentQuery&&departmentSearchKey(item.name).includes(departmentQuery));
  const businessMatch=businessTerms.some(term=>term.startsWith(departmentQuery));
  const anyMatches=businessMatch||matchingDepartments.length||custom.length||Object.values(results).some(hits=>hits.length);
  const close=()=>{setOpen(false);setQuery('');input.current?.blur();};
  const selectBusiness=()=>{close();onBusiness();};
  const selectShop:ShopAction=selection=>{close();shop(selection);};
  const selectService=(topic:string)=>{close();explore(topic);};
  const selectItem=(hit:CustomHit)=>{close();onCustomItem(hit);};
  useEffect(()=>{
    if(!open)return;
    const dismiss=(event:PointerEvent)=>{if(!form.current?.contains(event.target as Node))setOpen(false);};
    document.addEventListener('pointerdown',dismiss);
    return ()=>document.removeEventListener('pointerdown',dismiss);
  },[open]);

  return <form role="search" className="store-search" ref={form}
    onSubmit={event=>{
      event.preventDefault();
      if(!needle){input.current?.focus();return;}
      const exactDepartment=matchingDepartments.find(item=>departmentSearchKey(item.name)===departmentQuery);
      const exactService=results.services.find(item=>[item.name,serviceLabel(item.name)].some(name=>name.toLowerCase()===needle.toLowerCase()));
      if(exactDepartment)selectShop({department:exactDepartment.id});
      else if(exactService)selectService(exactService.name);
      else if(businessTerms.includes(departmentQuery))selectBusiness();
      else if(!custom.length&&/^bill ?books?$/.test(departmentQuery)&&topics.includes('Business Printing'))selectService('Business Printing');
      else if(results.products.length)selectShop({query:needle});
      else if(matchingDepartments.length===1)selectShop({department:matchingDepartments[0].id});
      else if(custom.length===1)selectItem(custom[0]);
      else if(custom.length&&custom.every(hit=>hit.topic===custom[0].topic))selectService(custom[0].topic);
      else if(!custom.length&&results.services.length===1)selectService(results.services[0].name);
      else if(custom.length||results.services.length){close();onServices();}
      else if(results.projects.length){close();onProject(results.projects[0].id);}
      else selectShop({query:needle});
    }}
    onBlur={event=>{if(event.relatedTarget&&!event.currentTarget.contains(event.relatedTarget as Node))setOpen(false);}}
    onKeyDown={event=>{
      if(event.key==='Escape'&&open){event.preventDefault();input.current?.focus();setOpen(false);}
      if(!['ArrowDown','ArrowUp'].includes(event.key)||!open)return;
      const targets=[input.current,...event.currentTarget.querySelectorAll<HTMLElement>('.suggestions a,.suggestions button')];
      const index=targets.indexOf(event.target as HTMLElement);
      event.preventDefault();
      targets[(index+(event.key==='ArrowUp'?-1:1)+targets.length)%targets.length]?.focus();
    }}>
    <Search size={20} aria-hidden="true"/>
    <input type="search" placeholder="Search products, brands & services" ref={input}
      aria-label="Search products and services" aria-controls={open?'search-options':undefined} autoComplete="off"
      value={query} onFocus={()=>setOpen(true)} onClick={()=>setOpen(true)}
      onChange={event=>{setQuery(event.target.value);setOpen(true);}}/>
    {query&&<button type="button" aria-label="Clear search" onClick={()=>{setQuery('');input.current?.focus();}}><X size={17}/></button>}
    <button className="submit-search" aria-label="Search" type="submit"><ArrowRight size={18}/></button>
    {open&&<div className="suggestions" id="search-options">
      {(matchingDepartments.length>0||businessMatch)&&<><h2>Shop by department</h2>
        {matchingDepartments.map(item=><ShopLink key={item.id} shop={selectShop} selection={{department:item.id}}>{item.name}<ArrowRight size={16}/></ShopLink>)}
        {businessMatch&&<StoreLink href="/shop/business" follow={selectBusiness}>Business &amp; Branding<ArrowRight size={16}/></StoreLink>}</>}
      {ready&&results.products.length>0&&<><h2>Products</h2>
        {results.products.map(product=><button type="button" key={product.id} onClick={()=>{close();onProduct(product);}}>
          <span>{product.name}<small>{product.category}</small><StockLine stock={product.stock}/></span><strong>{money(product.price)}</strong>
        </button>)}</>}
      {custom.length>0&&<><h2>Custom items</h2>
        {custom.map(hit=>{
          const item='shirt' in hit?hit.shirt:hit.item;
          const variant=item.variants?.find(option=>option.id===hit.variantId);
          const size=variant?.size||('item' in hit&&!item.variants?.length?hit.item.size:undefined);
          return <button key={hit.topic+('shirt' in hit?'-shirt-':'-item-')+item.id} type="button" onClick={()=>selectItem(hit)}>
            <span>{item.name}<small>{[serviceLabel(hit.topic),size,variant?.color].filter(Boolean).join(' · ')}</small><StockLine stock={variant?.stock||item.stock}/></span><ArrowRight size={16}/>
          </button>;
        })}</>}
      {(ready?results.services.length>0:services.length>0)&&<><h2>Custom services</h2>
        {(ready?results.services:services.slice(0,4)).map(({name})=><ServiceLink key={name} explore={selectService} topic={name}>
          {serviceLabel(name)}<ArrowRight size={16}/>
        </ServiceLink>)}</>}
      {results.categories.length>0&&<><h2>Categories</h2>
        {results.categories.map(category=><ShopLink key={category} shop={selectShop} selection={{category}}>{category}<ArrowRight size={16}/></ShopLink>)}</>}
      {results.projects.length>0&&<><h2>Made at Deckers</h2>
        {results.projects.map(project=><button type="button" key={project.id} onClick={()=>{close();onProject(project.id);}}>
          {project.title}<ArrowRight size={16}/>
        </button>)}</>}
      {!anyMatches&&<p role="status">No matches here. Try another name or a product code.</p>}
      {ready&&results.products.length>0&&<ShopLink className="search-all" shop={selectShop} selection={{query:needle}}>
        See all products matching “{needle}”<ArrowRight size={16}/>
      </ShopLink>}
    </div>}
  </form>;
}
