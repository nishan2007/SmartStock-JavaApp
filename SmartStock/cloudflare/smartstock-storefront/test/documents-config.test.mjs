import {test} from 'node:test';
import assert from 'node:assert/strict';
import {mkdtempSync,readFileSync,rmSync,writeFileSync} from 'node:fs';
import {tmpdir} from 'node:os';
import path from 'node:path';
import {spawnSync} from 'node:child_process';
import {instanceId} from './origin-fixture.mjs';

test('production upload preflight requires a matching domain, private binding, migration and two distinct registered stores',()=>{
  const base=path.resolve(import.meta.dirname,'..');
  const config=JSON.parse(readFileSync(path.join(base,'wrangler.production.jsonc'),'utf8').replace(/^\s*\/\/.*$/gm,''));
  assert.equal(config.vars.DOCUMENT_UPLOADS,'false');
  assert.equal(config.vars.CUSTOMER_ACCOUNTS,'false');
  const dir=mkdtempSync(path.join(tmpdir(),'deckers-config-test-'));
  const candidate=path.join(dir,'synthetic.json');
  const accepts=mutate=>{
    const testConfig=structuredClone(config);mutate(testConfig);
    writeFileSync(candidate,JSON.stringify(testConfig));
    const result=spawnSync(process.execPath,[path.join(base,'tools/check-production-config.mjs'),candidate],{encoding:'utf8'});
    if(result.error)throw result.error;
    return result.status===0;
  };
  try{
    config.vars.ORIGINS_JSON=JSON.stringify([5,8].map(storeId=>({storeId,instanceId:instanceId(storeId),url:'https://store-'+storeId+'.example.invalid'})));
    assert.ok(accepts(()=>{}));
    Object.assign(config.vars,{DOCUMENT_UPLOADS:'true',CUSTOMER_ACCOUNTS:'true',SKELDON_STORE_ID:'8',ROSE_HALL_STORE_ID:'5'});
    config.routes.push({custom_domain:true,pattern:'upload.deckers.gy'});
    config.r2_buckets=[{binding:'UPLOADS',bucket_name:'synthetic-private'}];
    assert.ok(accepts(()=>{}));
    for(const breakConfig of [
      c=>c.routes.pop(),c=>c.r2_buckets.pop(),c=>c.r2_buckets[0].bucket_name='deckers-uploads-dev',
      c=>c.migrations.pop(),c=>c.vars.CUSTOMER_ACCOUNTS='false',c=>c.vars.SKELDON_STORE_ID='5',
      c=>c.vars.ROSE_HALL_STORE_ID='9',c=>c.vars.BROWSE_ONLY='false'
    ])assert.equal(accepts(breakConfig),false);
  }finally{
    rmSync(candidate,{force:true});
    if(path.dirname(dir)===path.resolve(tmpdir())&&/^deckers-config-test-[a-zA-Z0-9]{6}$/.test(path.basename(dir)))
      rmSync(dir,{recursive:true,force:true});
  }
});
