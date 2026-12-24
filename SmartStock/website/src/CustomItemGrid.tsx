import {ArrowRight,ArrowUpRight} from 'lucide-react';
import type {CustomGroup} from './customGroups';
import {PhotoTile} from './shopPhotos';
import {ServiceLink,StoreLink} from './StoreLink';
import shirts from './imagery/custom-shirts.jpg';

export type CustomBrowse={
  customGroups:CustomGroup[];
  onGroup:(id:string)=>void;
};

export function CustomItemGrid({customGroups=[],onGroup,onExplore,showShirts,onServices}:CustomBrowse&{
  onExplore:(topic:string)=>void;showShirts:boolean;onServices?:()=>void;
}){
  if(!showShirts&&!customGroups.length)return null;
  return <section className="home-block" aria-labelledby="custom-heading">
    <div className="block-title">
      <h2 id="custom-heading">Shop by custom item</h2>
      {onServices&&<StoreLink className="more-link" href="/shop/services" follow={onServices}>All services <ArrowRight size={18}/></StoreLink>}
    </div>
    <div className="custom-grid">
      {showShirts&&<ServiceLink className="photo-link" explore={onExplore} topic="Custom T-Shirts">
        <PhotoTile cover={shirts}/>
        <h3>T-Shirts<ArrowUpRight size={20}/></h3>
        <p>Design a shirt for your class, team or event.</p>
      </ServiceLink>}
      {customGroups.map(({id,label,cover,description})=><StoreLink className="photo-link" key={id}
        href={'/shop/#custom/'+id} follow={()=>onGroup(id)}>
        <PhotoTile cover={cover}/>
        <h3>{label}<ArrowUpRight size={20}/></h3>
        <p>{description}</p>
      </StoreLink>)}
    </div>
  </section>;
}
