export const serviceTopics = [
  {name:'Sublimation',terms:'sublimation personalized personalised printed products custom photo mugs gifts tumblers'},
  {name:'Custom Printing',terms:'custom item printing prints artwork'},
  {name:'3D Printing',terms:'3d model stl obj prototype printing'},
  {name:'Business Cards',terms:'business cards calling cards'},
  {name:'Banner Printing',terms:'banner printing event birthday promotion'},
  {name:'Custom T-Shirts',terms:'custom t shirt printing shirts tshirts t-shirts team apparel tees'},
  {name:'Large Format Printing',terms:'large format posters display oversized'},
  {name:'Stationery',terms:'letterhead envelopes forms office stationery'},
  {name:'Signs',terms:'business signs signage displays'},
  {name:'Custom Apparel',terms:'custom shirts tshirts t-shirts uniforms clothing'},
  {name:'Embroidery',terms:'embroidered logos names monograms caps polos hats uniforms stitching shirts t-shirts embroidering on my own your own customer supplied bags totes towels cloth fabric aprons'},
  {name:'Signs & Banners',terms:'signs banners window graphics large format'},
  {name:'Business Printing',terms:'business cards billbooks bill books invoices receipt books stationery'},
  {name:'Business Stationery',terms:'billbooks bill books printed carbonless carbon invoices receipt books'},
  {name:'Stickers & Labels',terms:'stickers labels packaging'},
  {name:'Personalized Gifts',terms:'custom gifts presents engraving'},
  {name:'Photo Printing',terms:'photos prints pictures'},
  {name:'Laser Engraving',terms:'laser engraving engraved personalized personalised plaques wooden coasters cutting gifts keepsakes awards stamps tags names on my own your own customer supplied items custom designs'},
  {name:'Events',terms:'birthday wedding school event decorations'}
];
export function productMatches(p,words) {
  const text=productText([p.name,p.brand,p.sku,p.description,p.category,p.size,p.color,p.searchAliases,...(p.tags||[])].join(' '));
  return words.every(word=>text.includes(productText(word)));
}
function productText(value){
  return value.toLowerCase().replace(/\bstationary\b/g,'stationery').replace(/colour/g,'color').replace(/\bgrey\b/g,'gray');
}
function customText(value){
  return productText(value).replace(/\b(?:t[ -]?shirts?|tees?)\b/g,'tshirt')
    .replace(/\b(\d+)[\s-]*(?:oz|ounces?)\b/g,'$1oz')
    .replace(/\bbill[ -]?books?\b/g,'billbook').replace(/\bmouse[ -]?pads?\b/g,'mousepad').replace(/\bmugs\b/g,'mug')
    .replace(/\bv[ -]?neck\b/g,'vneck').replace(/\bdry[ -]?fit\b/g,'dryfit');
}
const apparelSize=/^(?:[2-9]xl|x{1,5}[ls]|[sml])$/;
function garmentTerms(item){
  if(!item.config)return '';
  const cut=item.config.shirtType==='COLLARED'?'polo collared shirt':item.config.neckline==='V'?'tshirt vneck':'tshirt round neck';
  return cut+(item.config.fabric==='DRY_FIT'?' dryfit':'');
}
// Keep colour and size on the same variant when a shopper combines terms.
export function matchCustomItem(item,words) {
  const text=customText([item.name,item.description,item.itemType,garmentTerms(item),...(item.variants?.length?[]:[item.color,item.size])].join(' '));
  const terms=customText(words.join(' ')).split(/\s+/).filter(Boolean);
  // A search for M should pick size M even when the item name includes "Team".
  const sized=item.variants?.some(v=>apparelSize.test(v.size?.toLowerCase().trim()||''));
  const remaining=terms.filter(word=>sized&&apparelSize.test(word)||!text.includes(word));
  if(!remaining.length)return {};
  const variant=item.variants?.find(option=>{
    const values=customText([option.name,option.color||item.color,option.size||item.size].join(' '));
    return remaining.every(word=>sized&&apparelSize.test(word)
      ?option.size?.trim().toLowerCase()===word:values.includes(word));
  });
  return variant?{variantId:variant.id}:null;
}

export function searchCustomItems(query,groups,shirts) {
  const words=query.trim().toLowerCase().split(/\s+/).filter(Boolean);
  if(!words.length)return [];
  const results=[];
  for(const group of groups) {
    for(const item of group.items) {
      const match=matchCustomItem(item,words);
      if(match)results.push({topic:group.topic,item,...match});
      if(results.length===5)return results;
    }
  }
  for(const shirt of shirts) {
    const match=matchCustomItem(shirt,words);
    if(match)results.push({topic:'Custom T-Shirts',shirt,...match});
    if(results.length===5)break;
  }
  return results;
}
export function searchCatalog(query, products, services=serviceTopics, projects=[]){
  const words=query.trim().toLocaleLowerCase().split(/\s+/).filter(Boolean);
  if(!words.length)return {products:[],services:[],categories:[],projects:[]};
  const matches=value=>words.every(word=>String(value||'').toLocaleLowerCase().includes(word));
  const productResults=products.filter(p=>productMatches(p,words)).slice(0,8);
  const serviceResults=services.filter(s=>matches(s.name+' '+s.terms)).slice(0,6);
  const categories=[...new Set(products.map(p=>p.category).filter(Boolean))].filter(matches).slice(0,6);
  const projectResults=projects.filter(p=>matches([p.title,p.summary,p.category,p.materials,p.productionMethod,p.customization,...(p.tags||[])].join(' '))).slice(0,6);
  return {products:productResults,services:serviceResults,categories,projects:projectResults};
}
