import {useState,type ReactNode} from 'react';
import {ArrowRight,ArrowUpRight,ChevronLeft,ChevronRight,MapPin} from 'lucide-react';
import type {Project} from './Made';
import {serviceForTopic} from './services.mjs';
import {campaignAction,type CampaignAction} from './campaignActions.mjs';
import {departments} from './shop.mjs';
import {departmentImages} from './imagery';
import {CustomItemGrid,type CustomBrowse} from './CustomItemGrid';
import {DepartmentCollage,FeaturePhotos,type ShopPhotos} from './shopPhotos';
import {ShopLink,StoreLink,ServiceLink,type ShopAction} from './StoreLink';
import supplies from './imagery/hero.jpg';
import custom from './imagery/hero-custom.jpg';

export type Campaign={
  eyebrow:string;headline:string;description:string;steps:string;primary:string;secondary:string;topic:string;
  primaryAction?:CampaignAction;secondaryAction?:CampaignAction;visual?:'3D_PRINT'|'EDITORIAL';mediaUrl?:string;mediaAlt?:string
};

type Props=CustomBrowse&{
  onShop:ShopAction;onExplore:(name:string)=>void;onStart:(name:string)=>void;onMade:()=>void;
  onStores:()=>void;onServices:()=>void;onProject:(id:string)=>void;onCreate:(project:Project)=>void;
  storeId:number;storeName?:string;photos?:ShopPhotos;projects:Project[];products:ReactNode;hasProducts:boolean;
  browseOnly:boolean;campaign?:Campaign;availableServiceNames:string[];
};

function MainFeature({onShop,onExplore,onStart,onServices,onMade,onStores,browseOnly,campaign,availableServiceNames,photos}:Props){
  const [slide,setSlide]=useState(0);
  const campaignAvailable=campaign?.headline&&(!serviceForTopic(campaign.topic)||availableServiceNames.includes(campaign.topic));
  const slides=['supplies','custom',...(campaignAvailable?['campaign']:[])];
  const current=slides[slide]||slides[0];
  const move=(delta:number)=>setSlide((slides.indexOf(current)+delta+slides.length)%slides.length);
  const run=(action:CampaignAction,topic:string)=>{
    if(action==='START')browseOnly?onStores():onStart(topic);
    else if(action==='EXPLORE')onExplore(topic);
    else if(action==='MADE')onMade();
    else onShop();
  };
  const serviceLink=<StoreLink href="/shop/services" className="button-outline" follow={onServices}>Custom services <ArrowRight size={18}/></StoreLink>;
  const isCustom=current==='custom';
  const is3d=campaign?.topic==='3D Printing';
  return <section className={'main-feature feature-'+current} aria-roledescription="carousel" aria-label="Shop highlights">
    <div className="feature-slide" aria-live="polite" aria-atomic="true">
      {current==='campaign'&&campaign?<div className="store-feature">
        <div className="store-feature-copy">
          <p className="home-overline">{browseOnly&&is3d?'3D printing at Deckers':campaign.eyebrow}</p>
          <h1>{campaign.headline}</h1>
          <p>{browseOnly&&is3d?'Ask your store about materials and availability for your next 3D print.':campaign.description}</p>
          <div className="feature-actions">
            {(['primary','secondary'] as const).map(button=>{
              const action=campaignAction(campaign,button);
              return <button className={button==='primary'?'button-solid':'button-outline'} key={button}
                onClick={()=>run(action,campaign.topic)}>{browseOnly&&action==='START'?'Find your store':campaign[button]} <ArrowRight size={17}/></button>;
            })}
          </div>
          {campaign.steps&&!(browseOnly&&is3d)&&<small>{campaign.steps}</small>}
        </div>
        <img src={campaign.mediaUrl||(campaign.visual==='3D_PRINT'?'/shop/hero-3d.jpg':'/shop/services-editorial.jpg')} alt={campaign.mediaAlt||''}/>
      </div>:<>
        <FeaturePhotos photos={isCustom?photos?.custom:photos?.supplies} cover={isCustom?custom:supplies}/>
        <div className="feature-copy">
          {isCustom?<><h1>Make it<br/><em>personal.</em></h1>
            <p>Put your design on a shirt, a mug or a keepsake. Explore custom work at Deckers.</p>
            <div className="feature-actions">
              <StoreLink className="button-solid" href="/shop/services" follow={onServices}>Explore services <ArrowRight size={18}/></StoreLink>
              {browseOnly?<button className="button-outline" onClick={onStores}>Find a store</button>
                :<ServiceLink className="button-outline" explore={onExplore} topic="Custom Project">Get a quote</ServiceLink>}
            </div></>:<><h1>Stock up.<br/><em>Get creative.</em></h1>
            <p>Find stationery, arts &amp; crafts, school and office supplies, plus custom printing made for you.</p>
            <div className="feature-actions">
              <ShopLink className="button-solid" shop={onShop}>Shop supplies <ArrowRight size={18}/></ShopLink>
              {serviceLink}
            </div></>}
        </div>
      </>}
    </div>
    <div className="slide-controls">
      <button aria-label="Previous slide" onClick={()=>move(-1)}><ChevronLeft size={18}/></button>
      {slides.map((key,index)=><button key={key} aria-label={['School and office supplies','Custom services',campaign?.headline][index]}
        className="slide-dot" aria-current={current===key?'true':undefined} onClick={()=>setSlide(index)}/>)}
      <button aria-label="Next slide" onClick={()=>move(1)}><ChevronRight size={18}/></button>
    </div>
  </section>;
}

