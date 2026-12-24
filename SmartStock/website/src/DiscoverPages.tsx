import type {ReactNode} from 'react';
import {ArrowDown,ArrowLeft,ArrowRight,ArrowUpRight,Image as ImageIcon} from 'lucide-react';
import {CustomItemGrid,type CustomBrowse} from './CustomItemGrid';
import {serviceForTopic} from './services.mjs';
import {featuredServices,serviceLabel} from './imagery';
import {FeaturePhotos,PhotoTile,type ShopPhotos} from './shopPhotos';
import {ServiceLink,ShopLink,StoreLink,type ShopAction} from './StoreLink';
import customImage from './imagery/hero-custom.jpg';
import suppliesImage from './imagery/hero.jpg';
import printing from './imagery/printing.jpg';
import type {PrintLink} from './business';
import type {Project} from './Made';

export type ServiceGroup={topic:string;count:number};
export type DiscoveryProps={
  onService:(topic:string)=>void;onProject:(id:string)=>void;onMade:()=>void;
  onShop:ShopAction;onStores:()=>void;onServices:()=>void;
  storeId:number;projects:Project[];browseOnly:boolean;groups:ServiceGroup[];sharedCustom?:boolean;photos?:ShopPhotos;
};
export function QuoteLink({browseOnly,onService,onStores,topic='Custom Project'}:DiscoveryProps&{topic?:string}){
  return browseOnly
    ? <StoreLink className="button-solid" href="/shop/#stores" follow={onStores}>Find your store <ArrowRight size={17}/></StoreLink>
    : <ServiceLink className="button-solid" topic={topic} explore={onService}>Get a quote <ArrowRight size={17}/></ServiceLink>;
}

function ServiceList({groups,onService}:{groups:ServiceGroup[];onService:DiscoveryProps['onService']}) {
  return <div className="service-list">{groups.map(({topic,count})=>{
    const service=serviceForTopic(topic);
    return <ServiceLink key={topic} topic={topic} explore={onService}>
      <div><h3>{serviceLabel(topic)}</h3><p>{count?count+(count===1?' item':' items')+' to explore':service?.examples}</p></div>
      <ArrowUpRight size={20}/>
    </ServiceLink>;
  })}</div>;
}

export function ProjectStrip({projects,storeId,onProject,onMade}:DiscoveryProps) {
  if(!projects.length)return null;
  return <section className="home-block">
    <div className="block-title"><h2>Made at Deckers</h2><StoreLink href="/shop/#made" follow={onMade} className="more-link">
      View all projects <ArrowRight size={18}/></StoreLink></div>
    <div className="work-grid">{projects.slice(0,3).map(project=><button className="photo-link" key={project.id} onClick={()=>onProject(project.id)}>
      <div>{project.cover?<img loading="lazy" src={`/shop/image?storeId=${storeId}&kind=project&projectId=${project.id}`} alt=""/>:<ImageIcon size={38}/>}</div>
      <h3>{project.title}<ArrowUpRight size={18}/></h3>
    </button>)}</div>
  </section>;
}

