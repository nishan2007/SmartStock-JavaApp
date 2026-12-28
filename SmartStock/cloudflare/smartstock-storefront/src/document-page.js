import {uploadScript} from './upload-client.js';
import {uploadIcons} from './upload-icons.js';
const login='https://www.deckers.gy/shop/?upload=1#login';
const icon=(path,size=20)=>'<svg width="'+size+'" height="'+size+'" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="'+path+'"/></svg>';
const arrow=icon('M12 16V3m-6 6 6-6 6 6M4 15v4a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-4',32);
const html='<!doctype html><html lang="en"><head><meta charset="utf-8">'+
'<meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover"><title>Send files to Deckers</title>'+
'<meta name="theme-color" content="#ffffff"><meta name="apple-mobile-web-app-capable" content="yes">'+
'<link rel="apple-touch-icon" href="/icon-180.png"><link rel="icon" href="/icon-192.png"><link rel="manifest" href="/upload.webmanifest">'+
'<link rel="stylesheet" href="/upload.css"><script src="/upload.js" defer></script></head><body>'+
'<header><div><a class="brand" href="https://www.deckers.gy/shop/"><img src="/icon-180.png" width="36" height="36" alt="">DECKERS</a>'+
'<span id="identity"></span><button id="exit" hidden>Exit</button></div></header>'+
'<main><div id="welcome" class="box"><div class="symbol">'+arrow+'</div><h1>Send files to Deckers</h1>'+
'<p id="start" role="status">Checking your upload link…</p><a class="primary" href="'+login+'">Sign in to Deckers</a>'+
'<p>Visiting a store? Scan the QR code at the counter to upload as a guest.</p></div>'+
'<section id="workspace" hidden><h1>Send files to a store</h1><p class="lead">Upload documents, photos or artwork for the team at your chosen location.</p>'+
'<div id="resume" class="box" hidden><strong>Continue your previous upload</strong><p id="resumeText"></p><button id="discard">Start over</button></div>'+
'<form id="transfer"><div class="stack"><fieldset class="box" id="destination"><legend><span>1</span><strong id="storePrompt">Choose a store</strong></legend>'+
'<div id="stores"></div><div id="guest" hidden><label>Your name<input autocomplete="name" maxlength="150" id="name"></label>'+
'<label>Phone <small>(optional)</small><input type="tel" autocomplete="tel" maxlength="32" id="phone"></label></div></fieldset>'+
'<fieldset class="box" id="files"><legend><span>2</span>Add files</legend>'+
'<div id="drop"><div class="symbol">'+arrow+'</div><strong id="hint">Drop files here or choose from your device</strong>'+
'<small>2 GB per file · 3 GB total · Up to 100 files</small>'+
'<div class="actions"><button type="button" id="choose">'+icon('M3 6a2 2 0 0 1 2-2h5l2 3h7a2 2 0 0 1 2 2v9a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2Z')+'Choose files</button>'+
'<button type="button" id="photos">'+icon('M3 3h18v18H3zM3 17l6-6 4 4 3-3 5 5M15 8h.01')+'Photos</button>'+
'<button type="button" id="camera">'+icon('M3 7h4l2-3h6l2 3h4v13H3zM16 13a4 4 0 1 1-8 0 4 4 0 1 1 8 0')+'Camera</button></div>'+
'<input hidden id="pick" type="file" multiple><input hidden id="gallery" type="file" multiple accept="image/*,video/*">'+
'<input hidden id="take" type="file" accept="image/*" capture="environment"></div>'+
'<ul id="list"></ul><details><summary>Supported files</summary><p id="formats"></p></details></fieldset>'+
'<fieldset class="box" id="instructions"><legend><span>3</span>Instructions <small>(optional)</small></legend>'+
'<textarea id="notes" rows="4" maxlength="2000" aria-label="Instructions" placeholder="For example, print two colour copies on A4 and one black-and-white copy."></textarea>'+
'<small id="counter">0 / 2,000</small></fieldset></div>'+
'<aside class="box"><h2>Review and send</h2><dl><dt>Destination</dt><dd id="storeName">Choose a store</dd><dt>Files</dt><dd id="count">0</dd>'+
'<dt>Total size</dt><dd id="size">0 B</dd></dl><p class="notice">'+icon('M12 7v5l3 2M22 12a10 10 0 1 1-20 0 10 10 0 1 1 20 0')+
'<span>Files are deleted after <b>14 days</b> unless staff save or archive them.</span></p>'+
'<div id="progress" hidden><progress id="bar" max="1"></progress><p id="status" role="status"></p></div>'+
'<p id="error" role="alert" hidden></p><a href="'+login+'" id="again" hidden>Sign in again</a>'+
'<button type="submit" class="primary" id="submit">Send files '+icon('M4 12h16m-7-7 7 7-7 7')+'</button>'+
'<button type="button" id="pause" hidden>Pause</button><p id="stay">Keep this page open while your files upload.</p></aside></form></section>'+
'<section class="box" id="done" hidden><div class="symbol">'+icon('M5 12l4 4 10-10',32)+'</div><h1 tabindex="-1" id="success">Files received</h1>'+
'<p>Keep this reference for your visit to the store.</p><strong id="reference"></strong><dl id="receipt"></dl>'+
'<p>Files are deleted at expiry unless staff save or archive them.</p>'+
'<div class="actions"><button id="copy">Copy receipt</button><button id="print">Print</button><button id="another">Send more files</button>'+
'<a id="return" href="https://www.deckers.gy/shop/#account" hidden>Return to my account</a></div></section>'+
'</main></body></html>';

