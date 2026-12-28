import {test} from 'node:test';
import assert from 'node:assert/strict';
import {retainUpdate,retainInstaller} from './hosted-release-retention.mjs';

function release(n,platform='windows',studio=false) {
  const version='1.1.'+n, sha256=String(n).padStart(64,'0');
  const filename=studio?(platform==='mac'?'SmartStudio-'+version+'-mac-arm64.dmg':'SmartStudio-update-'+version+'.exe'):
    'smartstock-'+platform+'-'+version+'.zip';
  return {release_id:n,version,platform,build_number:101000+n,published:true,sha256,
    artifact_path:(studio?'smartstudio/':platform==='mac'?'':'updates/')+[platform,version,sha256,filename].join('/'),
    artifact_bucket:'r2:smartstock-updates',file_size_bytes:n};
}

function fixture(rows) {
  const objects=rows.map(r=>({key:r.artifact_path,size:r.file_size_bytes}));
  const removed=[];
  const store=async()=>({list:async()=>objects,remove:async key=>{
    assert.ok(!rows.some(r=>r.artifact_path===key&&r.published));
    removed.push(key);
  }});
  async function query(filter,retire) {
    const matches=rows.filter(r=>r.published===(filter.published!=='eq.false') &&
      (!filter.artifact_path.startsWith('eq.')||filter.artifact_path==='eq.'+r.artifact_path));
    if (retire) for (const r of matches) {
      assert.ok(filter.release_id.includes(String(r.release_id)));
      r.published=false;
    }
    return matches;
  }
  return {objects,removed,store,query};
}

for (const platform of ['mac','windows']) for (const studio of [true,false]) {
  test('retire only previous '+platform+' '+(studio?'studio':'stock')+' releases',async()=>{
    const old=release(1,platform,studio), next=release(3,platform,studio);
    const f=fixture([old,{...old,release_id:12},next,release(2,platform,!studio),
      release(2,platform==='mac'?'windows':'mac',studio)]);
    f.objects.push({key:'models/catalogue-v1.json'},{key:release(2,platform,studio).artifact_path,size:2});
    await retainUpdate(next,f.query,f.store);
    assert.deepEqual(f.removed,[old.artifact_path]);
    assert.equal(next.published,true);
  });
}

test('stale publication, missing object and size changes preserve the old feed',async()=>{
  const old=release(1),next=release(2);
  for (const rows of [[old,next,release(3)],[old],[old,next]]) {
    const f=fixture(rows);
    f.objects.at(-1).size=999;
    await assert.rejects(retainUpdate(next,f.query,f.store));
    assert.ok(old.published);
    assert.deepEqual(f.removed,[]);
  }
});

test('partial retirement blocks deletion and a failed R2 cleanup is retried',async()=>{
  const old=release(1),next=release(2);
  const f=fixture([old,next]);
  await assert.rejects(retainUpdate(next,(filter,patch)=>patch?[]:f.query(filter),f.store));
  assert.deepEqual(f.removed,[]);
  old.published=false;
  await retainUpdate(next,f.query,f.store);
  assert.deepEqual(f.removed,[old.artifact_path]);
});

test('installer selection must match and leaves other channels and newer builds intact',async()=>{
  const installer=n=>{
    const r=release(n),filename='setup.exe';
    return {filename,version:r.version,buildNumber:r.build_number,platform:r.platform,sha256:r.sha256,
      size:n,etag:'etag'+n,key:['installers','windows',r.version,r.sha256,filename].join('/')};
  };
  const old=installer(1),next=installer(2),removed=[];
  let live=old;
  const store=async()=>({manifest:async()=>live,remove:async key=>removed.push(key),
    list:async()=>[old,next,installer(3),{key:'models/catalogue-v1.json'},{key:'installers/latest/windows.json'}]});
  await assert.rejects(retainInstaller(next,store));
  assert.deepEqual(removed,[]);
  live=next;
  await retainInstaller(next,store);
  assert.deepEqual(removed,[old.key]);
});
