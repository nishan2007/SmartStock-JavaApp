import {sharedCatalog,productAt,productLink,productUrl,type BranchCatalog} from './branchStock';
import {StockLine,TransferEnquiry} from './StockNotice';
import {CustomerAccount,type CustomerProfile,type Rewards} from './CustomerAccount';
import {ServiceCatalog} from './ServiceCatalog';
import React,{useEffect,useRef,useState,useMemo} from 'react';
import {createRoot} from 'react-dom/client';
import {ArrowRight,ArrowUpRight,ShoppingBag,MapPin,Plus,X,Check,ChevronRight,Store,Package,ShieldCheck,Clock,LogOut,Heart} from 'lucide-react';
import {loadCart,changeQuantity} from './cart.mjs';
import {routeFromLocation,projectFromPath,productFromPath,serviceFromPath,topicFromHash,projectFromHash,createProjectFromHash,type Route} from './routes.mjs';
import {Home,type Campaign} from './Home';
import {Made,ProjectPage,type Project} from './Made';
import {ShirtDesigner,type ShirtSubmission} from './ShirtDesigner';
import {ShirtCatalog,embroideryRange} from './ShirtCatalog';
import type {Shirt,ShirtEstimate} from './shirtDesign';
import {CustomQuote,type QuoteTemplate} from './CustomQuote';
import {ProductPage,type Product} from './ProductPage';
import {isOutOfStock,ProductAvailability,ProductImage} from './ProductImage';
import {ServiceItemDetail,type CustomServiceItem} from './ServiceItemDetail';
import {ServicesPage,AboutPage,ServiceHeading} from './DiscoverPages';
import {ServiceOptions} from './ServiceGuide';
import {PricingContact} from './PricingContact';
import {guideFor,type ProjectKind} from './serviceGuides';
import {BusinessPage} from './BusinessPage';
import {printLinks} from './business';
import {serviceForTopic,serviceAvailable} from './services.mjs';
import {StoreHeader} from './StoreHeader';
import {StoreLink,serviceUrl,PreviewStore,previewUrl} from './StoreLink';
import {StoreFooter} from './StoreFooter';
import {Shop} from './CatalogPage';
import {BagPage,type Quote} from './BagPage';
import {shopFromHash,shopUrl,departmentFor,catalogueProducts,storeLabel,shopIdentity,type ShopSelection} from './shop.mjs';
import {customGroups} from './customGroups';
import {serviceDirectory} from './serviceDirectory.mjs';
import {shopPhotos} from './shopPhotos';
import {serviceLabel} from './imagery';
import {projectsForProduct} from './projectDiscovery.mjs';
import {publishedVariants,variantLabel} from './productVariants.mjs';
import {reorderBag} from './reorder.mjs';
import {DesignApprovals,type DesignProof,type DesignEvent} from './DesignApprovals';
import './styles.css';
import './storefront.css';
import './branchStock.css';
import './serviceGuide.css';

