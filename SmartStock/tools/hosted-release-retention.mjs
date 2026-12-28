import {execFileSync} from 'node:child_process';
import {fileURLToPath, pathToFileURL} from 'node:url';
import {resolve} from 'node:path';
import {validArtifact} from '../cloudflare/smartstock-installer-portal/src/releases.js';

const bucket = 'smartstock-updates';
const reference = 'r2:' + bucket;

async function request(url, headers, method='GET', body) {
  const response = await fetch(url, {method, headers, body, redirect:'error', signal:AbortSignal.timeout(60000)});
  if (!response.ok) throw Error(`Hosted retention ${method} failed (HTTP ${response.status})`);
  return response;
}

async function storage() {
  const cli = fileURLToPath(new URL('../cloudflare/smartstock-update-download/node_modules/wrangler/bin/wrangler.js', import.meta.url));
  const token = process.env.CLOUDFLARE_API_TOKEN || JSON.parse(execFileSync(process.execPath,
    [cli,'auth','token','--json'], {encoding:'utf8',stdio:['ignore','pipe','ignore'],
      env:Object.fromEntries(Object.entries(process.env).filter(([name])=>!name.startsWith('SUPABASE_')&&name!=='SMARTSTOCK_INSTALLER_PUBLISH_KEY'))})).token;
  if (!token) throw Error('Cloudflare release operator credentials missing');
  const headers = {Authorization:'Bearer '+token};
  const api = 'https://api.cloudflare.com/client/v4/';
  let account = process.env.CLOUDFLARE_ACCOUNT_ID;
  if (!account) {
    const {result} = await (await request(api+'zones?name=deckers.gy',headers)).json();
    if (result.length!==1) throw Error('Cannot identify release account');
    account = result[0].account.id;
  }
  if (!/^[a-f0-9]{32}$/.test(account)) throw Error('Invalid Cloudflare account');
  const url = api+'accounts/'+account+'/r2/buckets/'+bucket+'/objects';
  return {
    async list(prefix) {
      const {result,result_info} = await (await request(url+'?'+new URLSearchParams({prefix,per_page:1000}),headers)).json();
      if (!Array.isArray(result)||result.length>=1000||result_info?.cursor) throw Error('Incomplete R2 inventory');
      return result;
    },
    async manifest(platform) {
      return (await request(url+'/'+encodeURIComponent('installers/latest/'+platform+'.json'),headers)).json();
    },
    async remove(key) {
      const response = await request(url+'/'+encodeURIComponent(key),headers,'DELETE');
      if (response.status!==204 && (await response.json()).success!==true) throw Error('R2 deletion failed');
    }
  };
}

function feed() {
  const {SUPABASE_URL:url,SUPABASE_SECRET_KEY,SUPABASE_SERVICE_ROLE_KEY} = process.env;
  const key = SUPABASE_SECRET_KEY || SUPABASE_SERVICE_ROLE_KEY;
  if (!url?.startsWith('https://')||!key) throw Error('Release service credentials missing');
  const headers = {apikey:key,'Content-Type':'application/json',Prefer:'return=representation'};
  if (!key.startsWith('sb_secret_')) headers.Authorization='Bearer '+key;
  const endpoint = url.replace(/\/$/,'')+'/rest/v1/app_releases?';
  return async (filter,retire=false) => {
    const params = new URLSearchParams({select:'release_id,platform,version,build_number,artifact_bucket,artifact_path,sha256,file_size_bytes,published',
      published:'eq.true',...filter});
    const response = await request(endpoint+params,headers,retire?'PATCH':'GET',retire?'{"published":false}':undefined);
    const rows = await response.json();
    if (!Array.isArray(rows)||rows.length>=1000) throw Error('Incomplete release response');
    return rows;
  };
}

// Only recognize immutable update paths. In particular SmartStudio setup EXEs
// live beside its updates and are pinned independently by the installer portal.
function channel(row) {
  const {platform:p,version:v,sha256:h,artifact_path:k} = row;
  if (row.artifact_bucket!==reference || !['windows','mac','linux'].includes(p) ||
      !/^\d+\.\d+\.\d+$/.test(v) || !/^[a-f0-9]{64}$/.test(h) ||
      row.build_number!==v.split('.').reduce((n,s,i)=>n+Number(s)*[100000,1000,1][i],0)) return;
  const suffix = p+'/'+v+'/'+h+'/';
  const stock = suffix+'smartstock-'+p+'-'+v+'.zip';
  if (k===stock || k==='updates/'+stock) return 'stock';
  if (p==='windows' && k==='smartstudio/'+suffix+'SmartStudio-update-'+v+'.exe') return 'studio';
  if (p==='mac' && k==='smartstudio/'+suffix+'SmartStudio-'+v+'-mac-arm64.dmg') return 'studio';
}

