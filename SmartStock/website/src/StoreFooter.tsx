import type {ReactNode} from 'react';
import {MapPin,ArrowRight} from 'lucide-react';
import {departments} from './shop.mjs';
import {featuredServices} from './imagery';
import {StoreLink,ShopLink,ServiceLink,type ShopAction} from './StoreLink';
import type {Route} from './routes.mjs';

type Props={
  name:string;logo:ReactNode;contact:(string|undefined)[];motto:(string|undefined)[];topics:string[];
  shop:ShopAction;navigate:(to:Route)=>void;explore:(topic:string)=>void;
  browseOnly:boolean;accounts:boolean;openAccount:()=>void;freshness?:ReactNode;
};

export function StoreFooter({name,logo,contact,motto,topics,shop,navigate,explore,browseOnly,accounts,openAccount,freshness}:Props) {
  return <footer className="store-footer">
    <div className="site-width">
      <div className="footer-columns">
        <section className="footer-about">
          <StoreLink className="shop-logo" href="/shop/" follow={()=>navigate('home')}>{logo}</StoreLink>
          {motto.some(Boolean)&&<p>{motto.filter(Boolean).join(' ')}</p>}
          {[...new Set(contact.filter(Boolean))].map(line=><span key={line}>{line}</span>)}
          <StoreLink className="more-link" href="/shop/#stores" follow={()=>navigate('stores')}><MapPin size={16}/> Find a store</StoreLink>
        </section>
        <nav aria-label="Shop supplies">
          <h2>Shop supplies</h2>
          {departments.map(item=><ShopLink key={item.id} shop={shop} selection={{department:item.id}}>{item.name}</ShopLink>)}
          <ShopLink shop={shop}>All products <ArrowRight size={15}/></ShopLink>
        </nav>
        <nav aria-label="Deckers services">
          <h2>Custom services</h2>
          {featuredServices.filter(item=>topics.includes(item.topic)).map(item=><ServiceLink key={item.topic} explore={explore} topic={item.topic}>{item.label}</ServiceLink>)}
          <StoreLink href="/shop/services" follow={()=>navigate('services')}>All services <ArrowRight size={15}/></StoreLink>
        </nav>
        <nav aria-label="Company and support">
          <h2>At Deckers</h2>
          <StoreLink href="/shop/about" follow={()=>navigate('about')}>About us</StoreLink>
          <StoreLink href="/shop/#made" follow={()=>navigate('made')}>Made at Deckers</StoreLink>
          <StoreLink href="/shop/business" follow={()=>navigate('business')}>Business &amp; Branding</StoreLink>
          {accounts&&<button onClick={openAccount}>Your account</button>}
          {!browseOnly&&<StoreLink href="/shop/#help" follow={()=>navigate('help')}>Shopping &amp; pickup help</StoreLink>}
        </nav>
      </div>
      <div className="footer-base"><span>© {new Date().getFullYear()} {name}</span>{freshness}<span>Powered by SmartStock</span></div>
    </div>
  </footer>;
}