export function ServicesPage(props:DiscoveryProps&CustomBrowse){
  const {groups,onService}=props;
  const showShirts=groups.some(group=>group.topic==='Custom T-Shirts');
  const techniques=featuredServices.filter(item=>item.topic!=='Custom T-Shirts'&&groups.some(group=>group.topic===item.topic));
  const other=groups.filter(group=>group.topic!=='Custom T-Shirts'&&!techniques.some(item=>item.topic===group.topic));
  const storeItems=other.filter(group=>group.count>0);
  const print=other.filter(group=>!group.count&&['Business Cards','Business Printing','Signs','Signs & Banners','Banner Printing','Large Format Printing','Stationery'].includes(group.topic));
  const more=other.filter(group=>!group.count&&!print.includes(group));
  return <div className="site-width directory">
    <section className="editorial-banner">
      <FeaturePhotos photos={props.photos?.custom} cover={customImage}/>
      <div><h1>Custom services</h1>
        <p>Choose an item or a technique. We’ll help you work out sizes, artwork and pricing.</p>
        <QuoteLink {...props}/>
      </div>
    </section>
    {techniques.length>0&&<section className="home-block" aria-labelledby="technique-heading">
      <h2 id="technique-heading">Browse by technique</h2>
      <div className="technique-links">
        {techniques.map(item=><ServiceLink key={item.topic} className="technique-link" topic={item.topic} explore={onService}>
          <img src={item.image} alt="" width={800} height={600}/>
          <div><h3>{item.label} <ArrowUpRight size={18}/></h3><p>{serviceForTopic(item.topic)?.examples}</p></div>
        </ServiceLink>)}
      </div>
    </section>}
    <CustomItemGrid customGroups={props.customGroups} onGroup={props.onGroup} onExplore={onService} showShirts={showShirts}/>
    {[{name:props.sharedCustom?'Custom items at Deckers':'Custom items at this store',items:storeItems},{name:'Business printing & signs',items:print},{name:'More custom services',items:more}].map(({name,items})=>items.length>0&&
      <section key={name} className="home-block"><h2>{name}</h2><ServiceList groups={items} onService={onService}/></section>)}
    {!groups.length&&<p className="empty" role="status">Contact your store to ask about custom projects.</p>}
    <ProjectStrip {...props}/>
  </div>;
}

export function AboutPage(props:DiscoveryProps){
  const {onShop,onServices,onStores}=props;
  return <div className="site-width directory">
    <section className="editorial-banner about-banner"><FeaturePhotos photos={props.photos?.supplies} cover={suppliesImage}/>
      <div><h1>About Deckers</h1>
        <p>Our roots are in the stationery, art materials and everyday supplies that fill classrooms and offices across Guyana.</p>
        <StoreLink href="/shop/#stores" follow={onStores} className="button-solid">Find a store <ArrowRight size={18}/></StoreLink>
      </div>
    </section>
    <div className="about-columns">
      <section><h2>School, work &amp; art</h2><p>Start with an exercise book, the right pen or a fresh set of paints. Choose a store to see its selection, prices and availability.</p>
        <ShopLink className="more-link" shop={onShop}>Shop supplies <ArrowRight size={18}/></ShopLink></section>
      <section><h2>Custom work</h2><p>Bring us your class T-shirt design, a logo for uniforms or an idea for a gift. Our team can help you choose a material and a finish.</p>
        <StoreLink href="/shop/services" follow={onServices} className="more-link">Explore services <ArrowRight size={18}/></StoreLink></section>
    </div>
    <ProjectStrip {...props}/>
  </div>;
}

export function PrintArtwork({art}:{art:PrintLink['art']}){
  return <div className="print-art" data-art={art}>
    <img src={printing} alt="" width={1448} height={1086} decoding="async"/>
  </div>;
}

export function ServiceHeading({topic,onServices,onBusiness,print,available,browseOnly,jumpToRequest,photos,children}:{
  children?:ReactNode;
  print?:PrintLink;onBusiness?:()=>void;
  topic:string;onServices:()=>void;available:boolean;browseOnly:boolean;jumpToRequest?:()=>void;photos?:ShopPhotos;
}) {
  const item=featuredServices.find(entry=>entry.topic===topic);
  const service=serviceForTopic(topic);
  return <>
    {onBusiness?<StoreLink href="/shop/business" className="more-link back" follow={onBusiness}><ArrowLeft size={16}/> Business &amp; Branding</StoreLink>
      :<StoreLink href="/shop/services" className="more-link back" follow={onServices}><ArrowLeft size={16}/> All custom services</StoreLink>}
    <div className={children?'service-heading guided-heading':'service-heading'}>
      <div><h1>{serviceLabel(topic)}</h1>
        {available&&<p>{print?.detail||item?.description||(browseOnly?service?.examples:service?.description)||'Tell us about the item, artwork, quantity and finish you have in mind.'}</p>}
        {available&&jumpToRequest&&<button className="more-link" onClick={jumpToRequest}>
          {browseOnly?'Contact your store':'Go to quote form'} <ArrowDown size={16}/>
        </button>}
      </div>
      {available&&(children||(print?<PrintArtwork art={print.art}/>:item&&<PhotoTile photo={photos?.tiles[topic]} cover={item.image} lazy={false}/>))}
    </div>
  </>;
}
