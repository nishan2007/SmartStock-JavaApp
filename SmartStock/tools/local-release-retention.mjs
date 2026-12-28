import {mkdir, readdir, readFile, realpath, unlink, writeFile} from 'node:fs/promises';
import {basename, dirname, join, relative, resolve, sep} from 'node:path';
import {fileHash} from './publish-installer.mjs';

const versionPattern = /^\d+\.\d+\.\d+$/;
const newestFirst = (a,b) => b.localeCompare(a,'en',{numeric:true});

// Only the local Windows build area is managed. Never follow a redirected path.
async function checkPath(root, file) {
  const rel = relative(root,file);
  if (!rel || rel.startsWith('..') || rel.includes(':') ||
      relative(file,await realpath(file)) !== '') throw Error('Unexpected release path: '+file);
}

function managed(root, kind, version, file) {
  const parts = relative(root,file).split(sep);
  const expected = kind === 'update' ? 'smartstock-windows-'+version+'.zip'
    : 'SmartStudio-update-'+version+'.exe';
  return basename(file) === expected &&
    /^(release-runs|quick-[\w.-]+|q\d+|sku-chooser-\d+(-final)?|studio-\d+\.\d+\.\d+)$/.test(parts[0]) &&
    parts.slice(1,-1).every(name => /^(runs|release|studio|studio-release|studio-update|fast|\d+\.\d+\.\d+-[a-f0-9]{32})$/.test(name));
}

// Leave application data, source, logs and model directories alone.
async function* binaries(dir) {
  for (const entry of await readdir(dir,{withFileTypes:true})) {
    const path = join(dir,entry.name);
    if (entry.isDirectory() && !/model|profile|database|recovery|archive|backup|rollback|\.git|^data$/i.test(entry.name))
      yield* binaries(path);
    if (entry.isFile() && /\.(jar|dll|class|exe)$/i.test(entry.name)) yield path;
  }
}

async function stagingDirectories(file, version, kind) {
  if (kind === 'studio') {
    const parent = dirname(file);
    const names = await readdir(parent);
    // Shared output directories cannot reliably associate staging with one EXE.
    if (names.filter(n => /^SmartStudio-.*\.exe$/i.test(n)).length !== 1) return [];
    const stages = names.filter(n => /^(package-input|portable)-\d{8}-\d{6}$/.test(n));
    return stages.length === 2 ? stages.map(n => join(parent,n)) : [];
  }
  const run = dirname(dirname(file));
  if (basename(dirname(file)) !== 'release' || !basename(run).startsWith(version+'-') ||
      !/^\d+\.\d+\.\d+-[a-f0-9]{32}$/.test(basename(run))) return [];
  return ['maven','acceptance/SmartStock/app','acceptance/SmartStock/runtime'].map(n => join(run,n));
}

async function pruneRun(root, saved, version, kind) {
  for (const dir of await stagingDirectories(saved.file,version,kind)) {
    if (!saved.stages.includes(dir)) continue;
    try {
      await checkPath(root,dir);
      for await (const binary of binaries(dir)) {
        await checkPath(root,binary);
        await unlink(binary);
      }
    } catch (error) {
      if (error.code !== 'ENOENT') throw error;
    }
  }
}

export async function retainPublished(root,kind,version,artifact,sha256) {
  if (!['studio','update'].includes(kind) || !versionPattern.test(version)) throw Error('Invalid release');
  const file = resolve(artifact);
  if (!managed(root,kind,version,file)) return;
  await checkPath(root,file);
  if (await fileHash(file) !== sha256) throw Error('Published package changed');
  const index = join(root,'release-retention',kind);
  await mkdir(index,{recursive:true});
  await checkPath(root,index);
  const receipt = join(index,version+'.json');
  // An existing receipt is immutable. A different rebuild needs manual review.
  const stages = await stagingDirectories(file,version,kind);
  const record = JSON.stringify({file,sha256,stages});
  try {
    await writeFile(receipt,record,{flag:'wx'});
  } catch (error) {
    if (error.code !== 'EEXIST' || await readFile(receipt,'utf8') !== record) throw error;
  }
  const versions = (await readdir(index)).filter(n => /^\d+\.\d+\.\d+\.json$/.test(n))
    .map(n => n.slice(0,-5)).sort(newestFirst);
  if (versions.length < 3 || versions[0] !== version) return;
  for (const old of versions.slice(1)) {
    const path = join(index,old+'.json');
    await checkPath(root,path);
    const saved = JSON.parse(await readFile(path,'utf8'));
    if (!managed(root,kind,old,saved.file)) throw Error('Unmanaged release path');
    await checkPath(root,saved.file);
    if (await fileHash(saved.file) !== saved.sha256) throw Error('Changed package: '+saved.file);
    if (old === versions[1]) continue;
    await pruneRun(root,saved,old,kind);
    await unlink(saved.file);
    await unlink(path);
    console.log('Removed obsolete local package: '+saved.file);
  }
}