const css=String.raw`
:root{font:16px/1.5 Inter,-apple-system,BlinkMacSystemFont,"Segoe UI",sans-serif;color:#0f172a;background:#f1f5f9;--orange:#ff5b00;--muted:#475569;--line:#dbe2eb}
*{box-sizing:border-box}
body,h1,h2,p,ul,fieldset,dl,dd{margin:0}
[hidden]{display:none!important}
a{color:inherit}
body{padding-bottom:calc(40px + env(safe-area-inset-bottom))}
button,.primary{cursor:pointer;display:inline-flex;align-items:center;justify-content:center;gap:7px;min-height:44px;padding:10px 15px;background:white;color:#0f172a;border:1px solid var(--line);border-radius:11px;font:inherit;font-size:14px;font-weight:650;text-decoration:none}
button:disabled{cursor:wait;opacity:.6}
button:hover:not(:disabled){border-color:#0f172a}
:focus-visible{outline:3px solid #7022a8;outline-offset:3px}
.primary{background:var(--orange);min-height:50px;font-size:16px;border:0;color:#151a23;font-weight:750}
.primary:hover:not(:disabled){background:#ff782f}
header{background:white;border-bottom:1px solid var(--line);padding-top:env(safe-area-inset-top)}
header>div,main{width:min(1110px,92vw);margin:auto}
header>div,.brand,.actions,.file,legend,.notice{display:flex;align-items:center;gap:12px}
header>div{min-height:76px}
header button{border:none;white-space:nowrap}
#return{display:block;width:100%;padding:12px;font-size:14px;font-weight:600}
.brand{font-size:22px;letter-spacing:-1.1px;font-weight:900;text-decoration:none;gap:9px}
.brand img{border-radius:10px}
#identity{margin-left:auto;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;color:var(--muted);font-size:14px}
main{padding:42px 0}
h1{font-size:clamp(29px,4vw,42px);letter-spacing:-.05em;line-height:1.2}
h2,legend{font-size:20px;font-weight:700;letter-spacing:-.035em}
.lead{margin:8px 0 28px}
small,p{color:var(--muted)}
small{font-size:13px;font-weight:400;letter-spacing:0}
form{display:grid;grid-template-columns:minmax(0,2fr) minmax(300px,1fr);gap:24px;align-items:start}
.stack{display:grid;gap:18px;min-width:0}
.box{border:1px solid var(--line);background:white;border-radius:20px;padding:26px;min-width:0;box-shadow:0 3px 7px #0f172a04}
legend{float:left;width:100%;padding:0;margin-bottom:18px;flex-wrap:wrap;gap:9px}
legend+*{clear:both}
legend span{border-radius:50%;background:#fff0e7;color:#a73600;width:28px;height:28px;display:grid;place-items:center;font-size:15px}
#stores,#guest{display:grid;grid-template-columns:repeat(auto-fit,minmax(min(220px,100%),1fr));gap:12px}
#stores label{display:flex;gap:12px;align-items:start;padding:16px;border:1.5px solid #cbd5e1;border-radius:13px;cursor:pointer;font-size:17px;font-weight:650;overflow-wrap:anywhere}
#stores input{margin:3px 0 0;accent-color:#ba3c00;width:18px;height:18px;flex-shrink:0}
#stores small{display:block;margin-top:4px}
#stores label:has(:checked){border-color:var(--orange);background:#fff7f2;box-shadow:0 0 0 1px var(--orange)}
#guest{margin-top:15px}
#guest input,textarea{display:block;width:100%;padding:12px;font:inherit;border:1px solid #cbd5e1;border-radius:10px;resize:vertical}
#counter{float:right;margin-top:5px}
#drop{border:2px dashed #cbd5e1;border-radius:15px;text-align:center;background:#f8fafc;padding:24px 12px}
#drop.drag{border-color:var(--orange);background:#fff5ed}
.symbol{background:#ffebdf;color:#b73e00;display:grid;place-items:center;width:56px;height:56px;border-radius:17px;margin:0 auto 14px}
#drop small,#drop strong{display:block;margin-top:4px}
.actions{flex-wrap:wrap;justify-content:center;gap:8px;margin-top:19px}
#choose{background:#0f172a;color:white}
details{margin-top:14px;font-size:14px;color:var(--muted)}
summary{cursor:pointer}
details p{margin:8px 0}
ul{list-style:none;padding:0}
.file{padding:14px 0;border-bottom:1px solid var(--line)}
.file>div{flex:1;min-width:0}
.file b{display:block;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;font-size:14px}
.file img,.file>span{width:48px;height:48px;object-fit:cover;border-radius:9px;background:#f1f5f9;display:grid;place-items:center;font-size:11px;font-weight:700}
.file button{border:0;font-size:19px}
aside{position:sticky;top:20px}
dl{display:grid;grid-template-columns:auto 1fr;gap:16px;margin:20px 0;border-top:1px solid var(--line);padding-top:20px;font-size:15px}
dt{color:var(--muted);text-align:left}
dd{text-align:right;font-weight:600;overflow-wrap:anywhere}
.notice{align-items:start;background:#f1f5f9;padding:15px;border-radius:12px;font-size:14px;gap:10px}
.notice svg{flex-shrink:0}
#submit,#pause{width:100%;margin-top:18px}
#stay{text-align:center;font-size:13px;margin-top:12px}
#progress,#error{font-size:14px;margin-top:15px}
progress{display:block;accent-color:#c34500;width:100%;height:10px}
#error{color:#ad2418}
#welcome,#done{max-width:590px;margin:5vh auto;text-align:center;padding:36px}
#welcome p,#done p{margin:19px auto}
#welcome h1,#done h1{font-size:32px}
#reference{font:600 15px monospace;overflow-wrap:anywhere}
#resume{margin-bottom:20px}
#resume p{margin:8px 0;overflow-wrap:anywhere}
#done .symbol{background:#d8f6de;color:#13692a}
@media(max-width:850px){form{grid-template-columns:minmax(0,1fr);gap:16px}aside{position:static}main{padding:26px 0}.box,#welcome,#done{padding:19px}header>div{min-height:64px}.brand{font-size:18px}.brand img{width:30px;height:30px}.lead{font-size:15px;margin-bottom:20px}}
@media(max-width:510px){#stores{grid-template-columns:1fr}#drop{padding:18px 10px}.actions button{flex:1;white-space:nowrap;padding:8px}#choose{flex-basis:100%}#identity{font-size:12px}#exit{padding:6px}.box{border-radius:16px}#done .actions{flex-direction:column}#done .actions button{width:100%}}
@media print{header button,#identity,#done .actions{display:none}body{background:white}}
`;
export function uploadAsset(path,method){
  const manifest={id:'/',name:'Deckers Upload',short_name:'Deckers Upload',scope:'/',start_url:'/',display:'standalone',
    theme_color:'#ffffff',background_color:'#f1f5f9',icons:[192,512].map(n=>({src:'/icon-'+n+'.png',type:'image/png',sizes:n+'x'+n,purpose:'any maskable'}))};
  const files=new Map([['/',['text/html; charset=utf-8',html]],['/upload.css',['text/css',css]],['/upload.js',['text/javascript; charset=utf-8',uploadScript]],
    ['/upload.webmanifest',['application/manifest+json',JSON.stringify(manifest)]]]);
  const match=/^\/icon-(180|192|512)\.png$/.exec(path);
  const file=match?['image/png',Uint8Array.from(atob(uploadIcons[match[1]]),c=>c.charCodeAt(0))]:files.get(path);
  if(!file)return new Response('Not found',{status:404});
  return new Response(method==='HEAD'?null:file[1],{headers:{'Content-Type':file[0],'Cache-Control':'no-store','Referrer-Policy':'no-referrer',
    'X-Content-Type-Options':'nosniff','Permissions-Policy':'camera=(self), microphone=(), geolocation=()',
    'Content-Security-Policy':"default-src 'none'; script-src 'self'; style-src 'self'; manifest-src 'self'; img-src 'self' blob:; connect-src 'self'; object-src 'none'; base-uri 'none'; frame-ancestors 'none'; form-action 'none'"}});
}
