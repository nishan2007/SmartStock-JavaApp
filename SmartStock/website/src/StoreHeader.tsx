import {useEffect,useId,useMemo,useRef,useState,type ComponentProps,type ReactNode} from 'react';
import {ArrowRight,ChevronDown,ChevronRight,LayoutGrid,MapPin,Menu,ShoppingBag,Sparkles,Store,UserRound,X} from 'lucide-react';
import {BrandsMenu,catalogueBrands} from './BrandsMenu';
import {serviceLabel} from './imagery';
import {departments,type ShopSelection} from './shop.mjs';
import {ServiceLink,ShopLink,StoreLink} from './StoreLink';
import {StoreSearch} from './StoreSearch';
import type {Route} from './routes.mjs';

type Props=Omit<ComponentProps<typeof StoreSearch>,'onBusiness'>&{
  route:Route;brandMark:ReactNode;store:string;selection:ShopSelection;loading:boolean;
  browseOnly:boolean;accounts:boolean;signedIn:boolean;count:number;previewLabel?:string;
  navigate:(route:Route)=>void;openAccount:()=>void;
};

function Flyout({label,href,follow,icon,children,current=false,open,setOpen}:{
  label:string;href:string;follow:()=>void;icon:ReactNode;children:ReactNode;current?:boolean;
  open:boolean;setOpen:(value:boolean)=>void;
}) {
  const panelId=useId();
  const hovering=useRef(false);
  const trigger=useRef<HTMLButtonElement>(null);
  return <div className="flyout"
    onBlur={e=>{if(e.relatedTarget&&!e.currentTarget.contains(e.relatedTarget as Node))setOpen(false);}}
    onPointerEnter={e=>{if(e.pointerType==='mouse'&&!open){hovering.current=true;setOpen(true);}}}
    onPointerLeave={e=>{if(e.pointerType==='mouse'&&!document.getElementById(panelId)?.contains(document.activeElement))setOpen(false);}}
    onKeyDown={e=>{if(open&&e.key==='Escape'){e.preventDefault();setOpen(false);trigger.current?.focus();}}}>
    <StoreLink aria-current={current?'page':undefined} href={href} follow={()=>{setOpen(false);follow();}}>{icon}{label}</StoreLink>
    <button ref={trigger} aria-label={label+' menu'} aria-expanded={open} aria-controls={open?panelId:undefined}
      onClick={event=>{setOpen(!open||event.detail>0&&hovering.current);hovering.current=false;}}>
      <ChevronDown size={15}/>
    </button>
    {open&&<div className="flyout-content" id={panelId} onClick={e=>{if((e.target as Element).closest('a,button'))setOpen(false);}}>{children}</div>}
  </div>;
}