export async function retainUpdate(next, query=feed(), store=storage) {
  const product = channel(next);
  if (!product || !next.published) throw Error('Unknown update channel');
  const rows = await query({platform:'eq.'+next.platform,artifact_bucket:'eq.'+reference,
    artifact_path:(product==='studio'?'like.':'not.like.')+'smartstudio/*'});
  const current = rows.find(r=>r.artifact_path===next.artifact_path);
  if (!current || channel(current)!==product || current.file_size_bytes!==next.file_size_bytes ||
      rows.some(r=>r.build_number>=next.build_number && r.artifact_path!==next.artifact_path))
    throw Error('Replacement is not the unique latest update');
  const previous = rows.filter(r=>r.platform===next.platform && r.build_number<next.build_number && channel(r)===product);
  const r2 = await store();
  const objects = await r2.list('');
  if (!objects.some(o=>o.key===next.artifact_path && o.size===next.file_size_bytes))
    throw Error('Verified replacement missing in R2');
  // Recover an interrupted cleanup only for an exact, already retired release.
  // Never infer publication from a staged filename alone.
  const leftovers = objects.filter(o=>!rows.some(r=>r.artifact_path===o.key) &&
    /^(updates\/|smartstudio\/)?(windows|mac|linux)\/\d+\.\d+\.\d+\/[a-f0-9]{64}\/[\w.-]+$/.test(o.key));
  for (const o of leftovers) {
    const filter = {artifact_path:'eq.'+o.key};
    const retired = await query({...filter,published:'eq.false'});
    if (retired.some(r=>!r.published && r.platform===next.platform && r.build_number<next.build_number &&
        r.file_size_bytes===o.size && channel(r)===product) && !(await query(filter)).length)
      await r2.remove(o.key);
  }
  for (const path of new Set(previous.map(r=>r.artifact_path))) {
    const old = previous.filter(r=>r.artifact_path===path);
    const ids = old.map(r=>r.release_id);
    if (!ids.every(Number.isSafeInteger)) throw Error('Invalid release IDs');
    const retired = await query({release_id:'in.('+ids.join(',')+')',artifact_path:'eq.'+path,
      artifact_bucket:'eq.'+reference,platform:'eq.'+next.platform,build_number:'lt.'+next.build_number},true);
    if (retired.length!==ids.length || retired.some(r=>r.published || !ids.includes(r.release_id)) ||
        (await query({artifact_path:'eq.'+path})).length) throw Error('Cannot confirm release retirement');
    await r2.remove(path);
    console.log('Removed superseded update:',path);
  }
}

export async function retainInstaller(next, store=storage) {
  if (!validArtifact(next)) throw Error('Invalid installer');
  const r2 = await store();
  const prefix = 'installers/'+next.platform+'/';
  const objects = await r2.list(prefix);
  const live = await r2.manifest(next.platform);
  if (!validArtifact(live)||live.key!==next.key||live.size!==next.size||
      !objects.some(o=>o.key===live.key && o.etag===live.etag && o.size===live.size))
    throw Error('Installer selection changed');
  for (const o of objects) {
    if (!o.key.startsWith(prefix)) continue;
    const [version,sha256,filename] = o.key.slice(prefix.length).split('/');
    const buildNumber = version.split('.').reduce((n,s,i)=>n+Number(s)*[100000,1000,1][i],0);
    if (buildNumber<live.buildNumber && validArtifact({version,sha256,filename,buildNumber,
      platform:live.platform,size:o.size,key:o.key})) await r2.remove(o.key);
  }
}

if (process.argv[1] && import.meta.url===pathToFileURL(resolve(process.argv[1])).href) {
  let input='';
  for await (const chunk of process.stdin) input+=chunk;
  await retainUpdate(JSON.parse(input));
}