type StoreInfo={id:number;name:string;address:string;timezone:string;capturedAt?:string};
type Branding={name?:string;mottoLine1?:string;mottoLine2?:string;logo?:string;phoneLine1?:string;phoneLine2?:string;emailLine1?:string;emailLine2?:string;addressLine1?:string;addressLine2?:string};
type ServiceProduct=CustomServiceItem&{description:string;size:string;color:string};
type Catalog=BranchCatalog&{preview?:{storeStock:boolean;sharedCustom:boolean};customItemCategories?:{id:string;name:string;items:ServiceProduct[]}[];sublimationProducts?:ServiceProduct[];businessCardsProducts?:ServiceProduct[];largeFormatPrintingProducts?:ServiceProduct[];laserProducts?:ServiceProduct[];shirts?:Shirt[];branding?:Branding;campaign?:Campaign;locationId:number;capturedAt:string;servingBackup?:boolean;browseOnly?:boolean;accountsEnabled?:boolean;uploadsEnabled?:boolean;products:Product[];projects?:Project[];unavailableServices?:string[];store:StoreInfo;settings:{currency:string;welcome:string;pickup_hours:number}};
type Order={order_id:string;status:string;total:number;created_at:string;expires_at?:string;receipt_number?:string;location_id:number;quote:{currency:string;lines:{id:number;name:string;quantity:number;price:number}[]}};
type AccountStore={locationId:number;name:string;currency:string;capturedAt:string;balance?:number;needsAttention?:boolean;beforeReceipt?:number};
type Receipt={id:number;number:string;date:string;total:number;status:string;method:string;locationId?:number;storeName?:string;currency?:string;capturedAt?:string;subtotal?:number;discount?:number;vat?:number;paid?:number;returned?:number;saleStatus?:string;lines?:{name:string;quantity:number;price:number;discount:number}[]};
type QuoteRequest={requestId:string;locationId:number;topic:string;status:string;quantity:number;createdAt:string;orderNumber?:string};
type Account={customer:CustomerProfile;rewards?:Rewards;unavailableStores?:number[];capturedAt:string;orders:Order[];quoteRequests?:QuoteRequest[];designApprovals?:DesignProof[];designApprovalHistory?:DesignEvent[];stores?:AccountStore[];receipts:Receipt[];favorites?:{id:number}[]};
let csrf='';
async function api<T>(route:string,body:object={}):Promise<T>{
  const response=await fetch('/shop/api/v1/'+route,{method:'POST',credentials:'same-origin',headers:{'Content-Type':'application/json','X-Storefront-Request':'same-origin',...(csrf?{'X-CSRF-Token':csrf}:{})},body:JSON.stringify(body)});
  let result;try{result=await response.json();}catch{throw new Error('The store is temporarily unavailable. Your bag is saved.');}
  if(!response.ok){if(response.status===401&&csrf&&!route.startsWith('auth/'))window.dispatchEvent(new Event('deckers:expired'));if(route==='checkout'&&result.checkoutClosed===true)localStorage.removeItem('deckers.checkout');throw new Error(result.message||'Please try again.');}return result;
}
function linkedStoreId(){
  const view=Number(new URLSearchParams(location.search).get('viewStore'));
  const id=projectFromPath(location.pathname)?.storeId||view||productFromPath(location.pathname)?.storeId||
    Number(new URLSearchParams(location.search).get('storeId'));
  return Number.isSafeInteger(id)&&id>0?id:0;
}
function App(){
  const initialStoreId=linkedStoreId()||Number(localStorage.getItem('deckers.store')||0);
  const [storeId,setStoreId]=useState(initialStoreId),[bag,setBag]=useState<Record<string,number>>(()=>loadCart({getItem:()=>localStorage.getItem('deckers.bag:'+initialStoreId)}));
  const [route,setRoute]=useState<Route>(()=>routeFromLocation(location.pathname,location.hash)),[snapshot,setCatalog]=useState<Catalog|null>(null),[stores,setStores]=useState<StoreInfo[]>([]);
  const [showAll,setShowAll]=useState(()=>new URLSearchParams(location.search).get('viewStore')==='all'||
    !linkedStoreId()&&(!initialStoreId||localStorage.getItem('deckers.view')==='all'));
  const allStores=showAll&&stores.length>1&&snapshot?.browseOnly===true;
  const [otherCatalogs,setOtherCatalogs]=useState<{forStore:number;data:Catalog[]}>();
  useEffect(()=>{
    if(!snapshot||snapshot.locationId!==storeId||stores.length<2)return;
    const controller=new AbortController();
    // Peer catalogues are public reads. No account session or checkout state crosses stores.
    const load=async(s:StoreInfo)=>{
      const response=await fetch('/shop/api/v1/catalog',{method:'POST',credentials:'omit',signal:controller.signal,
        headers:{'Content-Type':'application/json','X-Storefront-Request':'same-origin'},body:JSON.stringify({storeId:s.id,peerOnly:true})});
      if(!response.ok)return;
      const result:Catalog=await response.json();
      if(result?.locationId===s.id&&result.store?.id===s.id&&Array.isArray(result.products))return result;
    };
    let alive=true;
    const timeout=window.setTimeout(()=>controller.abort(),12000);
    void Promise.all(stores.filter(s=>s.id!==storeId).map(s=>load(s).catch(()=>undefined))).then(peers=>{
      window.clearTimeout(timeout);
      if(alive)setOtherCatalogs(previous=>{
        const data=peers.filter((c):c is Catalog=>!!c);
        // Keep recently viewed listings during a brief connection failure.
        // Disable that store's stock claims immediately, including in open dialogs.
        if(previous?.forStore===storeId)for(const prior of previous.data){
          if(!data.some(c=>c.locationId===prior.locationId)&&Date.now()-Date.parse(prior.capturedAt)<15*60*1000)
            data.push({...prior,servingBackup:true});
        }
        return {forStore:storeId,data};
      });
    });
    return()=>{alive=false;window.clearTimeout(timeout);controller.abort();};
  },[storeId,snapshot,stores]);
  const catalog=useMemo(()=>{
    if(snapshot?.locationId!==storeId)return null;
    const name=storeLabel(snapshot.store.name);
    const current=name===snapshot.store.name?snapshot:{...snapshot,store:{...snapshot.store,name}};
    return sharedCatalog(current,otherCatalogs?.forStore===storeId?otherCatalogs.data:[],stores,allStores);
  },[snapshot,storeId,otherCatalogs,stores,allStores]);
  const checkingBranches=stores.length>1&&otherCatalogs?.forStore!==storeId;
  const storeName=allStores?'All stores':catalog?.store.name;
  const browseOnly=catalog?.browseOnly===true||catalog===null;
  const accountPage=route==='login'||route==='account';
  const accounts=!!catalog&&(!browseOnly||catalog.accountsEnabled===true);
  const [uploadAfterLogin,setUploadAfterLogin]=useState(()=>new URLSearchParams(location.search).get('upload')==='1');
  useEffect(()=>{document.body.classList.toggle('browse-only',browseOnly);return()=>document.body.classList.remove('browse-only');},[browseOnly]);
  useEffect(()=>{if(catalog&&((browseOnly&&['bag','checkout','confirmation','help'].includes(route))||(!accounts&&['login','account'].includes(route)))){setRoute('home');history.replaceState(null,'','/shop/');}},[browseOnly,accounts,route,catalog]);
  const [bagStoreId,setBagStoreId]=useState(storeId);
  const [selection,setSelection]=useState<ShopSelection>(()=>shopFromHash(location.hash));
  const storeReturn=useRef<{service?:string;kind?:ProjectKind;filters?:ShopSelection;business?:boolean;product?:{storeId:number;id:number}}>({});
  const [email,setEmail]=useState(''),[error,setError]=useState(''),[notice,setNotice]=useState(''),[busy,setBusy]=useState(false);
  const [selectedShirt,setSelectedShirt]=useState<{id:number;variantId?:number}>();
  const selectedShirtId=selectedShirt?.id;
  const [selectedDetail,setServiceDetail]=useState<{item:CustomServiceItem;topic:string;variantId?:number}|null>(null);
  useEffect(()=>setServiceDetail(null),[storeId,route]);
  const [quoteResult,setQuoteResult]=useState<{requestId:string;status:string}|null>(null);
  const [selectedServiceProduct,setSelectedServiceProduct]=useState<ServiceProduct|null>(null);
  const [projectKind,setProjectKind]=useState<ProjectKind>('store');
  const [repeatTemplate,setRepeatTemplate]=useState<QuoteTemplate|null>(null);
  const [activeProjectId,setActiveProjectId]=useState(()=>projectFromPath(location.pathname)?.id||projectFromHash(location.hash));
  const [activeProductId,setActiveProductId]=useState(()=>productFromPath(location.pathname)?.id||0);
  const [loginReturn,setLoginReturn]=useState('');
  const [detailSelection,setDetail]=useState<Product|null>(null),[quote,setQuote]=useState<Quote|null>(null),[account,setAccount]=useState<Account|null>(null),[confirmed,setConfirmed]=useState<Order|null>(null);
  const [savedFavorites,setSavedFavorites]=useState<{id:number}[]>([]);
  const heading=useRef<HTMLHeadingElement>(null),dialog=useRef<HTMLDialogElement>(null);
  const products=useMemo(()=>catalogueProducts(catalog?.products||[]),[catalog?.products]);
  // A branch can finish checking stock while the quick view is open.
  const detail=detailSelection&&products.find(p=>p.id===detailSelection.id);
  const [showRequest,setShowRequest]=useState(false);
  const brand=catalog?.branding||{};
  const {companyName,logo}=shopIdentity(catalog?.store,brand,stores);
  const [failedLogo,setFailedLogo]=useState('');
  const [creativeTopic,setCreativeTopic]=useState(()=>serviceFromPath(location.pathname)||topicFromHash(location.hash));
  const brandMark=logo&&failedLogo!==logo?<img className="company-logo" src={logo} alt={companyName} onError={()=>setFailedLogo(logo)}/>:<span className="company-name">{companyName}</span>;
  const activeProject=route==='project'?catalog?.projects?.find(p=>p.id===activeProjectId):undefined;
  const createProject=catalog?.projects?.find(p=>p.id===createProjectFromHash(location.hash));
  const linkedProduct=productFromPath(location.pathname);
  const activeProduct=route==='product'?(linkedProduct?productAt(products,storeId,linkedProduct):products.find(p=>p.id===activeProductId)):undefined;
  useEffect(()=>{
    if(activeProject){document.title=`${activeProject.title} | Made at Deckers`;document.querySelector('meta[name="description"]')?.setAttribute('content',activeProject.summary);}
    else if(activeProduct){document.title=`${activeProduct.name} | Deckers`;document.querySelector('meta[name="description"]')?.setAttribute('content',activeProduct.description||`${activeProduct.name} at Deckers.`);}
    else if(route==='home'||route==='shop'){
      const title=route==='shop'?departmentFor(selection.department)?.name||selection.brand||selection.category||'Shop all products':'Stationery, School & Office Supplies and Custom Printing';
      document.title=title+' | '+companyName;
      document.querySelector('meta[name="description"]')?.setAttribute('content','Shop stationery, arts and crafts, school and office supplies at '+companyName+' in Guyana. Explore T-shirt printing, embroidery, laser engraving and sublimation.');
    }
    else if(route==='services'||route==='business'||route==='about'){
      const page={services:['Custom services | Deckers','Explore T-shirt printing, embroidery, laser engraving, sublimation, 3D printing, business printing and signs at Deckers in Guyana.'],business:['Business & Branding | Deckers','Explore billbooks, business cards, large format printing, staff uniforms and branded customer gifts at Deckers in Guyana.'],about:['About Deckers','Discover stationery, arts and crafts, school and office supplies and custom printing at Deckers in Guyana.']}[route];
      document.title=page[0];document.querySelector('meta[name="description"]')?.setAttribute('content',page[1]);
    }
    else if(route==='create'&&serviceForTopic(creativeTopic)){const service=serviceForTopic(creativeTopic)!;document.title=`${serviceLabel(service.name)} in Guyana | ${companyName}`;document.querySelector('meta[name="description"]')?.setAttribute('content',service.description);}
    else if(route!=='project'){document.title=companyName+(brand.mottoLine1?' — '+brand.mottoLine1:' — Online store');document.querySelector('meta[name="description"]')?.setAttribute('content',[companyName,brand.mottoLine1,brand.mottoLine2].filter(Boolean).join(' · '));}
    let canonical=document.querySelector<HTMLLinkElement>('link[rel="canonical"]');
    if(activeProject){if(!canonical){canonical=document.createElement('link');canonical.rel='canonical';document.head.append(canonical);}canonical.href=`${location.origin}/shop/projects/${storeId}/${activeProject.id}`;}
    else if(activeProduct){if(!canonical){canonical=document.createElement('link');canonical.rel='canonical';document.head.append(canonical);}canonical.href=location.origin+productUrl(activeProduct,storeId).split('?')[0];}
    else if(route==='services'||route==='business'||route==='about'){if(!canonical){canonical=document.createElement('link');canonical.rel='canonical';document.head.append(canonical);}canonical.href=`${location.origin}/shop/${route}`;}
    else if(route==='create'&&serviceForTopic(creativeTopic)){if(!canonical){canonical=document.createElement('link');canonical.rel='canonical';document.head.append(canonical);}canonical.href=`${location.origin}/shop/services/${serviceForTopic(creativeTopic)!.slug}`;}
    else if(route!=='project')canonical?.remove();
  },[activeProject,activeProduct,route,creativeTopic,companyName,brand.mottoLine1,brand.mottoLine2,storeId,selection]);
  const currency=catalog?.settings.currency||'GYD';
  const priceFormat=useMemo(()=>new Intl.NumberFormat('en-GY',{style:'currency',currency,maximumFractionDigits:2}),[currency]);
  const money=(amount:number,unit=currency)=>unit===currency?priceFormat.format(amount)
    :new Intl.NumberFormat('en-GY',{style:'currency',currency:unit,maximumFractionDigits:2}).format(amount);
  const count=Object.values(bag).reduce((a,b)=>a+b,0);
  const lines=Object.entries(bag).map(([id,quantity])=>({id:Number(id),quantity}));
  const request=<T,>(path:string,body:object={})=>api<T>(path,{storeId,...body});
  const uploadArtwork=async(requestId:string,files:{file:File;fileId:string}[])=>{
    for(const {file,fileId} of files){
      const bytes=new Uint8Array(await file.arrayBuffer());
      let binary='';
      for(let i=0;i<bytes.length;i+=32768)binary+=String.fromCharCode(...bytes.subarray(i,i+32768));
      await request('custom-quote-file',{requestId,fileId,filename:file.name,bytesBase64:btoa(binary)});
    }
  };
  const submitShirt=async(payload:ShirtSubmission):Promise<{ok:boolean;estimate?:ShirtEstimate}>=>{
    setError('');
    try{
      const {files,...details}=payload;
      const result=await request<{requestId:string;status:string;estimateChanged?:boolean;estimate?:ShirtEstimate}>('custom-quote',details);
      if(result.estimateChanged)return {ok:false,estimate:result.estimate};
      if(result.status==='AWAITING_ARTWORK')await uploadArtwork(result.requestId,files);
      const final=await request<{requestId:string;status:string;estimateChanged?:boolean;estimate?:ShirtEstimate}>('shirt-finalize',{requestId:result.requestId,estimateFingerprint:payload.estimateFingerprint});
      if(final.estimateChanged)return {ok:false,estimate:final.estimate};
      setQuoteResult(final);setShowRequest(true);return {ok:true};
    }catch(e){setError(e instanceof Error?e.message:'Could not send your shirt design. Retry to resume.');return {ok:false};}
  };
  const navigate=(to:Route,filters:ShopSelection={})=>{
    if((browseOnly&&['bag','checkout','confirmation','help'].includes(to))||(!accounts&&['login','account'].includes(to)))to='home';
    if(to==='stores'&&route!=='stores'){
      storeReturn.current=route==='product'&&linkedProduct?{product:linkedProduct}
        :route==='business'?{business:true}:route==='shop'?{filters:selection}
        :route==='create'&&serviceForTopic(creativeTopic)?{service:creativeTopic,kind:projectKind}:{};
    }
    if(route==='login'&&to!=='login')setLoginReturn('');
    setRoute(to);
    if(to==='shop')setSelection(filters);
    setError('');setNotice('');
    window.scrollTo({top:0,behavior:'instant'});
    const target=to==='home'?'/shop/':to==='shop'?shopUrl(filters):['services','business','about'].includes(to)?'/shop/'+to:'/shop/#'+to;
    if(location.pathname+location.hash!==target)history.pushState(null,'',target);
  };
  const shop=(filters?:ShopSelection)=>navigate('shop',filters);
  const updateFilters=(filters:ShopSelection={})=>{
    setSelection(filters);
    history.replaceState(null,'',shopUrl(filters));
  };
  const explore=(topic:string,shirtId?:number,variantId?:number)=>{
    setProjectKind('store');
    setSelectedShirt(shirtId?{id:shirtId,variantId}:undefined);
    setSelectedServiceProduct(null);setCreativeTopic(topic);setQuoteResult(null);setRepeatTemplate(null);
    navigate('create');
    history.replaceState(route==='business'?{from:'business'}:null,'',serviceUrl(topic));
  };
  const selectStore=(id:number,combined=false)=>{
    setShowAll(combined);
    localStorage.setItem('deckers.view',combined?'all':'store');
    const {service,filters,business,product}=storeReturn.current;
    setStoreId(id);
    if(product){
      navigate('product');
      history.replaceState(null,'',productLink(product,combined?'all':id));
      setActiveProductId(product.id);
    }else if(business)navigate('business');
    else if(service){explore(service);setProjectKind(storeReturn.current.kind||'store');}
    else shop(filters);
  };
  const startCampaign=(topic:string)=>{explore(topic);setShowRequest(true);};
  const createLike=(project:Project)=>{setSelectedServiceProduct(null);setSelectedShirt(undefined);setCreativeTopic(project.title);setQuoteResult(null);setRepeatTemplate(null);navigate('create');history.replaceState(null,'',`/shop/#create/project/${project.id}`);};
  const openProject=(id:string)=>{setActiveProjectId(id);navigate('project');history.replaceState(null,'',`/shop/projects/${storeId}/${id}`);};
  const openProduct=(product:Product)=>{setActiveProductId(product.id);setDetail(null);navigate('product');history.replaceState(null,'',productUrl(product,storeId));};
  const run=async(task:()=>Promise<void>)=>{setBusy(true);setError('');try{await task();}catch(e){setError(e instanceof Error?e.message:'Please try again.');}finally{setBusy(false);}};
  useEffect(()=>{let alive=true;api<{stores:StoreInfo[]}>('stores').then(r=>{if(!alive)return;setStores(r.stores);setStoreId(old=>r.stores.some(s=>s.id===old)?old:r.stores[0]?.id||0);}).catch(e=>setError(e.message));return()=>{alive=false;};},[]);
  useEffect(()=>{const restore=()=>{if(location.hash==='#main')return;setRoute(routeFromLocation(location.pathname,location.hash));if(routeFromLocation(location.pathname,location.hash)==='shop')setSelection(shopFromHash(location.hash));
    const linked=linkedStoreId();
    if(linked||new URLSearchParams(location.search).get('viewStore')==='all'){
      if(linked)setStoreId(linked);
      setShowAll(new URLSearchParams(location.search).get('viewStore')==='all');
    }
    setSelectedServiceProduct(null);setProjectKind('store');setRepeatTemplate(null);setSelectedShirt(undefined);setDetail(null);setServiceDetail(null);
    setActiveProjectId(projectFromPath(location.pathname)?.id||projectFromHash(location.hash));setActiveProductId(productFromPath(location.pathname)?.id||0);setCreativeTopic(serviceFromPath(location.pathname)||topicFromHash(location.hash));setQuoteResult(null);setError('');setNotice('');};window.addEventListener('popstate',restore);window.addEventListener('hashchange',restore);return()=>{window.removeEventListener('popstate',restore);window.removeEventListener('hashchange',restore);};},[]);
  useEffect(()=>{if(!storeId)return;let alive=true;setCatalog(null);setSelectedServiceProduct(null);setSelectedShirt(undefined);setQuote(null);setAccount(null);setDetail(null);setBag(loadCart({getItem:()=>localStorage.getItem('deckers.bag:'+storeId)}));setBagStoreId(storeId);localStorage.setItem('deckers.store',String(storeId));
    csrf='';setEmail('');
    request<Catalog>('catalog').then(r=>{if(!alive)return;setCatalog(r);if(!r.browseOnly||r.accountsEnabled)request<{email:string;csrf:string}>('auth/session').then(session=>{if(alive){csrf=session.csrf;setEmail(session.email);}}).catch(()=>{});}).catch(e=>{if(alive)setError(e.message);});
    const refreshCatalog=()=>{if(document.visibilityState==='visible')request<Catalog>('catalog')
      .then(result=>{if(alive)setCatalog(result);})
      .catch(()=>{if(alive)setCatalog(last=>last&&{...last,servingBackup:true});});};
    const catalogTimer=window.setInterval(refreshCatalog,60000);window.addEventListener('focus',refreshCatalog);
    return()=>{alive=false;window.clearInterval(catalogTimer);window.removeEventListener('focus',refreshCatalog);};},[storeId]);
  useEffect(()=>{if(storeId&&bagStoreId===storeId)localStorage.setItem('deckers.bag:'+storeId,JSON.stringify(bag));setQuote(null);},[bag,bagStoreId,storeId]);
  useEffect(()=>{setSavedFavorites([]);if(browseOnly||catalog?.locationId!==storeId||!email||!storeId)return;let alive=true;request<{favorites:{id:number}[]}>('favorite-state').then(r=>{if(alive)setSavedFavorites(r.favorites);}).catch(()=>{});return()=>{alive=false;};},[browseOnly,catalog?.locationId,email,storeId]);
  useEffect(()=>{if(!accounts||catalog?.locationId!==storeId||route!=='account'||!email||!storeId)return;let alive=true;setAccount(null);request<Account>('account').then(r=>{if(alive){setAccount(r);if(r.favorites)setSavedFavorites(r.favorites);}}).catch(e=>{if(alive)setError(e.message);});return()=>{alive=false;};},[accounts,catalog?.locationId,route,email,storeId]);
  useEffect(()=>{
    const target=heading.current||document.querySelector<HTMLElement>('#main h1');
    if(target){target.tabIndex=-1;target.focus({preventScroll:true});}
  },[route,creativeTopic,activeProductId,activeProjectId]);
  useEffect(()=>{
    if(!showRequest||route!=='create')return;
    const frame=requestAnimationFrame(()=>{
      const form=document.querySelector<HTMLElement>('.custom-quote,.store-enquiry,.shirt-designer,.quote-success');
      if(form){
        form.scrollIntoView({behavior:matchMedia('(prefers-reduced-motion: reduce)').matches?'instant':'smooth',block:'start'});
        const focus=form.classList.contains('pricing-contact')?form:form.querySelector<HTMLElement>('textarea,button');
        focus?.focus({preventScroll:true});
      }
      setShowRequest(false);
    });
    return ()=>cancelAnimationFrame(frame);
  },[showRequest,route]);
  useEffect(()=>{if(detail){if(!dialog.current?.open)dialog.current?.showModal();}else if(dialog.current?.open)dialog.current.close();},[detail]);
  const change=(id:number,n:number)=>setBag(old=>changeQuantity(old,id,n));
  const add=(p:Product)=>{if(!p.canOrder)return;change(p.id,(bag[p.id]||0)+1);setNotice(`${p.name} added to your bag.`);};
  useEffect(()=>{
    function expired(){csrf='';setEmail('');setAccount(null);setSavedFavorites([]);}
    window.addEventListener('deckers:expired',expired);
    return ()=>window.removeEventListener('deckers:expired',expired);
  },[]);
  const signInForProject=()=>{
    setLoginReturn(serviceFromPath(location.pathname)?location.pathname:location.hash);
    navigate('login');
  };
  const openAccount=()=>navigate(email?'account':'login');
  const olderReceipts=(store:AccountStore)=>run(async()=>{
    if(!store.beforeReceipt||!account)return;
    const page=await request<Account>('account',{storeId:store.locationId,beforeReceipt:store.beforeReceipt});
    const origin=page.stores?.find(s=>s.locationId===store.locationId);
    if(!origin||origin.needsAttention)throw Error('Please refresh your account to check this store.');
    setAccount(current=>current===account?{
      ...current,stores:current.stores?.map(s=>s.locationId===store.locationId?{...s,beforeReceipt:origin.beforeReceipt}:s),
      receipts:[...current.receipts,...page.receipts].sort((a,b)=>Date.parse(b.date)-Date.parse(a.date))
    }:current);
  });
  const openUpload=()=>run(async()=>{
    const result=await request<{pass:string}>('upload-pass');
    window.location.assign('https://upload.deckers.gy/#pass='+encodeURIComponent(result.pass));
  });
  useEffect(()=>{
    if(uploadAfterLogin&&email&&catalog?.uploadsEnabled&&route==='login'){
      setUploadAfterLogin(false);navigate('account');void openUpload();
    }
  },[uploadAfterLogin,email,catalog?.uploadsEnabled,route]);
  const favoriteIds=new Set(savedFavorites.map(item=>item.id));
  const toggleFavorite=(product:Product)=>{if(!email){navigate('login');setNotice('Sign in to save products.');return;}run(async()=>{const saved=!favoriteIds.has(product.id);const result=await request<{favorites:{id:number}[]}>('favorite',{productId:product.id,saved});setSavedFavorites(result.favorites);setAccount(current=>current?{...current,favorites:result.favorites}:current);setNotice(saved?`${product.name} saved to your favorites.`:`${product.name} removed from your favorites.`);});};
  const review=()=>{if(!email){navigate('login');setNotice('Sign in to continue to checkout. Your bag is saved.');return;}run(async()=>{const q=await request<Quote>('quote',{lines});setQuote(q);navigate('checkout');});};
  const submit=()=>run(async()=>{if(!quote)throw new Error('Review your bag before confirming.');const signature=JSON.stringify({storeId,lines,total:quote.total});let pending;try{pending=JSON.parse(localStorage.getItem('deckers.checkout')||'null');}catch{}const id=pending?.signature===signature?pending.id:crypto.randomUUID();localStorage.setItem('deckers.checkout',JSON.stringify({signature,id}));const result=await request<Order>('checkout',{orderId:id,lines,expectedTotal:quote.total});setConfirmed(result);setBag({});localStorage.removeItem('deckers.checkout');navigate('confirmation');});
  const reorder=(order:Order)=>run(async()=>{
    const target=order.location_id;
    const current=target===storeId&&catalog?catalog:await api<Catalog>('catalog',{storeId:target});
    const saved=target===storeId?bag:loadCart({getItem:()=>localStorage.getItem('deckers.bag:'+target)});
    const result=reorderBag(order.quote.lines,current.products,saved);
    if(!result.added)throw new Error('Those products are no longer available at the original store. Ask the store to help you reorder.');
    if(target!==storeId){localStorage.setItem('deckers.bag:'+target,JSON.stringify(result.bag));setStoreId(target);}else setBag(result.bag);
    navigate('bag');setNotice(`${result.added} item${result.added===1?'':'s'} added from your previous order. Review current prices and quantities before confirming.${result.unavailable.length?' Some products are no longer available and were left out.':''}`);
  });
  const requestAgain=(previous:QuoteRequest)=>run(async()=>{
    const template=await api<QuoteTemplate>('quote-template',{storeId:previous.locationId,requestId:previous.requestId});
    setStoreId(previous.locationId);setSelectedServiceProduct(null);setSelectedShirt(undefined);
    setRepeatTemplate(template);setCreativeTopic(template.topic);setQuoteResult(null);
    navigate('create');history.replaceState(null,'',`/shop/#create/${encodeURIComponent(template.topic)}`);
  });
  const loadProof=async(proof:DesignProof)=>{const data=await api<{bytesBase64:string;filename:string;contentType:string}>('proof-file',{storeId:proof.locationId,proofId:proof.proofId});const binary=atob(data.bytesBase64),bytes=new Uint8Array(binary.length);for(let i=0;i<binary.length;i++)bytes[i]=binary.charCodeAt(i);return {url:URL.createObjectURL(new Blob([bytes],{type:data.contentType})),filename:data.filename};};
  const decideProof=(proof:DesignProof,decision:'APPROVE'|'REQUEST_CHANGES',note:string)=>run(async()=>{await api('proof-decision',{storeId:proof.locationId,proofId:proof.proofId,decision,note});setAccount(await request<Account>('account'));setNotice(decision==='APPROVE'?'Design approved. Your store can continue the job.':'Your changes were sent to the store.');});
  const {groups:serviceProductGroups,topics:activeServiceNames,directory}=useMemo(()=>serviceDirectory(catalog),[catalog]);
  const detailItem=selectedDetail&&serviceProductGroups.find(g=>g.topic===selectedDetail.topic)
    ?.items.find(i=>i.id===selectedDetail.item.id);
  const serviceDetail=selectedDetail&&detailItem?{...selectedDetail,item:detailItem}:null;
  const collections=useMemo(()=>customGroups(serviceProductGroups),[serviceProductGroups]);
  const collection=collections.find(group=>location.hash==='#custom/'+group.id);
  const printing=useMemo(()=>printLinks(activeServiceNames,serviceProductGroups),[activeServiceNames,serviceProductGroups]);
  const serviceEnabled=serviceAvailable(creativeTopic,catalog?.unavailableServices||[])&&
    !(createProject?.serviceSlug&&catalog?.unavailableServices?.includes(createProject.serviceSlug));
  const preview=browseOnly&&location.hostname==='127.0.0.1'?catalog?.preview:undefined;
  useEffect(()=>{
    if(!preview)return;
    const current=location.pathname+location.search+location.hash;
    const pinned=previewUrl(current,allStores?'all':storeId);
    if(pinned!==current)history.replaceState(history.state,'',pinned);
  },[preview,storeId,route,selection,creativeTopic,selectedShirtId,allStores]);
  const sharedCustom=preview?.sharedCustom&&stores.length<2;
  const previewTime=preview&&catalog?new Date(catalog.capturedAt).toLocaleString('en-GB',{
    timeZone:'America/Guyana',day:'numeric',month:'short',hour:'numeric',minute:'2-digit',hour12:true
  }):'';
  const previewLabel=preview&&catalog?`${storeName} preview · ${preview.storeStock?'Stock synced ':'Browse only · '}${previewTime}`:undefined;
  const photos=useMemo(()=>shopPhotos(storeId,products,serviceProductGroups,
    activeServiceNames.includes('Custom T-Shirts')?catalog?.shirts||[]:[]),
    [storeId,products,serviceProductGroups,activeServiceNames,catalog?.shirts]);
  const discovery={
    customGroups:collections,onGroup:(id:string)=>{
      navigate('custom');
      history.replaceState(route==='services'?{from:'services'}:null,'','/shop/#custom/'+id);
    },
    onService:explore,onProject:openProject,onMade:()=>navigate('made'),onShop:shop,onStores:()=>navigate('stores'),
    onServices:()=>navigate('services'),storeId,projects:catalog?.projects||[],groups:directory,browseOnly,sharedCustom,photos
  };
  const card=(p:Product)=><article className="product-card shop-product" key={p.id}>
    <div className="product-media">
      <StoreLink className="product-open" href={productUrl(p,storeId)} follow={()=>openProduct(p)} aria-label={`View ${p.name}`}>
        <div className="product-photo">{p.regularPrice?<span className="tag sale-tag">Sale</span>:p.featured&&<span className="tag">Store pick</span>}
          <ProductImage product={p} storeId={storeId} showStockWatermark/>
        </div>
      </StoreLink>
      {!browseOnly&&!p.source&&<button className="favorite-button" aria-label={`${favoriteIds.has(p.id)?"Remove":"Save"} ${p.name} ${favoriteIds.has(p.id)?"from":"to"} favorites`}
        aria-pressed={favoriteIds.has(p.id)} disabled={busy} onClick={()=>toggleFavorite(p)}><Heart size={18} fill={favoriteIds.has(p.id)?"currentColor":"none"}/></button>}
    </div>
    <StoreLink className="product-copy" href={productUrl(p,storeId)} follow={()=>openProduct(p)}>
      <span>{p.brand||p.category}</span><h3>{p.name}</h3>
      <p>{[p.size,p.color].filter(Boolean).join(' · ')}</p>
    </StoreLink>
    <div className="product-bottom">
      <span className="product-price">{!!p.regularPrice&&<del>{money(p.regularPrice)}</del>}<strong>{money(p.price)}</strong>{!p.stock&&<small><ProductAvailability product={p}/></small>}</span>
      <button className="quick-view" onClick={()=>setDetail(p)}>Quick view</button>
      {!browseOnly&&!p.source&&<button className="add" disabled={!p.canOrder} onClick={()=>add(p)} aria-label={`Add ${p.name} to bag`}><Plus size={19}/></button>}
    </div>
    <StockLine stock={p.stock}/>
  </article>;
  const serviceGroup=serviceProductGroups.find(group=>group.topic===creativeTopic);
  const shirtSelection=creativeTopic==='Custom T-Shirts'&&catalog?.shirts?.length?catalog.shirts:null;
  const guide=route==='create'&&serviceEnabled&&!repeatTemplate&&!createProject&&!quoteResult?guideFor(creativeTopic):undefined;
  const option=guide?.options.find(choice=>choice.kind===projectKind);
  const embroideryShirts=creativeTopic==='Embroidery'&&option?.kind==='store'&&activeServiceNames.includes('Custom T-Shirts')
    ?embroideryRange(catalog?.shirts||[]):undefined;
  const showItems=!option||(creativeTopic==='Embroidery'?option.kind==='other':option.kind==='store');
  const pricing=option&&catalog&&<PricingContact key={[storeId,creativeTopic,option.kind].join(':')}
    topic={creativeTopic} option={option} item={selectedServiceProduct} catalog={catalog} allStores={allStores}
    peers={otherCatalogs?.forStore===storeId?otherCatalogs.data:[]} onClear={()=>setSelectedServiceProduct(null)} onStores={discovery.onStores}/>;
  const contact=[...new Set([catalog?.store.address,brand.addressLine1,brand.addressLine2,brand.phoneLine1,brand.phoneLine2,
    brand.emailLine1,brand.emailLine2].filter(Boolean))];
  const freshness=!accountPage&&catalog&&<aside className={catalog.servingBackup?'sync-status backup':'sync-status'} aria-label="Store information freshness">
    <Clock size={14}/><span>{preview?'Preview snapshot':'Last synced'} <time dateTime={catalog.capturedAt}>{preview?previewTime+' (Guyana)':new Date(catalog.capturedAt).toLocaleString()}</time>.
      {catalog.servingBackup&&(browseOnly?' Your store is temporarily offline. Confirm prices and availability with the team.':' Your pickup store is temporarily offline. Orders use its last synced prices and stock. We’ll contact you if anything is unavailable.')}
    </span>
    {!preview&&<button disabled={busy} onClick={()=>run(async()=>{
      setCatalog(await request<Catalog>('catalog'));setQuote(null);
      setNotice(browseOnly?'Store information refreshed.':'Store information refreshed. Review your bag again before confirming.');
    })}>Refresh</button>}
  </aside>;
  return <PreviewStore.Provider value={allStores?'all':preview?storeId:undefined}>
    {serviceDetail&&<ServiceItemDetail key={`${storeId}:${serviceDetail.item.id}:${serviceDetail.variantId||''}`}
      item={serviceDetail.item} storeId={storeId} initialVariantId={serviceDetail.variantId}
      related={serviceProductGroups.flatMap(group=>group.items)} sharedAt={sharedCustom?catalog?.store.name:undefined}
      onClose={()=>setServiceDetail(null)}
      onRelated={(item,variantId)=>setServiceDetail({item,variantId,
        topic:serviceProductGroups.find(group=>group.items.some(candidate=>candidate.id===item.id))?.topic||serviceDetail.topic})}
      onRequest={variant=>{
        const {item,topic}=serviceDetail;
        setServiceDetail(null);
        if(route!=='create'||creativeTopic!==topic)explore(topic);
        setProjectKind(topic==='Embroidery'?'other':'store');
        setQuoteResult(null);setRepeatTemplate(null);
        const name=guideFor(topic)&&variant?.name&&!variant.name.toLowerCase().includes(item.name.toLowerCase())
          ?item.name+' · '+variant.name:variant?.name||item.name;
        setSelectedServiceProduct({...item,id:variant?.id??item.id,name,
          description:item.description||'',size:variant?.size||item.size||'',color:variant?.color||item.color||''});
        setShowRequest(true);
      }}/>}

    <a className="skip" href="#main" onClick={event=>{
      event.preventDefault();
      const main=document.getElementById('main');
      main?.focus({preventScroll:true});
      main?.scrollIntoView({block:'start'});
    }}>Skip to content</a>
    <StoreHeader previewLabel={previewLabel} route={route} brandMark={brandMark} store={storeName||'Select a store'} selection={selection}
      loading={!catalog&&!error} browseOnly={browseOnly} accounts={accounts} signedIn={!!email} count={count}
      products={products} topics={activeServiceNames} projects={catalog?.projects||[]} shop={shop} explore={explore} onServices={discovery.onServices}
      groups={serviceProductGroups} shirts={activeServiceNames.includes('Custom T-Shirts')?catalog?.shirts||[]:[]}
      onCustomItem={hit=>'shirt' in hit?explore(hit.topic,hit.shirt.id,hit.variantId):setServiceDetail(hit)}
      onProduct={openProduct} onProject={openProject} money={money} navigate={navigate} openAccount={openAccount}/>
    {catalog?.servingBackup&&freshness}
    <main id="main" tabIndex={-1}>
      {preview&&catalog&&(preview.storeStock||sharedCustom)&&<aside className="store-preview-note">
        {preview.storeStock&&sharedCustom?'Shared prices and custom designs.':sharedCustom?'Shared custom designs.':'Catalogue prices shown.'}
        {' '}Confirm availability with {catalog.store.name}.
      </aside>}
      {error&&<div className="message error" role="alert">{error}<button aria-label="Dismiss error" onClick={()=>setError('')}><X size={16}/></button></div>}
      {notice&&<div className="message" role="status"><Check size={16}/>{notice}<button aria-label="Dismiss notification" onClick={()=>setNotice('')}><X size={16}/></button></div>}
      {route==='home'&&<Home key={storeId} {...discovery} campaign={catalog?.campaign} availableServiceNames={activeServiceNames}
        onExplore={explore} onStart={startCampaign} onCreate={createLike} hasProducts={products.length>0}
        storeName={storeName} products={<div className="product-grid">{photos.picks.map(card)}</div>}/>}
      {route==='custom'&&catalog&&<section className="create-page site-width">
        {history.state?.from==='services'
          ?<StoreLink href="/shop/services" className="home-inline" follow={discovery.onServices}>← Back to custom services</StoreLink>
          :<StoreLink href="/shop/" className="home-inline" follow={()=>navigate('home')}>← Back to shop</StoreLink>}
        <h1>{collection?.label||'Custom items'}</h1>
        {checkingBranches&&!collection?<p role="status">Checking both stores…</p>:collection?<ServiceCatalog key={storeId+':'+collection.id} title={collection.label} items={collection.items}
          storeId={storeId} shared={sharedCustom}
          onOpen={(item,variantId)=>setServiceDetail({item,variantId,topic:collection.topics.get(item)!})}/>
          :<p>No items in this group at this store. <StoreLink href="/shop/services" follow={discovery.onServices}>Explore all services</StoreLink></p>}
      </section>}
      {route==='services'&&<ServicesPage {...discovery}/>}
      {route==='business'&&<BusinessPage key={storeId} {...discovery} items={serviceProductGroups} print={printing}
        products={products} card={card} shirts={catalog?.shirts||[]} currency={catalog?.settings.currency}
        onItem={setServiceDetail} onShirt={(id,variantId)=>explore('Custom T-Shirts',id,variantId)}/>}
      {route==='about'&&<AboutPage {...discovery}/>}
      {route==='made'&&<Made key={storeId} photos={photos} groups={serviceProductGroups} onItem={setServiceDetail} onShirt={id=>explore('Custom T-Shirts',id)}
        onServices={discovery.onServices} browseOnly={browseOnly} projects={catalog?.projects||[]} storeId={storeId}
        onProject={openProject} onCreate={createLike} onCustom={()=>browseOnly?navigate('services'):explore('Custom Project')} money={money}/>}
      {route==='project'&&<ProjectPage browseOnly={browseOnly} project={activeProject} projects={catalog?.projects||[]} products={products} storeId={storeId} onBack={()=>navigate('made')} onProject={openProject} onProduct={id=>{const product=products.find(item=>item.id===id);if(product)openProduct(product);}} onCreate={createLike} money={money}/>}
      {route==='product'&&activeProduct&&<ProductPage key={storeId+':'+activeProduct.id} browseOnly={browseOnly} product={activeProduct} products={products} projects={catalog?.projects||[]} storeId={storeId} storeName={storeName||'your store'} money={money} onBack={()=>shop(selection)} onProduct={openProduct} onProject={openProject} onAdd={add}/>}
      {route==='product'&&catalog&&!activeProduct&&checkingBranches&&<p className="section" role="status">Checking store availability…</p>}
      {route==='product'&&catalog&&!activeProduct&&!checkingBranches&&<section className="section"><h1>Product unavailable.</h1><p>We couldn’t find this item in the current catalogue. Please check with a store.</p><button className="home-inline" onClick={()=>navigate('shop')}>Explore current products <ArrowRight size={17}/></button></section>}
      {route==='create'&&<section className="create-page site-width" data-guide={guide?serviceForTopic(creativeTopic)?.slug:undefined}>
        <ServiceHeading topic={createProject?.title||creativeTopic} photos={photos} onServices={discovery.onServices} available={serviceEnabled} browseOnly={browseOnly}
          onBusiness={history.state?.from==='business'?()=>navigate('business'):undefined}
          print={!createProject?printing.find(link=>link.topic===creativeTopic):undefined}
          jumpToRequest={!guide&&serviceGroup&&serviceEnabled&&!quoteResult?()=>setShowRequest(true):undefined}>
          {guide&&option&&catalog&&<ServiceOptions key={storeId+':'+creativeTopic} guide={guide} option={option}
            hasCatalogue={creativeTopic==='Embroidery'?!!embroideryShirts?.length:!!serviceGroup}
            onChoose={kind=>{if(projectKind!==kind){setProjectKind(kind);setSelectedServiceProduct(null);}}}
            onPricing={()=>setShowRequest(true)}/>}
        </ServiceHeading>
        {!!embroideryShirts?.length&&<ShirtCatalog key={'embroidery:'+storeId} embroidery shirts={embroideryShirts}
          storeId={storeId} shared={sharedCustom} onStores={discovery.onStores}
          onChoose={shirt=>{
            setSelectedServiceProduct(shirt);
            setShowRequest(true);
          }}/>}
        {serviceEnabled&&showItems&&serviceGroup&&!quoteResult&&<ServiceCatalog key={storeId+':'+creativeTopic} title={serviceGroup.title}
          items={serviceGroup.items} storeId={storeId} shared={sharedCustom} onOpen={(item,variantId)=>setServiceDetail({item,variantId,topic:creativeTopic})}/>}
        {quoteResult&&!browseOnly?<div className="quote-success" role="status">
          <h2>Request received.</h2>
          <p>Your request {quoteResult.requestId.slice(0,8).toUpperCase()} is with {catalog?.store.name}. Track its status in your account.</p>
          <button className="campaign-primary" onClick={openAccount}>View your account <ArrowRight size={18}/></button>
        </div>:!serviceEnabled?<div className="quote-sign-in" role="status">
          <h2>Unavailable at this store</h2>
          <p>Choose another Deckers location to request this service, or ask your store team for help.</p>
          <button className="campaign-primary" onClick={()=>navigate('stores')}>Choose a store <ArrowRight size={18}/></button>
        </div>:browseOnly&&shirtSelection&&!selectedShirtId?<ShirtCatalog key={storeId} shirts={shirtSelection} storeId={storeId} shared={sharedCustom}
          onChoose={(shirt,variant)=>explore('Custom T-Shirts',shirt.id,variant?.id)} onStores={()=>navigate('stores')}/>
        :browseOnly&&guide?(pricing||<p role="status">Loading your store…</p>)
        :browseOnly&&!shirtSelection?<section className="store-enquiry">
          <div><h2>Talk to your store</h2>
            {selectedServiceProduct&&<p>Ask about <strong>{[selectedServiceProduct.name,selectedServiceProduct.size,selectedServiceProduct.color].filter(Boolean).join(' · ')}</strong>.</p>}
            <p>Bring your artwork or a description, the quantity you need and your preferred date. We’ll help you choose a finish and confirm pricing.</p>
          </div>
          <div><h3>{catalog?.store.name||'Your store'}</h3>{contact.map(line=><p key={line}>{line}</p>)}
            <button className="button-solid" onClick={()=>navigate('stores')}>Find your store <ArrowRight size={18}/></button>
          </div>
        </section>:shirtSelection?<>
          {browseOnly&&<button className="home-inline" onClick={()=>explore('Custom T-Shirts')}>← Choose another shirt</button>}
          <ShirtDesigner key={[storeId,selectedShirtId,selectedShirt?.variantId].join(':')} browseOnly={browseOnly} shirts={shirtSelection}
            initialItem={selectedShirtId} initialVariant={selectedShirt?.variantId} storeId={storeId} currency={catalog?.settings.currency||'GYD'} authenticated={!!email}
            onLogin={signInForProject} onEstimate={design=>request<ShirtEstimate>('shirt-estimate',{shirtDesign:design})} onSubmit={submitShirt}/>
        </>:<CustomQuote key={[storeId,creativeTopic,location.hash,repeatTemplate?.requestId,option?.kind,
          selectedServiceProduct?.id,selectedServiceProduct?.size,selectedServiceProduct?.color].join(':')}
          topic={creativeTopic} initial={repeatTemplate} prefill={selectedServiceProduct} project={createProject} option={option}
          store={catalog?.store.name||'your store'} authenticated={!!email} busy={busy}
          onLogin={()=>{signInForProject();setNotice('Sign in to send your project request.');}}
          onSubmit={async payload=>{
            setBusy(true);setError('');
            try{
              const {files,...details}=payload;
              const result=await request<{requestId:string;status:string}>('custom-quote',details);
              await uploadArtwork(result.requestId,files);
              setQuoteResult(result);setShowRequest(true);
              return true;
            }catch(e){
              setError(e instanceof Error?e.message:'Could not send the request. Please retry.');
              return false;
            }finally{setBusy(false);}
          }}/>}
        {!browseOnly&&pricing&&<details className="direct-contact">
          <summary>Prefer to contact the store directly?</summary>{pricing}
        </details>}
        <div className="create-next">
          <h2>Looking for something ready now?</h2>
          <button className="home-inline" onClick={()=>shop()}>Explore products <ArrowRight size={18}/></button>
        </div>
      </section>}
      {route==='shop'&&<Shop products={products} picks={photos.picks} card={card} selection={selection} onShop={shop} onFilter={updateFilters}
        loading={!error&&(!catalog||checkingBranches)} store={storeName} onServices={discovery.onServices} onStores={discovery.onStores}/>}
      {!browseOnly&&catalog&&(route==='bag'||route==='checkout')&&<BagPage lines={lines} products={snapshot?.products||[]}
        quote={route==='checkout'?quote:null} store={catalog.store} storeId={storeId} pickupHours={catalog.settings.pickup_hours||48}
        busy={busy} money={money} selection={selection} shop={shop} onStores={()=>navigate('stores')} onProduct={openProduct}
        onReview={review} onConfirm={submit} onChange={(id,quantity)=>{
          change(id,quantity);
          if(route==='checkout'){
            setRoute('bag');
            history.replaceState(null,'','/shop/#bag');
          }
        }}/>}
      {accounts&&route==='login'&&<Auth busy={busy} setBusy={setBusy} request={request} onError={setError} onSuccess={(e,c)=>{setEmail(e);csrf=c;if(loginReturn.startsWith('#create/')||serviceFromPath(loginReturn)){setRoute('create');if(selectedServiceProduct||guideFor(creativeTopic))setShowRequest(true);history.pushState(null,'',loginReturn.startsWith('/')?loginReturn:'/shop/'+loginReturn);setLoginReturn('');}else if(!uploadAfterLogin||!catalog?.uploadsEnabled)navigate(!browseOnly&&count?'bag':'account');}}/>}
      {accounts&&route==='account'&&<section className="section customer-page">
        <div className="section-heading"><div><h1 ref={heading} tabIndex={-1}>My account</h1><p>{email}</p></div>
          {email&&<button className="text-link" onClick={()=>run(async()=>{await request('auth/logout');csrf='';setEmail('');setAccount(null);navigate('home');})}><LogOut size={16}/> Sign out</button>}
        </div>
        {!email&&<button className="primary" onClick={()=>navigate('login')}>Sign in <ArrowRight size={16}/></button>}
        {email&&!account&&(error?<button className="primary" onClick={()=>run(async()=>setAccount(await request<Account>('account')))}>Retry account</button>:<p role="status">Loading your account…</p>)}
        {email&&account&&<CustomerAccount profile={account.customer} rewards={account.rewards}
          unavailable={(account.unavailableStores||[]).map(id=>stores.find(s=>s.id===id)?.name||'Store '+id)}
          uploads={!!catalog?.uploadsEnabled} recent={account.receipts.slice(0,3)} money={money} busy={busy}
          request={request} refresh={async()=>setAccount(await request<Account>('account'))} renew={value=>{csrf=value;}} openUpload={openUpload}
          balances={<><div className="store-balances">{(account.stores||[{locationId:storeId,name:catalog?.store.name||'Your store',currency:catalog?.settings.currency||'GYD',capturedAt:account.capturedAt,balance:account.customer.balance||0}]).map(s=><section key={s.locationId}><strong>{s.name}</strong>{s.needsAttention?<p>Ask this store to resolve your account link.</p>:<span className="balance">{money(s.balance||0,s.currency)}</span>}<small>Last synced {new Date(s.capturedAt).toLocaleString()}</small></section>)}</div><p>Payments are made in store.</p></>}
          purchases={<><h2>Your receipts</h2>{!account.receipts.length&&<p>No synced receipts are available yet.</p>}<div className="receipt-list">{account.receipts.map(r=><details key={`${r.locationId||storeId}:${r.id}`}><summary><span><strong>{r.number||`Receipt ${r.id}`}</strong><small>{r.storeName||catalog?.store.name} · {new Date(r.date).toLocaleDateString()}</small><small>{r.method} · {r.status}</small></span><strong>{money(r.total,r.currency)}</strong></summary><div className="receipt-details">{r.lines?.length?<><ul>{r.lines.map((line,i)=><li key={i}><span>{line.quantity} × {line.name}</span><span>{money(line.price,r.currency)} each{line.discount>0&&` · ${money(line.discount,r.currency)} discount`}</span></li>)}</ul><dl><div><dt>Subtotal</dt><dd>{money(r.subtotal||0,r.currency)}</dd></div><div><dt>Sale discount</dt><dd>{money(r.discount||0,r.currency)}</dd></div><div><dt>Tax</dt><dd>{money(r.vat||0,r.currency)}</dd></div><div><dt>Receipt total</dt><dd>{money(r.total,r.currency)}</dd></div><div><dt>Paid</dt><dd>{money(r.paid||0,r.currency)}</dd></div>{!!r.returned&&<div><dt>Returned</dt><dd>{money(r.returned,r.currency)}</dd></div>}</dl></>:<p>Item details have not synced yet. Your store can provide the full receipt.</p>}<small>{r.saleStatus&&`${r.saleStatus} · `}Last synced {new Date(r.capturedAt||account.capturedAt).toLocaleString()}</small></div></details>)}</div>{account.stores?.filter(s=>s.beforeReceipt).map(s=><button className="text-link" key={s.locationId} disabled={busy} onClick={()=>olderReceipts(s)}>Load older receipts from {s.name} <ChevronRight size={16}/></button>)}</>}
          orders={<>{!browseOnly&&<><h2>Your favorites</h2>{!savedFavorites.length&&<p>Save products you would like to find again.</p>}<div className="order-list">{savedFavorites.map(item=>{const product=products.find(p=>p.id===item.id);return product?<div key={item.id}><h3>{product.name}</h3><p>{money(product.price)} · {product.availability}</p><button className="home-inline" onClick={()=>openProduct(product)}>View product <ArrowRight size={16}/></button><button className="text-link" disabled={busy} onClick={()=>toggleFavorite(product)}>Remove favorite</button></div>:null;})}</div></>}<h2>Your custom requests</h2>{!(account.quoteRequests||[]).length&&<p>No custom requests yet.</p>}<div className="order-list">{(account.quoteRequests||[]).map(q=><div key={q.requestId}><span className="status">{q.status.replaceAll("_"," ")}</span><h3>{q.topic}</h3><p>{new Date(q.createdAt).toLocaleDateString()} · Quantity {q.quantity}</p><p>{stores.find(s=>s.id===q.locationId)?.name||`Store ${q.locationId}`}</p><small>Request {q.requestId.slice(0,8).toUpperCase()}{q.orderNumber&&` · SmartStock order ${q.orderNumber}`}</small>{!browseOnly&&<button className="home-inline" disabled={busy} onClick={()=>requestAgain(q)}>Request again <ArrowRight size={16}/></button>}</div>)}</div>{!browseOnly&&<DesignApprovals proofs={account.designApprovals||[]} history={account.designApprovalHistory||[]} busy={busy} onLoad={loadProof} onDecision={decideProof}/>}<h2>Your online orders</h2>{!account.orders.length&&<p>No orders yet. Your next good find is waiting.</p>}<div className="order-list">{account.orders.map(o=><div key={o.order_id}><span className="status">{o.status.replaceAll('_',' ')}</span><h3>Order {o.order_id.slice(0,8).toUpperCase()}</h3><p>{new Date(o.created_at).toLocaleDateString()} · {money(o.total,o.quote.currency)}</p><p>Pickup: {stores.find(s=>s.id===o.location_id)?.name||`Store ${o.location_id}`}</p><p>{o.quote.lines.map(l=>`${l.quantity} × ${l.name}`).join(', ')}</p>{o.expires_at&&<p>{o.status==='READY'?'Collect by':'Pickup deadline'} {new Date(o.expires_at).toLocaleString()}</p>}{o.receipt_number&&<p>Receipt {o.receipt_number}</p>}{!browseOnly&&o.status==='COLLECTED'&&<button className="text-link" disabled={busy} onClick={()=>reorder(o)}>Order again <ArrowRight size={16}/></button>}</div>)}</div></>}/>}
      </section>}
      {!browseOnly&&route==='confirmation'&&confirmed&&<section className="section confirmation">
        <span className="success-icon"><Check size={32}/></span>
        <h1 ref={heading} tabIndex={-1}>Pickup order confirmed</h1>
        <p>We’ll email you when your order is ready to collect at <strong>{catalog?.store.name}</strong>.</p>
        <p>{catalog?.store.address}</p>
        <div className="confirmation-details">
          <span>ORDER {confirmed.order_id.slice(0,8).toUpperCase()}</span>
          <strong>{money(confirmed.total,confirmed.quote.currency)}</strong><small>Pay when you collect.</small>
        </div>
        <button className="primary" onClick={openAccount}>View your orders <ArrowRight size={18}/></button>
      </section>}
      {route==='stores'&&<section className="section store-picker">
        <h1 ref={heading} tabIndex={-1}>Find your store</h1>
        <p className="intro">{preview?'Choose a store to preview its products and explore Deckers custom services.':'Choose a store to see local prices, availability and custom services.'}{!browseOnly&&' Each store keeps its own shopping bag.'}</p>
        {browseOnly&&stores.length>1&&<button className="button-outline browse-all-stores" onClick={()=>selectStore(stores[0].id,true)}>Shop all stores <ArrowRight size={16}/></button>}
        <div className="store-grid">{stores.map(s=><article key={s.id} aria-current={!allStores&&s.id===storeId?'true':undefined}>
          <div className="store-label"><Store size={28}/>{!allStores&&s.id===storeId&&<span><Check size={16}/> My store</span>}</div>
          <h2>{storeLabel(s.name)}</h2><p>{s.address||'Contact your store team.'}</p>
          {!allStores&&s.id===storeId&&<div className="selected-contact">{[...new Set([brand.addressLine1,brand.addressLine2,brand.phoneLine1,brand.phoneLine2,brand.emailLine1,brand.emailLine2].filter(line=>line&&line!==s.address))].map(line=><p key={line}>{line}</p>)}</div>}
          <button className={!allStores&&s.id===storeId?'secondary':'primary'} onClick={()=>selectStore(s.id)}>{storeReturn.current.product?'View this product':storeReturn.current.business?'View business services':storeReturn.current.service?'View '+serviceLabel(storeReturn.current.service):!allStores&&s.id===storeId?'Your selected store':'Shop this store'}<ArrowRight size={17}/></button>
        </article>)}</div>
        {!stores.length&&<p>Store information is temporarily unavailable. Please check back shortly.</p>}
      </section>}
      {!browseOnly&&route==='help'&&<section className="section help">
        <h1 ref={heading} tabIndex={-1}>Shopping &amp; pickup</h1>
        <div className="help-grid">
          <article><Store/><h2>Choose a store</h2>
            <p>Check prices and availability at your preferred location. Each store keeps its own shopping bag.</p>
            <button className="more-link" onClick={()=>navigate('stores')}>Find your store <ArrowRight size={16}/></button>
          </article>
          <article><ShieldCheck/><h2>Review your order</h2>
            <p>Sign in to review your items, discounts and tax. Confirm to lock in the price. You’ll pay in store.</p>
            <button className="more-link" onClick={openAccount}>{email?'View your account':'Sign in or activate an account'} <ArrowRight size={16}/></button>
          </article>
          <article><Package/><h2>Collect and pay</h2>
            <p>Wait for your ready email, then collect your items within {catalog?.settings.pickup_hours||48} hours. We’ll contact you if any items become unavailable.</p>
            <button className="more-link" onClick={()=>navigate('bag')}>View your bag <ArrowRight size={16}/></button>
          </article>
        </div>
        <aside className="home-contact">
          <div><h2>Need something personalised?</h2>
            <p>Choose a service, share the design and quantity, and request a quote from the team.</p>
          </div>
          <button className="button-solid" onClick={discovery.onServices}>Custom services <ArrowRight size={17}/></button>
        </aside>
      </section>}
    </main>
    <StoreFooter name={companyName} logo={brandMark} topics={activeServiceNames} accounts={accounts} openAccount={openAccount}
      browseOnly={browseOnly} shop={shop} navigate={navigate} explore={explore} freshness={!catalog?.servingBackup&&freshness}
      motto={[brand.mottoLine1,brand.mottoLine2]} contact={contact}/>
    <dialog aria-labelledby="product-title" ref={dialog} onCancel={()=>setDetail(null)} onClick={e=>{if(e.target===dialog.current)setDetail(null);}}><button className="dialog-close" aria-label="Close product details" onClick={()=>setDetail(null)}><X/></button>{detail&&<div className="product-detail"><div className="detail-image"><ProductImage product={detail} storeId={storeId} large showStockWatermark/></div><div><p className="eyebrow orange">{detail.category}</p><h2 id="product-title">{detail.name}</h2><p>{[detail.size,detail.color].filter(Boolean).join(' · ')}</p>{publishedVariants(detail,products).length>1&&<div className="product-variants compact"><p>Choose an option</p><div>{publishedVariants(detail,products).map(item=><button key={item.id} aria-pressed={item.id===detail.id} onClick={()=>setDetail(item)}>{variantLabel(item)}<small><ProductAvailability product={item}/></small></button>)}</div></div>}<div className="detail-price">{detail.regularPrice&&<del>{money(detail.regularPrice)}</del>}<strong>{money(detail.price)}</strong></div>{(detail.stock||isOutOfStock(detail))&&<p><ProductAvailability product={detail}/></p>}<TransferEnquiry key={detail.id} item={detail}/><p className="description">{detail.description||'Contact your store for more product details.'}</p>{!allStores&&!detail.stock&&<p><MapPin size={15}/> Pickup at {catalog?.store.name}</p>}<button className="home-inline" onClick={()=>openProduct(detail)}>View full product page <ArrowUpRight size={17}/></button>{!browseOnly&&!detail.source&&<button className="primary full" disabled={!detail.canOrder} onClick={()=>{add(detail);setDetail(null);}}>{detail.canOrder?'Add to your bag':'Currently unavailable'}<Plus size={18}/></button>}{!detail.stock&&<small>{browseOnly?'Contact your store to purchase.':'Pay in store. Taxes and discounts calculated at checkout.'}</small>}{products.filter(item=>item.id!==detail.id&&item.category===detail.category).length>0&&<section className="detail-projects" aria-label="Related products"><p className="home-overline">More to explore</p><h3>Related products.</h3><div>{products.filter(item=>item.id!==detail.id&&item.category===detail.category).slice(0,3).map(item=><button key={item.id} onClick={()=>setDetail(item)}><span>{item.name}<small>{money(item.price)} <ProductAvailability product={item}/></small></span><ArrowUpRight size={15}/></button>)}</div></section>}{projectsForProduct(detail,catalog?.projects||[]).length>0&&<section className="detail-projects" aria-label="Project inspiration"><p className="home-overline">Made at Deckers</p><h3>See what we’ve made.</h3><div>{projectsForProduct(detail,catalog?.projects||[]).map(project=><button key={project.id} onClick={()=>{setDetail(null);openProject(project.id);}}><img loading="lazy" src={`/shop/image?storeId=${storeId}&kind=project&projectId=${project.id}`} alt=""/><span>{project.title}<ArrowUpRight size={15}/></span></button>)}</div></section>}</div></div>}</dialog>
  </PreviewStore.Provider>;
}
function Auth({busy,setBusy,request,onError,onSuccess}:{busy:boolean;setBusy:(b:boolean)=>void;request:<T>(path:string,body?:object)=>Promise<T>;onError:(s:string)=>void;onSuccess:(e:string,c:string)=>void}){
  const [mode,setMode]=useState('login'),[name,setName]=useState(''),[email,setEmail]=useState(''),[password,setPassword]=useState(''),[phone,setPhone]=useState(''),[code,setCode]=useState(''),[message,setMessage]=useState('');
  const submit=async(e:React.FormEvent)=>{e.preventDefault();setBusy(true);onError('');try{const r=await request<{message?:string;email:string;csrf:string}>('auth/'+mode,{email,password,code,name,phone});if(mode==='activate'||mode==='recover'){setMessage(r.message||'Check your email.');setMode(mode==='activate'?'verify':'reset');}else onSuccess(r.email,r.csrf);}catch(e){onError(e instanceof Error?e.message:'Please try again.');}finally{setBusy(false);}};
  return <section className="auth-section"><div className="auth-intro"><h1>{mode==='login'?'Welcome back':mode==='recover'||mode==='reset'?'Recover your account':'Get started online'}</h1><p>Use your Deckers account for in-store purchases and online services.</p><div className="auth-perks"><p><ShoppingBag size={19}/> Find receipts from your stores.</p><p><ShieldCheck size={19}/> Manage your contact details.</p><p><Clock size={19}/> Check your points and rewards.</p></div></div><form className="auth-card" onSubmit={submit}><h2>{mode==='login'?'Sign in':mode==='activate'?'Activate your account':mode==='verify'?'Verify and set your password':mode==='recover'?'Reset your password':'Verify and reset'}</h2>{message&&<p role="status">{message}</p>}{['activate','verify'].includes(mode)&&<label>Your name<input autoComplete="name" required maxLength={150} value={name} onChange={e=>setName(e.target.value)}/><small>Existing customer details stay with your store account.</small></label>}{['activate','verify'].includes(mode)&&<label>Customer phone number<input type="tel" autoComplete="tel" required maxLength={32} value={phone} onChange={e=>setPhone(e.target.value)}/><small>Use the phone on your existing store account. Each customer account can be linked only once.</small></label>}<label>Email address<input type="email" autoComplete="email" required value={email} onChange={e=>setEmail(e.target.value)}/></label>{['verify','reset'].includes(mode)&&<label>Email verification code<input required autoComplete="one-time-code" inputMode="numeric" value={code} onChange={e=>setCode(e.target.value)}/></label>}{!['activate','recover'].includes(mode)&&<label>{mode==='login'?'Password':'Choose a password'}<input type="password" autoComplete={mode==='login'?'current-password':'new-password'} minLength={mode==='login'?1:12} maxLength={128} required value={password} onChange={e=>setPassword(e.target.value)}/>{mode!=='login'&&<small>At least 12 characters.</small>}</label>}<button className="primary full" disabled={busy}>{busy?'Just a moment…':mode==='login'?'Sign in':mode==='activate'||mode==='recover'?'Send verification email':'Save password & continue'}<ArrowRight size={17}/></button><div className="auth-links"><button type="button" onClick={()=>{setMode(mode==='login'?'activate':'login');setMessage('');}}>{mode==='login'?'New online? Activate your account':'Already online? Sign in'}</button>{mode==='login'&&<button type="button" onClick={()=>setMode('recover')}>Forgot password?</button>}</div><details className="account-guidance" open={mode==='activate'||mode==='verify'}>
    <summary>Connecting a store account</summary>
    <p>Use the phone number and email recorded at your store. If the email is incorrect, contact the store.</p>
    <p>If your store account has no email and has never been linked online, verify a new email to get started. Store staff review the link and may reject it and remove online access.</p>
    <p>New customers can create an account with a new phone number and verified email.</p>
  </details></form></section>;
}
createRoot(document.getElementById('root')!).render(<React.StrictMode><App/></React.StrictMode>);