export function StoreHeader({route,brandMark,store,selection,loading,browseOnly,accounts,signedIn,count,previewLabel,navigate,openAccount,...search}:Props) {
  const [menu,setMenu]=useState(false);
  const [panel,setPanel]=useState('');
  const panelProps=(name:string)=>({
    open:panel===name,
    setOpen:(value:boolean)=>setPanel(active=>value?name:active===name?'':active)
  });
  const toggle=useRef<HTMLButtonElement>(null);
  const header=useRef<HTMLElement>(null);
  const navigation=useRef<HTMLElement>(null);
  const brands=useMemo(()=>catalogueBrands(search.products),[search.products]);
  const categories=useMemo(()=>[...new Set(search.products.map(p=>p.category).filter(Boolean))].sort((a,b)=>a.localeCompare(b)),[search.products]);
  const go=(route:Route)=>{setMenu(false);navigate(route);};
  const shop=(filters?:ShopSelection)=>{setMenu(false);search.shop(filters);};
  const explore=(topic:string)=>{setMenu(false);search.explore(topic);};
  const links=<>
    <StoreLink href="/shop/#made" follow={()=>go('made')}>Made at Deckers</StoreLink>
    <StoreLink href="/shop/about" follow={()=>go('about')}>About us</StoreLink>
  </>;
  const brandMenu={brands,selected:route==='shop'?selection.brand||'':'',loading,onSelect:(brand:string)=>shop({brand})};
  const departmentsNav=departments.map(item=><ShopLink key={item.id} shop={shop} selection={{department:item.id}}
    aria-current={route==='shop'&&selection.department===item.id?'page':undefined}>{item.name}</ShopLink>);
  const businessNav=<StoreLink href="/shop/business" follow={()=>go('business')}
    aria-current={route==='business'?'page':undefined}>Business &amp; Branding</StoreLink>;
  const categoriesNav=categories.map(category=><ShopLink key={category} shop={shop} selection={{category}}>{category}</ShopLink>);
  const customNav=search.topics.map(topic=><ServiceLink key={topic} topic={topic} explore={explore}>{serviceLabel(topic)}</ServiceLink>);
  useEffect(()=>{
    if(!menu&&!panel)return;
    const outside=(e:PointerEvent)=>{
      if(!header.current?.contains(e.target as Node))setMenu(false);
      if(!navigation.current?.contains(e.target as Node))setPanel('');
    };
    const desktop=matchMedia('(min-width: 1024px)');
    const close=()=>{setMenu(false);setPanel('');};
    document.addEventListener('pointerdown',outside);
    desktop.addEventListener('change',close);
    return ()=>{document.removeEventListener('pointerdown',outside);desktop.removeEventListener('change',close);};
  },[menu,panel]);
  useEffect(()=>{setMenu(false);setPanel('');},[route,selection]);
  return <>
    <div className="utility-bar"><div className="site-width">
      <button onClick={()=>go(browseOnly?'stores':'help')}><Store size={15}/>
        {previewLabel||(browseOnly?'Browse online and contact your store to order':'Order online, collect and pay in store')}
        <ChevronRight size={14}/>
      </button>
      <div>{links}</div>
    </div></div>
    <header ref={header} className="store-header" onKeyDown={e=>{
      if(e.key==='Escape'&&!e.defaultPrevented&&menu){setMenu(false);toggle.current?.focus();}
    }} onBlur={e=>{if(!e.currentTarget.contains(e.relatedTarget as Node))setMenu(false);}}>
      <div className="header-row site-width">
        <button className="menu-toggle" ref={toggle} onClick={()=>setMenu(current=>!current)}
          onKeyDown={e=>{if(menu&&e.key==='Tab'&&!e.shiftKey){e.preventDefault();header.current?.querySelector<HTMLElement>('.nav-drawer a')?.focus();}}}
          aria-label={menu?'Close menu':'Open menu'} aria-expanded={menu}>{menu?<X/>:<Menu/>}</button>
        <StoreLink className="shop-logo" href="/shop/" follow={()=>go('home')}>{brandMark}</StoreLink>
        <div className="search-slot" onFocus={()=>setMenu(false)}><StoreSearch {...search} onBusiness={()=>go('business')}/></div>
        <div className="store-actions">
          <button className="location-link" onClick={()=>go('stores')} aria-label={'Change store, '+store}>
            <MapPin size={22}/><span><small>{store==='All stores'?'Browsing':'My store'}</small><strong>{store}</strong></span><ChevronDown size={14}/>
          </button>
          {accounts&&<button aria-label="Your account" onClick={()=>{setMenu(false);openAccount();}}>
            <UserRound size={22}/><span>{signedIn?'Account':'Sign in'}</span></button>}
          {!browseOnly&&<button className="bag-link" onClick={()=>go('bag')} aria-label={`Shopping bag, ${count} ${count===1?'item':'items'}`}>
            <ShoppingBag size={22}/><span>Bag</span>{count>0&&<b>{count}</b>}</button>}
        </div>
      </div>
      <nav className="shop-nav site-width" aria-label="Main" ref={navigation}>
        <Flyout {...panelProps('shop')} label="Shop all" href="/shop/#shop" follow={()=>shop()} icon={<LayoutGrid size={17}/>} current={route==='shop'&&!selection.department&&!selection.brand}>
          <ShopLink className="flyout-title" shop={shop}>All products <ArrowRight size={16}/></ShopLink>
          <div className="flyout-list">{categoriesNav}</div>
        </Flyout>
        {departmentsNav}
        {businessNav}
        <BrandsMenu {...brandMenu} panelState={panelProps('brands')}/>
        <Flyout {...panelProps('custom')} label="Custom services" href="/shop/services" follow={()=>go('services')} icon={<Sparkles size={18}/>} current={route==='services'||route==='create'}>
          <StoreLink className="flyout-title" href="/shop/services" follow={()=>go('services')}>All custom services <ArrowRight size={16}/></StoreLink>
          <div className="flyout-list">{customNav}</div>
        </Flyout>
        {browseOnly?<StoreLink className="nav-cta" href="/shop/#stores" follow={()=>go('stores')}>Find a store <ArrowRight size={16}/></StoreLink>
          :<ServiceLink className="nav-cta" explore={explore} topic="Custom Project">Get a quote <ArrowRight size={16}/></ServiceLink>}
      </nav>
      {menu&&<nav className="nav-drawer" aria-label="Mobile">
        <ShopLink shop={shop}>Shop all products <ArrowRight size={18}/></ShopLink>
        <div className="drawer-departments">{departmentsNav}</div>
        {businessNav}
        {!!categories.length&&<details><summary>All categories</summary>{categoriesNav}</details>}
        <BrandsMenu {...brandMenu} mobile/>
        <StoreLink href="/shop/services" follow={()=>go('services')}>Custom services <ArrowRight size={18}/></StoreLink>
        <div className="drawer-services">{customNav.slice(0,4)}</div>
        {!browseOnly&&<ServiceLink explore={explore} topic="Custom Project">Get a quote <ArrowRight size={18}/></ServiceLink>}
        {links}
        <StoreLink href="/shop/#stores" follow={()=>go('stores')}><MapPin size={18}/>{store}</StoreLink>
      </nav>}
    </header>
  </>;
}
