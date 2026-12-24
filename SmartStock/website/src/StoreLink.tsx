import {createContext,useContext,type ComponentProps} from 'react';
import {serviceForTopic} from './services.mjs';
import {shopUrl, type ShopSelection} from './shop.mjs';

type Props=ComponentProps<'a'> & {href:string;follow:()=>void};

// Keep two branch previews independent even in tabs sharing local storage.
export const PreviewStore=createContext<number|'all'|undefined>(undefined);
export function previewUrl(href:string,storeId?:number|'all'){
  if(!storeId||!href.startsWith('/shop/')||/^\/shop\/(products|projects)\//.test(href))return href;
  const url=new URL(href,'http://127.0.0.1');
  if(storeId==='all'){
    url.searchParams.delete('storeId');url.searchParams.set('viewStore','all');
  }else{
    url.searchParams.delete('viewStore');url.searchParams.set('storeId',String(storeId));
  }
  return url.pathname+url.search+url.hash;
}

// Keep real destinations for new tabs, link sharing and keyboard users.
export function StoreLink({follow,...props}:Props) {
  const storeId=useContext(PreviewStore);
  return <a {...props} href={previewUrl(props.href,storeId)} onClick={event=>{
    if(event.metaKey||event.ctrlKey||event.shiftKey||event.altKey||event.button!==0)return;
    event.preventDefault();
    follow();
  }}/>;
}

export function serviceUrl(topic:string) {
  const service=serviceForTopic(topic);
  return service ? '/shop/services/'+service.slug : '/shop/#create/'+encodeURIComponent(topic);
}

export type ShopAction=(selection?:ShopSelection)=>void;
export function ShopLink({shop,selection,...props}:ComponentProps<'a'> & {shop:ShopAction;selection?:ShopSelection}) {
  return <StoreLink {...props} href={shopUrl(selection)} follow={()=>shop(selection)}/>;
}

export function ServiceLink({explore,topic,...props}:ComponentProps<'a'> & {explore:(topic:string)=>void;topic:string}) {
  return <StoreLink {...props} href={serviceUrl(topic)} follow={()=>explore(topic)}/>;
}