export function Home(props:Props) {
  const {onShop,onExplore,onStores,onServices,onMade,onCreate,onProject,availableServiceNames,products,hasProducts,projects,storeId,browseOnly}=props;
  const work=projects.filter(project=>project.cover).sort((a,b)=>Number(!!b.featured)-Number(!!a.featured)).slice(0,3);
  return <div className="store-home site-width">
    <MainFeature {...props}/>
    <section className="home-block" aria-labelledby="departments-heading">
      <div className="block-title">
        <h2 id="departments-heading">Shop by department</h2>
        <ShopLink className="more-link" shop={onShop} aria-label="View all products"><span>View all<span> products</span></span><ArrowRight size={18}/></ShopLink>
      </div>
      <div className="department-grid">
        {departments.map(item=><ShopLink className="photo-link" key={item.id} shop={onShop} selection={{department:item.id}}>
          <DepartmentCollage department={item.id} photos={props.photos?.collages[item.id]} cover={departmentImages[item.id]}/>
          <h3>{item.name}<ArrowRight size={20}/></h3>
        </ShopLink>)}
      </div>
    </section>
    <CustomItemGrid customGroups={props.customGroups} onGroup={props.onGroup} onExplore={onExplore}
      onServices={onServices} showShirts={availableServiceNames.includes('Custom T-Shirts')}/>
    {hasProducts&&<section className="home-block" aria-labelledby="products-heading">
      <div className="block-title"><h2 id="products-heading">{props.storeName==='All stores'?'Shop our picks':props.storeName?'Shop '+props.storeName+' picks':'In the shop'}</h2>
        <ShopLink className="more-link" shop={onShop}>Shop all <ArrowRight size={18}/></ShopLink></div>
      {products}
    </section>}
    {work.length>0&&<section className="home-block" aria-labelledby="work-heading">
      <div className="block-title"><h2 id="work-heading">Made at Deckers</h2>
        <StoreLink className="more-link" href="/shop/#made" follow={onMade}>All projects <ArrowRight size={18}/></StoreLink></div>
      <div className="work-grid">{work.map(project=><article key={project.id}>
        <button className="photo-link" onClick={()=>onProject(project.id)}>
          <div><img loading="lazy" src={`/shop/image?storeId=${storeId}&kind=project&projectId=${project.id}`} alt=""/></div>
          <h3>{project.title}<ArrowUpRight size={18}/></h3>
        </button>
        <button className="more-link" onClick={()=>onCreate(project)}>{browseOnly?'Explore this idea':'Make something like this'} <ArrowRight size={16}/></button>
      </article>)}</div>
    </section>}
    <aside className="home-contact">
      <div><h2>Have a project in mind?</h2>
        <p>{browseOnly?'Contact your local store to talk through materials, quantities and pricing.':'Share your artwork, quantities and deadline with the team at your store.'}</p></div>
      {browseOnly?<button className="button-solid" onClick={onStores}><MapPin size={18}/> Find your store</button>
        :<ServiceLink className="button-solid" topic="Custom Project" explore={onExplore}>Request a quote <ArrowRight size={18}/></ServiceLink>}
    </aside>
  </div>;
}
