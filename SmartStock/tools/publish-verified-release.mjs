import {spawn} from 'node:child_process';
import {readFile,stat} from 'node:fs/promises';
import {join,resolve} from 'node:path';
import {retainPublished} from './local-release-retention.mjs';
import {retainUpdate} from './hosted-release-retention.mjs';
import {fileURLToPath,pathToFileURL} from 'node:url';
import {fileHash,publishInstaller} from './publish-installer.mjs';
import {verifyAppUpdate,verifyHostedModelCatalogue} from './verify-app-update.mjs';

export async function publishAfterChecks(stageArtifact,acceptUpdate,publishMetadata) {
  const [staged,accepted]=await Promise.allSettled([stageArtifact(),acceptUpdate()]);
  if(accepted.status==='rejected'&&staged.status==='rejected')
    throw new AggregateError([accepted.reason,staged.reason], 'Windows acceptance and hosted artifact verification both failed');
  if(accepted.status==='rejected')throw accepted.reason;
  if(staged.status==='rejected')throw staged.reason;
  return publishMetadata(staged.value);
}

function runAcceptance(artifact,version,{fixture,runDirectory}) {
  const script=fileURLToPath(new URL('accept-windows-update.ps1',import.meta.url));
  const env={...process.env};
  delete env.SUPABASE_URL;
  delete env.SUPABASE_SECRET_KEY;
  delete env.SMARTSTOCK_INSTALLER_PUBLISH_KEY;
  // Windows PowerShell must discover its own modules when launched from PowerShell 7.
  for(const key of Object.keys(env))if(key.toLowerCase()==='psmodulepath')delete env[key];
  return new Promise((resolve,reject)=>{
    const child=spawn('powershell.exe',['-NoProfile','-NonInteractive','-ExecutionPolicy','Bypass',
      '-File',script,'-Artifact',artifact,'-Version',version,'-Fixture',fixture,'-RunDirectory',runDirectory],
    {env,stdio:'inherit',windowsHide:true});
    child.once('error',reject);
    child.once('exit',code=>code===0?resolve():reject(Error('Isolated Windows acceptance failed')));
  });
}

async function main([artifact,version,build,kind,notes,encodedOptions]) {
  if(!['update','studio'].includes(kind))throw Error('Choose update or studio');
  const options=encodedOptions?JSON.parse(Buffer.from(encodedOptions,'base64').toString('utf8')):{};
  const acceptance=options.fixture||options.runDirectory;
  if(acceptance&&(kind!=='update'||!options.fixture||!options.runDirectory))
    throw Error('Supply the fixture and run directory together for Windows app acceptance');
  const url=process.env.SUPABASE_URL,key=process.env.SUPABASE_SECRET_KEY;
  if(!url?.startsWith('https://')||!key)throw Error('Protected server publisher configuration is required');
  const releaseNotes=await readFile(notes,'utf8');
  if(kind==='update')await verifyAppUpdate(artifact,version);
  const expectedHash=acceptance?await fileHash(artifact):null;

  await publishAfterChecks(async()=>{
    if(kind==='update')await verifyHostedModelCatalogue(options.buildDirectory);
    return publishInstaller({artifact,version,buildNumber:Number(build),platform:'windows',kind,
      endpoint:process.env.SMARTSTOCK_INSTALLER_PORTAL_URL||'https://downloads.deckers.gy',secret:process.env.SMARTSTOCK_INSTALLER_PUBLISH_KEY});
  },async()=>{
    if(acceptance)await runAcceptance(artifact,version,options);
  },async manifest=>{
    if((expectedHash&&expectedHash!==manifest.sha256)||(await stat(artifact)).size!==manifest.size||
        await fileHash(artifact)!==manifest.sha256)
      throw Error('The local artifact changed after staging');
    const row={version,build_number:Number(build),platform:'windows',artifact_bucket:'r2:smartstock-updates',artifact_path:manifest.key,
      sha256:manifest.sha256,file_size_bytes:manifest.size,release_notes:releaseNotes,required:false,published:true,published_at:new Date().toISOString()};
    const headers={apikey:key,'Content-Type':'application/json','Prefer':'return=representation','User-Agent':'SmartStockReleasePublisher/1.0'};
    if(!key.startsWith('sb_secret_'))headers.Authorization=`Bearer ${key}`;
    const response=await fetch(`${url.replace(/\/$/,'')}/rest/v1/app_releases`,{method:'POST',headers,body:JSON.stringify(row)});
    if(!response.ok)throw Error(`Verified artifact is staged, but metadata publication failed (HTTP ${response.status})`);
    const result=await response.json();
    if(result.length!==1||result[0].artifact_path!==manifest.key||result[0].sha256!==manifest.sha256||
        Number(result[0].file_size_bytes)!==manifest.size||result[0].version!==version||
        Number(result[0].build_number)!==Number(build)||result[0].published!==true)
      throw Error('Published release did not match verified artifact');
    console.log(`Published ${kind} ${version}: ${manifest.size} bytes, SHA-256 ${manifest.sha256}`);
    await retainUpdate(row);
    if (process.env.LOCALAPPDATA) {
      try {
        await retainPublished(join(process.env.LOCALAPPDATA,'SmartStock'),kind,version,artifact,manifest.sha256);
      } catch (error) {
        console.warn('Published successfully. Local retention stopped:',error.message);
      }
    }
  });
}

if(process.argv[1]&&import.meta.url===pathToFileURL(resolve(process.argv[1])).href)
  main(process.argv.slice(2)).catch(error=>{
    console.error(error.message);
    for(const cause of error.errors||[])console.error(cause.message);
    process.exitCode=1;
  });
