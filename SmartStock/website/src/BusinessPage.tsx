import {StockLine} from './StockNotice';
import {useMemo,useState,type ReactNode} from 'react';
import {ArrowDown,ArrowRight,ArrowUpRight,ChevronDown,ChevronUp,Gift,Printer,Shirt as ShirtIcon,Store} from 'lucide-react';
import {PrintArtwork,ProjectStrip,QuoteLink,type DiscoveryProps} from './DiscoverPages';
import {serviceLabel} from './imagery';
import {ServiceLink,ShopLink} from './StoreLink';
import {ServiceProductImage} from './ServiceProductImage';
import {ShirtCatalogPreview} from './ShirtCatalogPreview';
import {servicePriceLabel} from './servicePrice.mjs';
import {businessItems,businessServices,isStandardFlask,officePicks,staffShirt,type BusinessItem,type PrintLink} from './business';
import type {Product} from './ProductPage';
import type {SearchGroup} from './search.mjs';
import type {Shirt} from './shirtDesign';
import banner from './imagery/business.jpg';

type Props=DiscoveryProps&{
  items:SearchGroup[];print:PrintLink[];products:Product[];card:(product:Product)=>ReactNode;currency?:string;
  shirts:Shirt[];onItem:(selection:BusinessItem)=>void;onShirt:(id:number,variantId:number)=>void;
};

function ItemCard({entry,storeId,currency,onItem}:{entry:BusinessItem}&Pick<Props,'storeId'|'currency'|'onItem'>){
  const {item,topic}=entry;
  return <button className="product-card business-item" onClick={()=>onItem(entry)}>
    <div className="business-photo" aria-hidden="true"><ServiceProductImage item={item} storeId={storeId}/></div>
    <small>{serviceLabel(topic)}</small>
    <strong>{isStandardFlask(item)?'20 oz flask':item.name.replace(/^Customize /i,'Custom ')}</strong>
    <span className="more-link">{servicePriceLabel(item,currency)} <ArrowRight size={16}/></span>
    <StockLine stock={item.stock}/>
  </button>;
}

const sectionIcons=[Printer,Store,ShirtIcon,Gift];

export function BusinessPage(props:Props){
  const {groups,items,print,products,shirts,storeId,currency,onItem,onService,onShirt,card}=props;
  const [allGifts,setAllGifts]=useState(false);
  const topics=groups.map(g=>g.topic);
  const services=businessServices(topics);
  const {gifts,workplace}=useMemo(()=>businessItems(items,storeId),[items,storeId]);
  const office=useMemo(()=>officePicks(products),[products]);
  const shirt=topics.includes('Custom T-Shirts')?staffShirt(shirts):undefined;
  const variant=shirt?.variants.find(v=>!v.outOfStock);
  const work=props.projects.filter(project=>/\b(business|corporate|uniforms?|branding|logos?|signs?|banners?|stationery)\b/i.test(
    [project.title,project.category,project.productionMethod,...project.tags].join(' ')));
  const customCard=(entry:BusinessItem)=><ItemCard key={entry.topic+'-'+entry.item.id}
    entry={entry} storeId={storeId} currency={currency} onItem={onItem}/>;
  return <div className="site-width directory business-page">
    <section className="editorial-banner business-banner">
      <img className="feature-photo" src={banner} alt="" width={2172} height={724} fetchPriority="high"/>
      <div>
        <h1>Business <span>&amp; Branding</span></h1>
        <p>Print billbooks and banners, outfit your team and thank customers with gifts that carry your logo.</p>
        <div className="feature-actions">
          {!!services.length&&<a className="button-solid" href="#business-services">All services <ArrowDown size={17}/></a>}
          {gifts.length?<a className="button-outline" href="#customer-gifts">Branded gifts <ArrowDown size={17}/></a>
            :<QuoteLink {...props} topic="Business Project"/>}
        </div>
      </div>
    </section>

    {!!print.length&&<section className="home-block" aria-labelledby="business-printing">
      <div className="block-title"><h2 id="business-printing">Printing &amp; signage</h2></div>
      <div className="custom-grid print-options" data-count={print.length}>
        {print.map(link=><ServiceLink className="photo-link" topic={link.topic} key={link.art} explore={onService}>
          <PrintArtwork art={link.art}/>
          <h3>{link.label}<ArrowUpRight size={18}/></h3>
          <p>{link.detail}</p>
        </ServiceLink>)}
      </div>
    </section>}

    {!!gifts.length&&<section className="home-block" id="customer-gifts" aria-labelledby="gift-title" tabIndex={-1}>
      <div className="block-title"><h2 id="gift-title">Customer appreciation</h2>
        {gifts.length>4&&<button className="more-link" aria-controls="gift-items" aria-expanded={allGifts}
          onClick={()=>setAllGifts(value=>!value)}>{allGifts?<>Show less <ChevronUp size={16}/></>:<>More gifts <ChevronDown size={16}/></>}</button>}
      </div>
      <p className="business-intro">Add your logo or a thank-you message to something your customers will use every day.</p>
      <div className="product-grid" id="gift-items">{(allGifts?gifts:gifts.slice(0,4)).map(customCard)}</div>
    </section>}

    {(!!workplace.length||shirt&&variant)&&<section className="home-block" aria-labelledby="workplace-title">
      <div className="block-title"><h2 id="workplace-title">Staff &amp; workplace branding</h2>
        {topics.includes('Embroidery')&&<ServiceLink topic="Embroidery" explore={onService} className="more-link">Embroidery <ArrowRight size={16}/></ServiceLink>}
      </div>
      <div className="product-grid">
        {shirt&&variant&&<button className="product-card business-item" onClick={()=>onShirt(shirt.id,variant.id)}>
          <div className="business-photo" aria-hidden="true"><ShirtCatalogPreview shirt={shirt} variantId={variant.id} storeId={storeId}/></div>
          <small>Team uniforms</small><strong>{shirt.name}</strong>
          <span className="more-link">Try your logo <ArrowRight size={16}/></span>
          <StockLine stock={shirt.stock}/>
        </button>}
        {workplace.slice(0,shirt?3:4).map(customCard)}
      </div>
    </section>}

    {!!services.length&&<section className="home-block" id="business-services" aria-labelledby="business-services-title" tabIndex={-1}>
      <div className="block-title"><h2 id="business-services-title">All business services</h2></div>
      <div className="business-directory">
        {services.map(section=>{
          const Icon=sectionIcons[section.index];
          return <section key={section.name}>
            <h3><Icon size={20} aria-hidden="true"/>{section.name}</h3>
            {section.topics.map(topic=><ServiceLink key={topic} topic={topic} explore={onService}>
              {serviceLabel(topic)} <ArrowUpRight size={15}/></ServiceLink>)}
          </section>;
        })}
      </div>
    </section>}

    {!!office.length&&<section className="home-block" aria-labelledby="office-picks">
      <div className="block-title"><h2 id="office-picks">Office essentials</h2>
        <ShopLink className="more-link" shop={props.onShop} selection={{department:'office'}}>All office supplies <ArrowRight size={16}/></ShopLink>
      </div>
      <div className="product-grid">{office.map(card)}</div>
    </section>}
    <ProjectStrip {...props} projects={work}/>
    <section className="home-contact">
      <div><h2>Planning a bulk order?</h2><p>Share your logo, quantity and deadline so we can help you choose materials and finishes.</p></div>
      <QuoteLink {...props} topic="Business Project"/>
    </section>
  </div>;
}
