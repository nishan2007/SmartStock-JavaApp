import {storeLabel} from './shop.mjs';
import {serviceAvailable} from './services.mjs';
import type {Product} from './ProductPage';
import type {Shirt,ShirtVariant} from './shirtDesign';
import type {CustomServiceItem} from './ServiceItemDetail';
import type {PlaqueVariant} from './PlaqueDesigner';

export type Branch={id:number;name:string};
export type StockState='In Stock'|'Low Stock'|'Out of Stock'|'Unknown';
export type LocationStock=Branch&{status:StockState;listingId?:number;email?:string};
export type Stock={local?:LocationStock;locations:LocationStock[]};
type Source={storeId:number;id:number;variantId?:number};
export type Listing={stock?:Stock;source?:Source;photoSource?:Source;stockKey?:string};
type Custom=CustomServiceItem&{description:string;size:string;color:string};
type Group={id:string;name:string;items:Custom[]};
type Supplement={products?:Record<number,StockState>;custom?:Record<number,Record<number,StockState>>};
export type BranchCatalog={
  locationId:number;store:Branch;capturedAt:string;products:Product[];settings:{currency:string};
  browseOnly?:boolean;preview?:{sharedCustom:boolean;storeStock:boolean};servingBackup?:boolean;
  branding?:{emailLine1?:string;emailLine2?:string};unavailableServices?:string[];
  shirts?:Shirt[];customItemCategories?:Group[];sublimationProducts?:Custom[];laserProducts?:Custom[];
  businessCardsProducts?:Custom[];largeFormatPrintingProducts?:Custom[];
  stockForListings?:Record<number,Supplement>;
  sharedListings?:BranchCatalog;
};

const normal=(s?:string|null)=>(s||'').normalize('NFKC').trim().replace(/\s+/g,' ').toLowerCase();
const key=(...fields:(string|undefined)[])=>JSON.stringify(fields.map(normal));
const sizeKey=(s?:string)=>normal(s).replace(/(\d)\s+oz\b/g,'$1oz');
type Item=Listing&{id:number;name:string;size?:string;color?:string;image?:boolean|string;photoCount?:number;outOfStock?:boolean};
type Entry<T>={catalog:BranchCatalog;item:T;parent?:number};
const productKey=(p:Product)=>normal(p.sku)&&key(p.sku,p.name,sizeKey(p.size),p.color);
const customKey=(i:CustomServiceItem)=>key(i.name,sizeKey(i.size),i.color);
const shirtKey=(s:Shirt)=>key(s.name,s.config.shirtType,s.config.neckline,s.config.fabric);
const variantKey=(v:Item)=>key(v.name,sizeKey(v.size),v.color);
const known=(value?:string):StockState=>value==='In Stock'||value==='Low Stock'||value==='Out of Stock'?value:'Unknown';
export const stocked=(s:StockState)=>s==='In Stock'||s==='Low Stock';
export const soldEverywhere=(stock:Stock)=>stock.locations.length>0&&stock.locations.every(s=>s.status==='Out of Stock');
export const stockedElsewhere=(stock:Stock)=>stock.locations.filter(s=>s.id!==stock.local?.id&&stocked(s.status));
export const isTransfer=(stock?:Stock)=>!!stock?.local&&!stocked(stock.local.status)&&stockedElsewhere(stock).length>0;

// Numeric IDs only address a particular store's images, links and local orders.
// Unmatched listings use a separate display-only ID and retain their source.
const displayId=(stores:Branch[],storeId:number,id:number)=>-(id*stores.length+stores.findIndex(s=>s.id===storeId)+1);
const origin=<T extends Item>({catalog,item,parent}:Entry<T>):Source=>parent===undefined
  ?{storeId:catalog.locationId,id:item.id}:{storeId:catalog.locationId,id:parent,variantId:item.id};

// Don't join two sizes, conflicting permanent identities, or ambiguous duplicate rows.
// When older stores lack a stockKey, require a unique match on the public fields.
function groupRows<T extends Item>(entries:Entry<T>[],identity:(i:T)=>string){
  const buckets=new Map<string,Entry<T>[]>();
  for(const row of entries){
    const id=identity(row.item)||'local:'+row.catalog.locationId+':'+row.item.id;
    const bucket=buckets.get(id);
    if(bucket)bucket.push(row);else buckets.set(id,[row]);
  }
  return [...buckets.values()].flatMap(rows=>{
    const ids=new Set(rows.map(r=>r.catalog.locationId));
    const keys=new Set(rows.map(r=>r.item.stockKey).filter(Boolean));
    return ids.size===rows.length&&keys.size<=1?[rows]:rows.map(row=>[row]);
  });
}

