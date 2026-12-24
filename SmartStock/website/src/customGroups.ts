import awards from './imagery/custom-awards.jpg';
import drinkware from './imagery/custom-drinkware.jpg';
import accessories from './imagery/custom-accessories.jpg';
import home from './imagery/custom-home.jpg';
import print from './imagery/custom-print.jpg';
import clothing from './imagery/custom-clothing.jpg';
import type {SearchGroup} from './search.mjs';
import type {CustomServiceItem} from './ServiceItemDetail';

const categories=[
  {id:'drinkware',label:'Drinkware',cover:drinkware,match:/\b(drinkware|drink wear|mugs?|cups?|tumblers?|flasks?|bottles?|steins?|glass(es|ware)?)\b/i},
  {id:'accessories',label:'Accessories',cover:accessories,match:/\b(accessor(y|ies)|key[ -]?(chains?|rings?|holders?|fobs?)|bags?|totes?|caps?|hats?|wallets?|lanyards?|badges?|pins?|pouch(es)?|phone[ -]?(cases?|holders?)|jewell?ery|bracelets?|pendants?|tags?|openers?)\b/i},
  {id:'awards',label:'Awards & Plaques',cover:awards,match:/\b(awards?|plaques?|troph(y|ies)|medals?)\b/i},
  {id:'home',label:'Home & Decor',cover:home,match:/\b(home|d[eé]cor|photo[ -]?slates?|puzzles?|coasters?|cushions?|pillows?|clocks?|frames?|tiles?|magnets?|ornaments?|boards?|mats?|towels?)\b/i},
  {id:'clothing',label:'Clothing',cover:clothing,match:/\b(clothing|apparel|shirts?|polos?|hoodies?|uniforms?|aprons?|jerseys?)\b/i},
  {id:'print',label:'Stationery & Signs',cover:print,match:/\b(stationery|mouse[ -]?pads?|stamps?|pens?|pencils?|notebooks?|journals?|cards?|banners?|signs?|signage|posters?|stickers?|flyers?|billbooks?|printing)\b/i}
];

export function customGroups(groups:SearchGroup[]){
  const buckets=new Map(categories.map(category=>[category,new Map<CustomServiceItem,string>()]));
  for(const {topic,items} of groups){
    for(const item of items){
      const category=categories.find(c=>c.match.test(item.itemType||''))
        ||categories.find(c=>c.match.test(item.name))
        ||categories.find(c=>c.match.test(topic));
      // Unclassified items remain accessible through search and All services.
      if(category)buckets.get(category)!.set(item,topic);
    }
  }
  return [...buckets].filter(([,topics])=>topics.size).map(([category,topics])=>{
    const items=[...topics.keys()];
    const types=[...new Set(items.map(item=>item.itemType?.trim()).filter(type=>type&&type.toLowerCase()!==category.label.toLowerCase()))];
    const highlight=category.id==='print'?/mouse[ -]?pads?|stamps?/i
      :category.id==='home'?/photo[ -]?slates?|puzzles?/i
      :category.id==='accessories'?/phone[ -]?holders?/i:null;
    if(highlight){
      const priority=(type?:string)=>highlight.test(type||'')?0:1;
      types.sort((a,b)=>priority(a)-priority(b));
    }
    const description=types.slice(0,3).join(' · ')||(items.length===1?items[0].name:items.length+' items');
    return {...category,items,topics,description};
  });
}
export type CustomGroup=ReturnType<typeof customGroups>[number];
