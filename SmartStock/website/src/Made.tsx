import React,{useState} from 'react';
import {ArrowRight,ArrowUpRight,Image as ImageIcon} from 'lucide-react';
import {relatedProjects,alternativeMethods} from './projectDiscovery.mjs';
import {projectShareLinks} from './projectShare.mjs';
import customImage from './imagery/hero-custom.jpg';
import {FeaturePhotos,type ShopPhotos} from './shopPhotos';
import {StoreLink} from './StoreLink';
import type {SearchGroup} from './search.mjs';
import type {CustomServiceItem} from './ServiceItemDetail';
import {StockLine} from './StockNotice';
import {ServiceProductImage} from './ServiceProductImage';
import {servicePriceLabel} from './servicePrice.mjs';
import {serviceLabel} from './imagery';

export type Project={id:string;title:string;summary:string;category:string;materials:string;productionMethod:string;serviceSlug?:string;customization:string;tags:string[];productIds?:number[];gallery?:{id:string;role:string;caption:string;position:number}[];startingPrice:number|null;cover:string;featured:boolean;updatedAt?:string};
type ShopProduct={id:number;name:string;price:number;image:string;availability:string;canOrder:boolean};
type Props={
  projects:Project[];storeId:number;onProject:(id:string)=>void;onCreate:(project:Project)=>void;
  onCustom:()=>void;onServices:()=>void;money:(value:number)=>string;browseOnly?:boolean;photos?:ShopPhotos;
  groups?:SearchGroup[];onItem?:(selection:{topic:string;item:CustomServiceItem})=>void;onShirt?:(id:number)=>void;
};
export function Made({projects,storeId,onProject,onCreate,onCustom,onServices,money,browseOnly=false,photos,groups=[],onItem,onShirt}:Props){
  const [category,setCategory]=useState('All');
  const categories=['All',...new Set(projects.map(p=>p.category).filter(Boolean))];
  const visible=projects.filter(p=>category==='All'||p.category===category);
  if(!projects.length){
    const shirt=onShirt&&photos?.tiles['Custom T-Shirts'];
    const examples=groups.flatMap(({topic,items})=>{
      const item=items.find(i=>i.image&&!i.outOfStock);
      return item?[{topic,item}]:[];
    }).slice(0,shirt?7:8);
    return <div className="site-width directory">
    <section className="editorial-banner">
      <FeaturePhotos photos={photos?.custom} cover={customImage}/>
      <div><h1>Made at Deckers</h1>
        <p>Start with an item from our catalogue. Choose a colour or size, then talk to your store about artwork and finishes.</p>
        <StoreLink href="/shop/services" follow={onServices} className="button-solid">Explore custom services <ArrowRight size={17}/></StoreLink>
      </div>
    </section>
    {!!examples.length&&onItem&&<section className="home-block">
      <div className="block-title"><h2>Items you can personalise</h2></div>
      <div className="product-grid custom-examples">
        {examples.map(({topic,item})=><button className="product-card" key={topic} onClick={()=>onItem({topic,item})}>
          <ServiceProductImage item={item} storeId={storeId}/>
          <span>{serviceLabel(topic)}</span>
          <strong>{item.name}</strong>
          <span className="more-link">{servicePriceLabel(item)} <ArrowRight size={16}/></span><StockLine stock={item.stock}/>
        </button>)}
        {shirt&&onShirt&&<button className="product-card" onClick={()=>onShirt(shirt.id)}>
          <div className="service-product-photo"><img src={shirt.src} loading="lazy" alt=""/></div>
          <span>T-Shirt Printing</span><strong>{shirt.name}</strong>
          <span className="more-link">Try your design <ArrowRight size={16}/></span><StockLine stock={shirt.stock}/>
        </button>}
      </div>
    </section>}
  </div>;
  }
  return <section className="made-page">
    <div className="made-intro"><h1>Made at Deckers</h1>
      <p>Browse projects from our team and pick one as a starting point for your own.</p>
      <button className="more-link" onClick={onCustom}>
        {browseOnly?'Explore custom services':'Start a custom project'} <ArrowRight size={18}/>
      </button>
    </div>
    <div className="made-filters" aria-label="Project categories">{categories.map(c=><button key={c} aria-pressed={category===c} onClick={()=>setCategory(c)}>{c}</button>)}</div><div className="made-project-grid">{visible.map((p,i)=><article className={'made-project-card'+(i===0&&category==='All'?' lead':'')} key={p.id}><button className="made-project-image" onClick={()=>onProject(p.id)} aria-label={`View ${p.title}`}>{p.cover?<img loading="lazy" src={`/shop/image?storeId=${storeId}&kind=project&projectId=${p.id}`} alt={p.title}/>:<ImageIcon size={54} strokeWidth={1}/>}</button><div className="made-project-copy"><span>{p.category}</span><h2>{p.title}</h2><p>{p.summary}</p>{p.startingPrice!=null&&<small>Starting from {money(p.startingPrice)}</small>}<div><button onClick={()=>onProject(p.id)}>View project <ArrowUpRight size={16}/></button><button onClick={()=>onCreate(p)}>{browseOnly?'Explore this idea':'Make something like this'} <ArrowRight size={16}/></button></div></div></article>)}</div>
  </section>;
}
export function ProjectPage({project,projects,products,storeId,onBack,onProject,onProduct,onCreate,money,browseOnly=false}:{project?:Project;projects:Project[];products:ShopProduct[];storeId:number;onBack:()=>void;onProject:(id:string)=>void;onProduct:(id:number)=>void;onCreate:(project:Project)=>void;money:(value:number)=>string;browseOnly?:boolean}){
  const [shareMessage,setShareMessage]=useState('');
  if(!project)return <section className="made-page made-empty"><h1>Project unavailable.</h1><button onClick={onBack}>Explore Made at Deckers <ArrowRight size={17}/></button></section>;
  const url=`${window.location.origin}/shop/projects/${storeId}/${project.id}`;
  const qr=`/shop/project-qr?storeId=${storeId}&projectId=${project.id}`;
  const share=projectShareLinks(project.title,url);
  const related=relatedProjects(project,projects),alternatives=alternativeMethods(project,projects);
  const madeUsing=(project.productIds||[]).map(id=>products.find(product=>product.id===id)).filter((product):product is ShopProduct=>!!product);
  return <article className="project-page"><button className="home-inline" onClick={onBack}>← All projects</button><div className="project-hero"><div><p className="home-overline">Made at Deckers / {project.category}</p><h1>{project.title}</h1><p>{project.summary}</p>{project.startingPrice!=null&&<strong>Starting from {money(project.startingPrice)}</strong>}<button className="campaign-primary" onClick={()=>onCreate(project)}>{browseOnly?'Explore this idea':'Make something like this'} <ArrowUpRight size={18}/></button></div>{project.cover?<img src={`/shop/image?storeId=${storeId}&kind=project&projectId=${project.id}`} alt={project.title}/>:<div className="project-placeholder"><ImageIcon size={64} strokeWidth={1}/></div>}</div><div className="project-facts">{[['Materials',project.materials],['How we made it',project.productionMethod],['Make it yours',project.customization]].filter(([,v])=>v).map(([k,v])=><div key={k}><span>{k}</span><p>{v}</p></div>)}</div>{project.tags.length>0&&<div className="project-tags">{project.tags.map(tag=><span key={tag}>{tag}</span>)}</div>}{project.gallery&&project.gallery.length>0&&<section className="project-gallery" aria-label="Project photos"><p className="home-overline">A closer look</p><h2>From Idea to Reality</h2><div>{project.gallery.map(media=><figure key={media.id}><img loading="lazy" src={`/shop/image?storeId=${storeId}&kind=project-media&projectId=${project.id}&mediaId=${media.id}`} alt={media.caption||`${project.title} ${media.role.toLowerCase()} photo`}/><figcaption><span>{media.role.toLowerCase()}</span>{media.caption&&<p>{media.caption}</p>}</figcaption></figure>)}</div></section>}{madeUsing.length>0&&<section className="project-made-using" aria-labelledby="made-using-heading"><p className="home-overline">From our store</p><h2 id="made-using-heading">Made Using</h2><div>{madeUsing.map(product=><button key={product.id} onClick={()=>onProduct(product.id)}>{product.image?<img loading="lazy" src={`/shop/image?storeId=${storeId}&id=${product.id}`} alt=""/>:<span className="made-using-placeholder"><ImageIcon size={30}/></span>}<span><strong>{product.name}</strong><small>{money(product.price)} / {product.availability}</small></span><ArrowUpRight size={18}/></button>)}</div></section>}<section className="project-share"><div><p className="home-overline">Pass the idea on</p><h2>Share this project.</h2><p>Send someone directly to this project, or place its code beside a physical sample.</p><div className="project-share-actions"><button className="home-inline" onClick={async()=>{try{await navigator.clipboard.writeText(url);setShareMessage('Project link copied.');}catch{setShareMessage('Copy the project URL from your browser address bar.');}}}>Copy project link <ArrowRight size={17}/></button><button className="home-inline" onClick={async()=>{if(!navigator.share)return;try{await navigator.share({title:project.title,text:`See ${project.title} at Deckers. Make it yours.`,url});}catch{}}} hidden={typeof navigator.share!=='function'}>Share <ArrowUpRight size={17}/></button><a href={share.whatsapp} target="_blank" rel="noopener noreferrer">WhatsApp <ArrowUpRight size={17}/></a><a href={share.facebook} target="_blank" rel="noopener noreferrer">Facebook <ArrowUpRight size={17}/></a></div>{shareMessage&&<span role="status">{shareMessage}</span>}</div><div className="project-qr"><img src={qr} alt={`QR code opening ${project.title} at Deckers`}/><a href={qr} download={`deckers-project-${project.id}.svg`}>Download QR code</a></div></section>{related.length>0&&<section className="project-discovery" aria-labelledby="related-heading"><p className="home-overline">Keep exploring</p><h2 id="related-heading">You Might Also Like</h2><div className="discovery-grid">{related.map(item=><article className="discovery-card" key={item.id}><button className="discovery-image" onClick={()=>onProject(item.id)} aria-label={`View ${item.title}`}><img loading="lazy" src={`/shop/image?storeId=${storeId}&kind=project&projectId=${item.id}`} alt={item.title}/></button><div><span>{item.category}</span><h3>{item.title}</h3><p>{item.summary}</p><button onClick={()=>onProject(item.id)}>View Project <ArrowUpRight size={16}/></button><button onClick={()=>onCreate(item)}>{browseOnly?'Explore this idea':'Make Something Like This'} <ArrowRight size={16}/></button></div></article>)}</div></section>}{alternatives.length>0&&<section className="project-discovery" aria-labelledby="alternatives-heading"><p className="home-overline">Explore another method</p><h2 id="alternatives-heading">Other Ways We Can Make It</h2><div className="discovery-grid">{alternatives.map(item=><article className="discovery-card" key={item.id}><button className="discovery-image" onClick={()=>onProject(item.id)} aria-label={`View ${item.title}`}><img loading="lazy" src={`/shop/image?storeId=${storeId}&kind=project&projectId=${item.id}`} alt={item.title}/></button><div><span>{item.productionMethod}</span><h3>{item.title}</h3><p>{item.summary}</p><button onClick={()=>onProject(item.id)}>View Project <ArrowUpRight size={16}/></button></div></article>)}</div></section>}</article>;
}
