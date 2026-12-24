/**
 * Loopback-only, read-only review of the built storefront. No API is proxied.
 * Start from website with node test/real-catalog-preview.mjs [--with-store-stock].
 */
import {createServer} from 'node:http';
import {readFile} from 'node:fs/promises';
import {extname,resolve} from 'node:path';
import {fileURLToPath} from 'node:url';
import {imageReader,loadPreview} from './real-catalog.mjs';

const bundle=new URL('../../src/storefront-web/',import.meta.url);
const types={'.html':'text/html; charset=utf-8','.js':'text/javascript; charset=utf-8','.css':'text/css; charset=utf-8',
  '.jpg':'image/jpeg','.png':'image/png','.webp':'image/webp','.glb':'model/gltf-binary','.ttf':'font/ttf',
  '.woff2':'font/woff2','.svg':'image/svg+xml','.ico':'image/x-icon'};
const security={
  'Cache-Control':'private, no-store','Cross-Origin-Resource-Policy':'same-origin',
  'X-Content-Type-Options':'nosniff','X-Robots-Tag':'noindex, nofollow, noarchive',
  'Referrer-Policy':'no-referrer','X-Frame-Options':'DENY',
  'Content-Security-Policy':"default-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data: blob:; worker-src 'self' blob:; object-src 'none'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'"
};

async function assets(){
  const {assets}=JSON.parse(await readFile(new URL('bundle-manifest.json',bundle),'utf8'));
  return new Set(Object.keys(assets).filter(k=>/^[a-zA-Z0-9_./-]+$/.test(k)&&!k.startsWith('/')&&!k.includes('..')&&types[extname(k)]));
}

export async function previewServer(data,readImage=imageReader(data.images)){
  let files=await assets();
  const stores=JSON.stringify({stores:data.stores});
  const catalogs=new Map([...data.catalogs].map(([id,cat])=>[id,JSON.stringify(cat)]));
  return createServer(async(req,res)=>{
    const send=(status,type,body='')=>{
      res.writeHead(status,{...security,'Content-Type':type});
      res.end(req.method==='HEAD'?undefined:body);
    };
    const json=(status,body)=>send(status,'application/json; charset=utf-8',body);
    const deny=(status=403)=>json(status,'{"message":"This local preview is read-only."}');
    try{
      const host='127.0.0.1:'+req.socket.localPort,origin='http://'+host;
      if(req.headers.host!==host||!req.url.startsWith('/')||req.url.startsWith('//')||
        (req.headers.origin&&req.headers.origin!==origin)||
        (req.headers['sec-fetch-site']&&!['same-origin','none'].includes(req.headers['sec-fetch-site'])&&
          !(req.method==='GET'&&req.headers['sec-fetch-dest']==='document')))return deny();
      const url=new URL(req.url,origin);
      if(url.origin!==origin)return deny();
      const path=url.pathname;
      if(path.startsWith('/shop/api/')){
        if(!['/shop/api/v1/stores','/shop/api/v1/catalog'].includes(path))return deny();
        if(req.method!=='POST'||url.search||req.headers.origin!==origin||
          req.headers['x-storefront-request']!=='same-origin'||req.headers['content-type']?.split(';')[0]!=='application/json')return deny();
        let body='';
        for await(const chunk of req){
          body+=chunk;
          if(body.length>128)return deny(413);
        }
        let value;
        try{value=JSON.parse(body);}catch{return deny(400);}
        if(!value||Array.isArray(value)||typeof value!=='object')return deny(400);
        if(path.endsWith('/stores'))return Object.keys(value).length===0?json(200,stores):deny(400);
        if(Object.keys(value).length!==1||!catalogs.has(value.storeId))return deny(404);
        return json(200,catalogs.get(value.storeId));
      }
      if(!['GET','HEAD'].includes(req.method))return deny(405);
      if(path==='/shop/image'){
        const picture=await readImage(url.searchParams);
        return picture?send(200,picture.type,picture.bytes):send(404,'text/plain');
      }
      if(path==='/'||path==='/shop'){
        res.writeHead(302,{...security,Location:'/shop/'});
        return res.end();
      }
      if(!path.startsWith('/shop/'))return deny(404);
      const route=path.slice('/shop/'.length);
      const page=/^(?:index\.html|business|about|services(?:\/[\w-]+)?|(?:products|projects)\/[12]\/[\w-]+)?\/?$/.test(route);
      if(page)files=await assets(); // permit a new local build without re-reading stock
      const name=page?'index.html':route;
      if(!files.has(name))return deny(404);
      return send(200,types[extname(name)],await readFile(new URL(name,bundle)));
    }catch{
      if(!res.headersSent)send(502,'text/plain','Preview resource unavailable.');
      else res.end();
    }
  });
}

if(process.argv[1]&&resolve(process.argv[1])===fileURLToPath(import.meta.url)){
  const port=Number(process.env.STOREFRONT_PREVIEW_PORT||5194);
  if(!Number.isInteger(port)||port<1024||port>65535)throw Error('Choose a valid loopback preview port.');
  const sharedStock=process.argv.includes('--shared-stock');
  let coverage;
  if(process.argv.includes('--checked-catalog')){
    if(!sharedStock||process.stdin.isTTY)throw Error('Pipe a verified catalogue reconciliation with --shared-stock.');
    let input='';
    for await(const chunk of process.stdin.setEncoding('utf8')){
      input+=chunk;
      if(input.length>2_000_000)throw Error('Branch review input too large.');
    }
    coverage=JSON.parse(input);
  }
  const data=await loadPreview(sharedStock||process.argv.includes('--with-store-stock'),sharedStock,coverage);
  const server=await previewServer(data);
  server.listen(port,'127.0.0.1',()=>console.log('Read-only local review at http://127.0.0.1:'+port+'/shop/'));
}
