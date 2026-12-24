import test from 'node:test';
import assert from 'node:assert/strict';
import {mkdtempSync,writeFileSync,readFileSync,unlinkSync,rmdirSync} from 'node:fs';
import {tmpdir} from 'node:os';
import {join} from 'node:path';
import {createServer} from 'node:https';
import {execFileSync} from 'node:child_process';
import {createHash,X509Certificate} from 'node:crypto';
import {once} from 'node:events';
import {fileURLToPath} from 'node:url';

test('Windows pairing, local disable switch and denied private reads',{skip:process.platform!=='win32'},async()=>{
  const home=mkdtempSync(join(tmpdir(),'DeckersTest-'));
  const before=process.env.LOCALAPPDATA;
  process.env.LOCALAPPDATA=home;
  const root=join(home,'DeckersSocial');
  const certFile=join(home,'server.cer');
  const {call}=await import('./bridge.mjs');
  process.env.PSModulePath=join(process.env.SystemRoot,'System32','WindowsPowerShell','v1.0','Modules');
  const control=(...args)=>execFileSync('powershell.exe',['-NoProfile','-NonInteractive','-File',
    fileURLToPath(new URL('Control.ps1',import.meta.url)),...args],{windowsHide:true,stdio:'pipe'});
  let server;
  try{
    const pem=execFileSync(join(process.env.ProgramFiles,'Git','usr','bin','openssl.exe'),
      ['req','-x509','-newkey','rsa:2048','-nodes','-keyout','-','-out','-','-days','1','-subj','/CN=fixture'],
      {encoding:'utf8',stdio:'pipe'});
    const cert=pem.slice(pem.indexOf('-----BEGIN CERTIFICATE-----'));
    writeFileSync(certFile,new X509Certificate(cert).raw);
    let allow=true;
    server=createServer({key:pem,cert},(req,res)=>{
      const grant=readFileSync(join(root,'approval-1.properties'),'ascii');
      const digest=createHash('sha256').update(req.headers['x-smartstock-device']||'').digest('hex');
      if(!allow || req.url!=='/v1/social/read' || !grant.includes('sha256='+digest)){
        res.writeHead(403);res.end('{}');return;
      }
      res.end(JSON.stringify({success:true,data:{locationId:1,checkedAt:new Date().toISOString(),items:[]}}));
    });
    server.listen(0,'127.0.0.1');
    await once(server,'listening');
    control('Pair','-Branch','1','-Server','127.0.0.1','-Port',String(server.address().port),'-Certificate',certFile);
    const query=()=>call('catalog_search',{branch:1,query:'mug'});
    assert.equal((await query()).source,'SmartStock LAN');
    control('Disable');
    await assert.rejects(query(),/Disabled/);
    control('Enable');
    allow=false;
    await assert.rejects(query(),/Unavailable/);
    control('Unpair','-Branch','1');
    assert.equal((await call('bridge_status',{}))[0].paired,false);
  }finally{
    server?.close();
    process.env.LOCALAPPDATA=before;
    for(const file of [certFile,...['branch-1.json','approval-1.properties','disabled'].map(f=>join(root,f))]){
      try{unlinkSync(file)}catch(e){if(e.code!=='ENOENT')throw e}
    }
    try{rmdirSync(root)}catch(e){if(e.code!=='ENOENT')throw e}
    rmdirSync(home);
  }
});
