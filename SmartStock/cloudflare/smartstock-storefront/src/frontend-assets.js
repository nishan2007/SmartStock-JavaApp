const scriptRef=/src="(\/shop\/assets\/index-[\w-]+\.js)"/;
const styleRef=/href="(\/shop\/assets\/index-[\w-]+\.css)"/;

/** Keep frontend updates independent of the installed store application's bundle. */
export function withFrontendAssets(gateway,scriptPath,stylePath){
 if(!/^\/shop\/assets\/index-[\w-]+\.js$/.test(scriptPath))throw new Error('Invalid frontend script path');
 if(stylePath!==undefined&&!/^\/shop\/assets\/index-[\w-]+\.css$/.test(stylePath))throw new Error('Invalid frontend stylesheet path');
 // Older deployment wrappers supply only the JS path. Resolve its companion CSS
 // from the same static build, never from a store page or a customer request.
 async function stylesheet(request,assets){
  if(stylePath)return stylePath;
  if(!assets)return null;
  try{
   const published=await assets.fetch(new Request(new URL('/shop/',request.url)));
   if(!published.ok)return null;
   const shell=await published.text();
   return scriptRef.exec(shell)?.[1]===scriptPath?styleRef.exec(shell)?.[1]:null;
  }catch{return null;}
 }
 return {async fetch(request,env,ctx){
  const url=new URL(request.url),read=request.method==='GET'||request.method==='HEAD';
  if(url.hostname==='upload.deckers.gy')return gateway.fetch(request,env,ctx);
  if(read&&(url.pathname.startsWith('/shop/assets/')||url.pathname.startsWith('/shop/fonts/')||/^\/shop\/shirt-[^/]+\.png$/.test(url.pathname))){
   const asset=await env.FRONTEND_ASSETS.fetch(request);if(asset.status!==404)return asset;
  }
  let response=await gateway.fetch(request,env,ctx);
  const page=url.pathname==='/shop/'||/^\/shop\/(?:services|projects|products)(?:\/|$)/.test(url.pathname)||/^\/shop\/(?:business|about|made|stores)\/?$/.test(url.pathname);
  const useShell=response.status>=500&&request.method==='GET'&&page&&(request.headers.get('Accept')||'').includes('text/html');
  if(useShell){
   response=await env.FRONTEND_ASSETS.fetch(new Request(new URL('/shop/',request.url)));
  }
  if((response.headers.get('content-type')||'').includes('text/html')&&page){
   let body=await response.text();
   const hasStyle=styleRef.test(body);
   if(!useShell&&scriptRef.test(body)){
    const css=hasStyle?await stylesheet(request,env.FRONTEND_ASSETS):null;
    // Keep the installed bundle intact if the published pair cannot be verified.
    if(!hasStyle||css)body=body.replace(scriptRef,'src="'+scriptPath+'"');
    if(css)body=body.replace(styleRef,'href="'+css+'"');
   }
   const headers=new Headers(response.headers);headers.delete('content-length');headers.delete('etag');headers.set('Cache-Control','no-store');
   return new Response(body,{status:response.status,headers});
  }
  return response;
 }};
}
