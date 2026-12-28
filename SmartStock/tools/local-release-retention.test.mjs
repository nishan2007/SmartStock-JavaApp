import assert from 'node:assert/strict';
import {test} from 'node:test';
import {mkdtemp, mkdir, writeFile, rm, access, symlink} from 'node:fs/promises';
import {join} from 'node:path';
import {tmpdir} from 'node:os';
import {retainPublished} from './local-release-retention.mjs';
import {fileHash} from './publish-installer.mjs';

async function fixture(t) {
  const root = await mkdtemp(join(tmpdir(),'retention-'));
  t.after(() => rm(root,{recursive:true,force:true}));
  async function publish(n,kind='update',base='release-runs') {
    const version = '1.1.'+n;
    const run = join(root,base,version+'-'+'a'.repeat(32));
    const dir = join(run,'release');
    await mkdir(dir,{recursive:true});
    const file = join(dir,kind==='update' ? 'smartstock-windows-'+version+'.zip'
      : 'SmartStudio-update-'+version+'.exe');
    await writeFile(file,version);
    await retainPublished(root,kind,version,file,await fileHash(file));
    return {run,file};
  }
  return {root,publish};
}

test('keep two numeric versions per channel and ignore external archives and links',async t=>{
  const {root,publish}=await fixture(t);
  const old=await publish(9);
  const studio=await publish(9,'studio');
  const archive=await publish(8,'update','archives');
  const dir=join(old.run,'maven');
  await mkdir(dir);
  await writeFile(join(dir,'app.jar'),'build');
  await writeFile(join(dir,'test.log'),'evidence');
  await mkdir(join(root,'outside'));
  await writeFile(join(root,'outside','app.jar'),'protected');
  await symlink(join(root,'outside'),join(dir,'link'),'junction');
  const previous=await publish(10);
  await access(old.file);
  const current=await publish(11);
  await assert.rejects(access(old.file),{code:'ENOENT'});
  await assert.rejects(access(join(dir,'app.jar')),{code:'ENOENT'});
  for(const f of [studio.file,archive.file,previous.file,current.file,join(dir,'test.log'),
    join(root,'outside','app.jar')]) await access(f);
});

test('stop if the previous package changed',async t=>{
  const {publish}=await fixture(t);
  const old=await publish(1);
  const previous=await publish(2);
  await writeFile(previous.file,'changed');
  await assert.rejects(publish(3),/Changed package/);
  await access(old.file);
});