function sourceFields<T extends Item>(entries:Entry<T>[],preferred:Entry<T>,localId:number,stores:Branch[]){
  const item=preferred.item;
  const source=preferred.catalog.locationId===localId?undefined:origin(preferred);
  const photo=item.image||item.photoCount?preferred:entries.find(e=>e.item.image||e.item.photoCount);
  return {...item,id:source?displayId(stores,source.storeId,item.id):item.id,
    ...(source?{source}:{}),
    ...(photo&&photo!==preferred?{photoSource:origin(photo),image:photo.item.image,photoCount:photo.item.photoCount}:{})};
}

export function productUrl(p:Product,storeId:number){
  return productLink(p.source||{storeId,id:p.id},p.stock&&!p.stock.local?'all':storeId);
}
export function productLink(source:Source,viewing:number|'all'){
  const view=source.storeId===viewing?'':String(viewing);
  return '/shop/products/'+source.storeId+'/'+source.id+(view?'?viewStore='+view:'');
}
export function productAt(products:Product[],localId:number,route:{storeId:number;id:number}){
  return products.find(p=>(p.source?.storeId??localId)===route.storeId&&(p.source?.id??p.id)===route.id||
    p.stock?.locations.some(branch=>branch.id===route.storeId&&branch.listingId===route.id));
}

const standardGroups=[
  ['sublimationProducts','Sublimation'],['laserProducts','Laser Engraving'],
  ['businessCardsProducts','Business Cards'],['largeFormatPrintingProducts','Large Format Printing']
] as const;

