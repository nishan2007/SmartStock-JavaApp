import {serviceAvailable,availableServices} from './services.mjs';

// Published items and the editorial service directory share one destination per topic.
export function serviceDirectory(catalog){
  const paused=catalog?.unavailableServices||[];
  const groups=new Map();
  function add(topic,title,items){
    if(!items?.length||!serviceAvailable(topic,paused))return;
    const group=groups.get(topic)||{topic,title,items:[]};
    const ids=new Set(group.items.map(item=>item.id));
    for(const item of items)if(!ids.has(item.id)){
      group.items.push(item);
      ids.add(item.id);
    }
    groups.set(topic,group);
  }
  add('Sublimation','Sublimation products',catalog?.sublimationProducts);
  add('Business Cards','Business Cards',catalog?.businessCardsProducts);
  add('Large Format Printing','Large Format Printing',catalog?.largeFormatPrintingProducts);
  add('Laser Engraving','Laser',catalog?.laserProducts);
  for(const category of catalog?.customItemCategories||[])add(category.name,category.name,category.items);

  const active=availableServices(paused).map(service=>service.name);
  const primary=['Custom T-Shirts','Embroidery','Laser Engraving','Sublimation'].filter(topic=>active.includes(topic));
  const topics=[...new Set([...primary,...groups.keys(),...active])];
  const directory=topics.map(topic=>({
    topic,count:(groups.get(topic)?.items.length||0)+(topic==='Custom T-Shirts'?catalog?.shirts?.length||0:0)
  }));
  return {groups:[...groups.values()],topics,directory};
}
