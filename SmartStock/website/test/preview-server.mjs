// Local UI rehearsal only. Synthetic data, no real accounts, email, payments or store writes.
import {shirts,previewEstimate} from './preview-shirts.mjs';
import http from 'node:http';import {readFile,readdir} from 'node:fs/promises';import path from 'node:path';import {fileURLToPath} from 'node:url';
const root=path.resolve(path.dirname(fileURLToPath(import.meta.url)),'../../src/storefront-web');
const stores=[{id:1,name:'Deckers · Preview store',address:'Local demonstration — synthetic products',timezone:'America/Guyana'},{id:2,name:'Deckers · Second preview store',address:'Local demonstration — second location',timezone:'America/Guyana'}];
const products=[
 ['Spiral notebook set','Stationery',950,'Two wirebound notebooks with lined pages and coordinating pens.','A5','Periwinkle','Studmark','stationery',['Writing','Back to school']],
 ['Watercolour paint set','Arts & Crafts',2400,'A portable palette with brushes for watercolour painting.','Set','Assorted','Artist’s Loft','crafts',['Paint','Art class']],
 ['School backpack','School Supplies',3500,'A zipped school bag with a front pocket.','Medium','Yellow','Deckers','school',['Back to school']],
 ['Lever arch filing set','Office Supplies',1800,'Keep invoices and documents organised with a set of four folders.','A4','Purple','Pen+Gear','office',['Filing','Desk essentials']],
 ['Everyday notebook','Stationary',750,'Room for your next good idea.','A5','Ivory','Studmark','',['Writing']],
 ['Graphite pencils','Writing tools',480,'A pack of twelve pencils.','HB','Black','Pen+Gear','',['School supplies']],
 ['Acrylic paint','Paints',350,'For paper, card and canvas.','60 ml','Turquoise','Artist’s Loft','',['Arts and Crafts']],
 ['Desktop stapler','Filing',1200,'Compact stapler for the office.','Standard','Black','Studmark','',['Office']],
 ['Everyday cotton tee','Clothing',2400,'A comfortable everyday staple.','M','Sand','Deckers','',[]],
 ['Cotton tote','Accessories',1800,'For the things that come along.','One size','Natural','Deckers','',[]]
].map(([name,category,price,description,size,color,brand,image,tags],i)=>({
 id:i+1,name,category,price,description,size,color,brand,image,tags,sku:'DEMO-'+(i+1),
 availability:i===6?'Out of Stock':i===5?'Low Stock':'In Stock',featured:i<4,
 ...(i===1?{regularPrice:2700}:{})
}));
const imageNames=new Map(products.map(p=>[p.id,p.image]));
imageNames.set(501,'sublimation');
imageNames.set(511,'sublimation');
imageNames.set(512,'sublimation');
imageNames.set(502,'laser');
imageNames.set(503,'embroidery');
const port=Number(process.env.STOREFRONT_PREVIEW_PORT||5180);
const favorites=new Map();
const requests=[];
const browseOnly=process.env.STOREFRONT_PREVIEW_BROWSE_ONLY==='true';
let orders=[];
const server=http.createServer(async(req,res)=>{try{
 const url=new URL(req.url,'http://127.0.0.1');if(url.pathname==='/shop/image'&&url.searchParams.get('kind')==='logo'){res.writeHead(200,{'Content-Type':'image/png','Cache-Control':'no-store'});res.end(await readFile(path.resolve(root,'../Images/Deckers.png')));return;}
 if(url.pathname==='/shop/image'){
   const name=imageNames.get(Number(url.searchParams.get('id')));
   const file=name&&(await readdir(path.join(root,'assets'))).find(file=>file.startsWith(name+'-')&&file.endsWith('.jpg'));
   if(!file){res.writeHead(404);res.end();return;}
   res.writeHead(200,{'Content-Type':'image/jpeg','Cache-Control':'no-store'});
   res.end(await readFile(path.join(root,'assets',file)));return;
 }
 if(url.pathname.startsWith('/shop/api/v1/')){
 let raw='';for await(const chunk of req)raw+=chunk;const body=raw?JSON.parse(raw):{},route=url.pathname.split('/v1/')[1];let result={};
 const catalog={locationId:body.storeId||1,capturedAt:new Date().toISOString(),browseOnly,branding:{name:"Deckers",logo:"preview-bundled-logo",mottoLine1:"Company motto preview",mottoLine2:"Your saved company details appear here.",phoneLine1:"Preview contact — not a real number"},store:stores.find(s=>s.id===body.storeId)||stores[0],products:products.filter(p=>body.storeId!==2||p.brand!=='Studmark').map(p=>({...p,canOrder:!browseOnly&&p.availability!=='Out of Stock'})),
   projects:[],shirts:body.storeId===2?[]:shirts,unavailableServices:body.storeId===2?['embroidery','laser-engraving']:[],
   campaign:{topic:'3D Printing',eyebrow:'3D printing at Deckers',headline:'Your ideas, in 3D.',description:'Explore materials and share your model for a quote.',steps:'Upload your model · Pick a material · Request a quote',primary:'Start a 3D print',secondary:'Explore 3D printing',visual:'3D_PRINT'},
   sublimationProducts:[{id:501,name:'Custom printed mug',image:true,itemType:'Mugs',photoCount:1,size:'11 oz',description:'Personalise a mug with a photo or illustration.',price:1500,variants:[
     {id:511,name:'Custom printed mug',size:'11 oz',color:'Teal',image:true,photoCount:1,price:1500},
     {id:512,name:'Custom printed mug',size:'11 oz',color:'Pink',image:true,photoCount:1,price:1500}
   ]}],
   customItemCategories:[{name:'Embroidery',items:[{id:503,name:'Personalised cap',itemType:'Caps',image:true,price:2100}]}],
   laserProducts:[{id:502,name:'Engraved wood coasters',image:true,itemType:'Coasters',photoCount:1,description:'Add your own design or message.',price:3200}],
   settings:{enabled:!browseOnly,currency:'GYD',pickup_hours:48}};
 if(browseOnly&&!['stores','catalog'].includes(route)){res.writeHead(503,{'Content-Type':'application/json'});res.end(JSON.stringify({message:'Online accounts and requests are not available yet.'}));return;}
 if(route==='stores')result={stores};else if(route==='catalog')result=catalog;else if(route==='auth/session'||route==='auth/login')result={email:'preview@example.test',csrf:'local-preview-only'};
 else if(route==='favorite-state'||route==='favorite'){
   const saved=favorites.get(body.storeId)||new Set();
   if(route==='favorite'){if(body.saved)saved.add(body.productId);else saved.delete(body.productId);favorites.set(body.storeId,saved);}
   result={favorites:[...saved].map(id=>({id}))};
 }
 else if(route==='shirt-estimate')result=previewEstimate(body.shirtDesign);
 else if(route==='shirt-finalize'){
   const request=requests.find(item=>item.requestId===body.requestId);
   if(request)request.status='REQUESTED';
   result={requestId:body.requestId,status:'REQUESTED'};
 }
 else if(route==='custom-quote'){
   result={requestId:body.requestId,status:body.shirtDesign?'AWAITING_ARTWORK':'REQUESTED'};
   if(!requests.some(r=>r.requestId===body.requestId))requests.push({...result,topic:body.topic,locationId:body.storeId,quantity:body.quantity,createdAt:new Date().toISOString()});
 }
 else if(route==='custom-quote-file')result={saved:true};
 else if(route==='quote'){const subtotal=body.lines.reduce((s,l)=>s+products.find(p=>p.id===l.id).price*l.quantity,0);result={subtotal,discount:0,vat:subtotal*.14,total:subtotal*1.14,currency:'GYD',capturedAt:catalog.capturedAt};}
 else if(route==='checkout'){result=orders.find(o=>o.order_id===body.orderId)||{order_id:body.orderId,status:'CONFIRMED',total:body.expectedTotal,created_at:new Date().toISOString(),location_id:body.storeId,quote:{currency:'GYD',lines:body.lines.map(l=>({...l,name:products.find(p=>p.id===l.id).name,price:products.find(p=>p.id===l.id).price}))}};if(!orders.includes(result))orders.push(result);}
 else if(route==='account')result={customer:{name:'Preview Customer',email:'preview@example.test',balance:0},capturedAt:catalog.capturedAt,orders,quoteRequests:requests,favorites:[...(favorites.get(body.storeId)||[])].map(id=>({id})),stores:stores.map(s=>({locationId:s.id,name:s.name,currency:'GYD',capturedAt:catalog.capturedAt,balance:0})),receipts:[{id:1,number:'PREVIEW-0001',locationId:1,storeName:stores[0].name,currency:'GYD',capturedAt:catalog.capturedAt,date:catalog.capturedAt,total:2736,subtotal:2400,discount:0,vat:336,paid:2736,returned:0,status:'PAID',saleStatus:'COMPLETED',method:'CARD',lines:[{name:'Everyday cotton tee',quantity:1,price:2400,discount:0}]}]};
 else if(route==='auth/logout')result={ok:true};else{res.writeHead(400,{'Content-Type':'application/json'});res.end(JSON.stringify({message:'This preview does not send email or create accounts.'}));return;}
 res.writeHead(200,{'Content-Type':'application/json','Cache-Control':'no-store'});res.end(JSON.stringify(result));return;
 }
 const publicImages=new Set(['/shop/hero-3d.jpg','/shop/new-3d.jpg','/shop/new-apparel.jpg','/shop/services-editorial.jpg']);
 const relative=/^\/shop\/(assets|fonts)\//.test(url.pathname)||/^\/shop\/shirt-[\w-]+\.png$/.test(url.pathname)?url.pathname.slice(6):publicImages.has(url.pathname)?url.pathname.slice('/shop/'.length):'index.html';const file=path.resolve(root,relative);if(!file.startsWith(root+path.sep))throw Error('Invalid path');let bytes=await readFile(file);
 res.writeHead(200,{'Content-Type':file.endsWith('.js')?'text/javascript':file.endsWith('.css')?'text/css':file.endsWith('.jpg')?'image/jpeg':file.endsWith('.png')?'image/png':file.endsWith('.ttf')?'font/ttf':file.endsWith('.glb')?'model/gltf-binary':'text/html','Cache-Control':'no-store'});res.end(bytes);
 }catch{res.writeHead(500);res.end('Preview unavailable');}});
// The layout tests start their own disposable loopback fixture on an ephemeral port.
export {server};
if(process.argv[1]&&path.resolve(process.argv[1])===fileURLToPath(import.meta.url)){
  server.listen(port,'127.0.0.1',()=>console.log('Synthetic storefront preview: http://127.0.0.1:'+server.address().port+'/shop/'));
}