export function sharedCatalog<T extends BranchCatalog>(local:T,peers:BranchCatalog[],stores:Branch[],all=false,now=Date.now()):T{
  if(stores.length<2)return local;
  const here=local.locationId;
  const byStore=new Map<number,BranchCatalog>([[here,local]]);
  const fallback=local.browseOnly&&!local.products.length?local.sharedListings:undefined;
  for(const peer of fallback?[...peers,fallback]:peers){
    if(!byStore.has(peer.locationId)&&peer.store?.id===peer.locationId&&stores.some(s=>s.id===peer.locationId)&&
      peer.settings?.currency===local.settings.currency)byStore.set(peer.locationId,peer);
  }
  const catalogs=[...byStore.values()].sort((a,b)=>a.locationId-b.locationId);
  const fresh=new Set(catalogs.filter(c=>{
    const age=now-Date.parse(c.capturedAt);
    return !c.servingBackup&&(!!c.preview||age>=-60000&&age<15*60*1000);
  }));
  const locations=stores.map(branch=>{
    const brand=byStore.get(branch.id)?.branding;
    const email=[brand?.emailLine1,brand?.emailLine2].map(v=>v?.trim()).find(v=>v&&/^[\w.+-]+@[\w.-]+\.[a-z]+$/i.test(v));
    return {id:branch.id,name:storeLabel(branch.name),email};
  });
  function availability<T extends Item>(rows:Entry<T>[],kind:'products'|'custom'):Stock{
    const result=locations.map(branch=>{
      const cat=byStore.get(branch.id);
      const listed=rows.find(row=>row.catalog.locationId===branch.id);
      let status:StockState='Unknown';
      if(cat&&fresh.has(cat)){
        if(listed){
          const item=listed.item;
          if(kind==='products')status=known((item as Item&{availability?:string}).availability);
          else if(!cat.preview?.sharedCustom&&typeof item.outOfStock==='boolean')status=item.outOfStock?'Out of Stock':'In Stock';
        }else{
          for(const row of rows){
            const ref=origin(row),supplement=cat.stockForListings?.[ref.storeId];
            const value=kind==='products'?supplement?.products?.[ref.id]:supplement?.custom?.[ref.id]?.[ref.variantId??0];
            status=known(value);
            if(status!=='Unknown')break;
          }
        }
      }
      return {...branch,status,listingId:listed?.item.id};
    });
    return {locations:result,local:all?undefined:result.find(x=>x.id===here)};
  }
  function prefer<U extends Item>(rows:Entry<U>[]){return rows.find(r=>r.catalog.locationId===here)||rows[0];}
  const products=groupRows(catalogs.flatMap(catalog=>catalog.products.map(item=>({catalog,item}))),productKey).map(rows=>{
    const chosen=prefer(rows),item=sourceFields(rows,chosen,here,stores);
    const stock=availability(rows,'products');
    // Keep branch orderability and basket identity independent of catalogue visibility.
    // Merchandising uses a common ranking. The visible line still describes
    // the selected store, even when the other location has more stock.
    const status=stock.locations.some(b=>b.status==='In Stock')?'In Stock':
      stock.locations.some(b=>b.status==='Low Stock')?'Low Stock':'Unknown';
    const group=rows.find(row=>row.item.groupId);
    // Preserve the same department, tags and discovery order when the second
    // branch publishes its own copy with local pricing.
    const primary=rows[0].item;
    return {...item,category:primary.category,brand:primary.brand||item.brand,tags:primary.tags||item.tags,
      featured:primary.featured,stock,availability:soldEverywhere(stock)?'Out of Stock':status,
      canOrder:!!stock.local&&stocked(stock.local.status)&&!item.source&&item.canOrder,
      groupId:group?group.catalog.locationId+':'+group.item.groupId:item.groupId};
  });

  function mergeCustom<U extends Custom|Shirt>(entries:Entry<U>[],identity:(i:U)=>string):U[]{
    return groupRows(entries,identity).map(rows=>{
      const selected=prefer(rows);
      const item=sourceFields(rows,selected,here,stores);
      const tracked=rows.some(r=>typeof r.item.outOfStock==='boolean'||r.item.variants?.some(v=>typeof v.outOfStock==='boolean'));
      const stock=tracked?availability(rows,'custom'):undefined;
      const options:Entry<PlaqueVariant|ShirtVariant>[]=[];
      for(const row of rows)for(const option of row.item.variants||[]){
        options.push({item:option,catalog:row.catalog,parent:row.item.id});
      }
      const variants=groupRows(options,variantKey).map(group=>{
        const variant=sourceFields(group,prefer(group),here,stores);
        if(!tracked)return variant;
        const stock=availability(group,'custom');
        return {...variant,stock,outOfStock:soldEverywhere(stock)};
      });
      // Another branch may publish an additional variant that we also have
      // locally. Include that exact match in the style's overall availability.
      if(stock&&variants.length)for(const branch of stock.locations){
        const states=variants.map(v=>v.stock?.locations.find(b=>b.id===branch.id)?.status);
        if(states.some(status=>status&&stocked(status)))branch.status='In Stock';
        else if(branch.status==='Unknown'&&states.every(status=>status==='Out of Stock'))branch.status='Out of Stock';
      }
      const merged={...item,variants,...(stock?{stock,outOfStock:soldEverywhere(stock)}:{})} as U;
      if('config' in merged&&rows.length>1){
        const colors=Object.assign({},...rows.map(r=>(r.item as Shirt).config.colors),merged.config.colors);
        merged.config={...merged.config,colors};
      }
      return merged;
    });
  }
  const merged={...local,products};
  const permitted=(catalog:BranchCatalog,topic:string)=>!catalog.preview?.sharedCustom&&
    serviceAvailable(topic,catalog.unavailableServices||[])&&serviceAvailable(topic,local.unavailableServices||[]);
  for(const [field,topic] of standardGroups){
    merged[field]=mergeCustom(catalogs.flatMap(catalog=>permitted(catalog,topic)?
      (catalog[field]||[]).map(item=>({catalog,item})):[]),customKey);
  }
  const groups=new Map<string,{category:Group;rows:Entry<Custom>[]}>();
  for(const catalog of catalogs)for(const category of catalog.customItemCategories||[]){
    if(!permitted(catalog,category.name))continue;
    const id=normal(category.name);
    const group=groups.get(id)||{category,rows:[]};
    if(catalog===local)group.category=category;
    for(const item of category.items)group.rows.push({catalog,item});
    groups.set(id,group);
  }
  merged.customItemCategories=[...groups.values()].map(({category,rows})=>({...category,items:mergeCustom(rows,customKey)}));
  merged.shirts=mergeCustom(catalogs.flatMap(catalog=>permitted(catalog,'Custom T-Shirts')?
    (catalog.shirts||[]).map(item=>({catalog,item})):[]),shirtKey);
  return merged;
}
