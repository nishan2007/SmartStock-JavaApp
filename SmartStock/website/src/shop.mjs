import {brandFromHash,brandShopUrl} from './routes.mjs';
import {productMatches} from './search.mjs';
const byName=new Intl.Collator('en',{numeric:true,sensitivity:'base'});

export function storeLabel(name) {
  return /^rosehall$/i.test(name.trim())?'Rose Hall':name;
}

// Only the public company mark is shared. Keep each branch's catalogue,
// address, availability and account selection with the original store.
export function shopIdentity(store,brand,stores) {
  const name=brand.name?.trim();
  const useSharedMark=store&&storeLabel(store.name)==='Rose Hall'&&(!name||name==='SmartStock');
  const logoStore=useSharedMark&&!brand.logo&&stores.find(s=>s.name.trim().toLowerCase()==='skeldon');
  return {
    companyName:useSharedMark?'Deckers':name||store?.name||'Deckers',
    logo:brand.logo&&store?'/shop/image?storeId='+store.id+'&kind=logo&v='+encodeURIComponent(brand.logo)
      :logoStore?'/shop/image?storeId='+logoStore.id+'&kind=logo':''
  };
}

// The public catalogue publishes store-specific categories, not a fixed department ID.
// A product can belong to multiple collections. All original categories remain browsable.
export const departments = [
  {id:'stationery', name:'Stationery', summary:'Pens, pencils, notebooks and paper',
    match:/\b(station[ea]ry|writing|paper|pens?|ballpoints?|pencils?|markers?|highlighters?|erasers?|sharpeners?|notebooks?|notepads?|memo pads?|journals?|diar(?:y|ies)|planners?|envelopes?|sticky notes?|refill pads?|exercise books?|correction (?:fluid|tape))\b/},
  {id:'arts-crafts', name:'Arts & Crafts', summary:'Paint, brushes, drawing and craft materials',
    match:/\b(arts?|artists?|crafts?|crafting|paints?|painting|gouache|charcoal|acrylics?|watercolou?rs?|brush(?:es)?|paintbrush(?:es)?|canvas(?:es)?|easels?|sketch(?:books?|ing| pads?)?|drawing|pastels?|crayons?|colou?r(?:ed|ing)? pencils?|colou?ring books?|card ?stock|cardboard|crinkl(?:e|ed) paper|glitter|clay|felt|beads?|ribbons?|yarn|origami|glue|scrapbook(?:ing)?|foam sheets?|washi)\b/},
  {id:'school', name:'School Supplies', summary:'School bags, exercise books and classroom essentials',
    match:/\b(schools?|classrooms?|students?|teachers?|backpacks?|book ?bags?|lunch ?(?:bags?|box(?:es)?)|exercise books?|notebooks?|copy ?books?|composition books?|filler paper|pencil (?:cases?|box(?:es)?|pouch(?:es)?)|geometry|geometric sets?|maths?|mathematic(?:s|al)|protractors?|rulers?|calculators?|erasers?|sharpeners?|crayons?|pencils?|chalk|text ?books?|work ?books?|activity books?|alphabet (?:cards?|books?)|flash ?cards?|uniforms?|common entrance|csec|cxc|ngsa|(?:past|exam|assessment) papers?)\b/},
  {id:'office', name:'Office Supplies', summary:'Files, folders, desk tools and printer supplies',
    match:/\b(office|desk(?:top)?|files?|filing|folders?|binders?|dividers?|lever arch|staplers?|staples?|paper ?clips?|binder clips?|punch(?:es)?|stamps?|toners?|cartridges?|printers?|printer (?:ink|paper)|(?:bond|copy|copier|multipurpose|carbon|foolscap|plain) paper|calculators?|envelopes?|sticky notes?|labels?|ledgers?|receipts?|invoice books?|duplicate books?|pages duplicate|whiteboards?|laminat(?:ing|ors?))\b/}
];

export function inDepartment(product, department) {
  // Exam titles such as "CSEC past paper (Office Administration)" describe
  // the subject of a book. Neither "paper" nor "office" is a supply here.
  if(/^books?$/i.test(product.category)&&/\b(csec|cxc|ngsa|common entrance|(?:past|exam|assessment) papers?)\b/i.test(product.name)){
    return department.id==='school';
  }
  return department.match.test([product.category, ...(product.tags || []), product.name]
    .join(' ').toLowerCase().replace(/[-_/\s]+/g,' '));
}

// Show one spelling in menus and filters, retaining old links and the store's data.
function categoryLabel(category) {
  return /^\s*station[ae]ry\s*$/i.test(category)?'Stationery':category;
}

export function catalogueProducts(products) {
  return products.map(product=>{
    const category=categoryLabel(product.category);
    return category===product.category?product:{...product,category};
  });
}

export function departmentFor(id) {
  return departments.find(item=>item.id===id);
}

export function departmentSearchKey(query){
  return query.toLowerCase().replace(/\bstationary\b/g,'stationery')
    .replace(/\bsupply\b/g,'supplies').replace(/\band\b|[&-]/g,' ').trim().replace(/\s+/g,' ');
}

export function shopUrl({department,brand,category,query,tags=[],sort}={}) {
  const scope=departmentFor(department);
  const base=scope ? '/shop/#shop/department/'+scope.id : brandShopUrl(brand);
  const parameters=new URLSearchParams();
  if (scope && brand) parameters.set('brand',brand);
  if (category) parameters.set('category',categoryLabel(category));
  if (query) parameters.set('q',query);
  for(const tag of tags) parameters.append('tag',tag);
  if (sort && sort!=='featured') parameters.set('sort',sort);
  return base+(parameters.size?'?'+parameters:'');
}

export function shopFromHash(hash) {
  const [path,filters]=hash.split('?',2);
  const department=departmentFor(/^#shop\/department\/([\w-]+)$/.exec(path)?.[1])?.id;
  const brand=brandFromHash(path);
  const params=new URLSearchParams(path==='#shop'||department||brand?filters:'');
  const sort=params.get('sort');
  return {
    department:department||'',brand:brand||params.get('brand')||'',
    category:categoryLabel(params.get('category')||''),query:params.get('q')||'',
    tags:[...new Set(params.getAll('tag').filter(Boolean))],
    sort:['price-low','price-high','name'].includes(sort)?sort:'featured'
  };
}

export function filterProducts(products, {department,brand,category,query='',tags=[],sort},picks=[]) {
  const scope=departmentFor(department);
  const words=query.trim().toLowerCase().split(/\s+/).filter(Boolean);
  const brandName=brand?.trim().toLowerCase();
  const priority=new Map(picks.map((p,i)=>[p.id,i]));
  return products.filter(product=>
    (!scope||inDepartment(product,scope)) &&
    (!brandName||product.brand?.trim().toLowerCase()===brandName) &&
    (!category||categoryLabel(product.category)===categoryLabel(category)) &&
    (!tags.length||tags.some(tag=>product.tags?.includes(tag))) &&
    (!words.length||productMatches(product,words))
  ).sort((a,b)=>{
    if(sort==='price-low')return a.price-b.price;
    if(sort==='price-high')return b.price-a.price;
    if(sort!=='name'){
      const stock=Number(a.availability==='Out of Stock')-Number(b.availability==='Out of Stock');
      if(stock)return stock;
      if(!!a.featured!==!!b.featured)return a.featured?-1:1;
      const rank=(priority.get(a.id)??picks.length)-(priority.get(b.id)??picks.length);
      if(rank)return rank;
    }
    return byName.compare(a.name,b.name);
  });
}
