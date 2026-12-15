import test from 'node:test';
import assert from 'node:assert/strict';
import { randomBytes } from 'node:crypto';
import { mkdir, mkdtemp, readFile, rename, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { once } from 'node:events';
import { fileLibrary } from '../src/files.js';
import { crossStore } from '../src/cross-store.js';
import { driveServer } from '../src/server.js';
import { installationConfig } from '../src/installation-config.js';

async function listen(t, options) {
    const server = driveServer(options);
    server.listen(0, '127.0.0.1');
    await once(server, 'listening');
    t.after(() => { server.closeAllConnections(); server.close(); });
    return 'http://127.0.0.1:' + server.address().port;
}

test('Rosheall to Skeldon keeps verified originals available offline, enforces scope and recovers', async t => {
    const base = await mkdtemp(join(tmpdir(), 'drive-sync-'));
    t.after(() => rm(base, { recursive: true, force: true }));
    const source = join(base, 'Rosheall');
    const local = join(base, 'Skeldon');
    await mkdir(local);
    await mkdir(join(source, 'Orders'), { recursive: true });
    const file = join(source, 'Orders', 'order.pdf');
    await writeFile(file, 'original');
    await writeFile(join(source, '~$order.docx'), 'lock');
    const token = randomBytes(32).toString('hex');
    const publisher = { storeRoots: { 2: source, 3: local }, crossStore: { publish: ['2'] } };
    const service = await crossStore(publisher, JSON.stringify({ publish: { 2: token } }));
    const library = fileLibrary({ ...publisher, fileIdKey: randomBytes(32) });
    const origin = await listen(t, { library, syncExports: service.exports });
    const other = library.stores({ storeIds: ['3'] })[0].id;
    assert.equal((await fetch(origin + '/internal/cross-store/list?store=2')).status, 404);
    assert.equal((await fetch(origin + '/internal/cross-store/list?store=2&id=' + other,
        { headers: { 'X-SmartDrive-Sync': token } })).status, 404);
    const config = { storeRoots: { 1: local }, backupStateRoot: join(base, 'private'), minimumFreeBytes: 0,
        crossStore: { peers: [{ store: '2', origin: 'https://rosheall.example.com' }] } };
    const secrets = JSON.stringify({ peers: { 2: { token, clientId: 'client', clientSecret: 'secret' } } });
    let mode = 'online';
    let transfers = 0;
    const transport = async (url, options) => {
        assert.equal(url.origin, config.crossStore.peers[0].origin);
        assert.equal(options.redirect, 'error');
        assert.equal(options.headers['CF-Access-Client-Id'], 'client');
        if (mode === 'offline') throw new Error('offline');
        if (url.pathname.endsWith('/file')) {
            transfers++;
            if (mode === 'broken') return new Response('wrong');
        }
        if (mode === 'invalid') return Response.json({ store: '2', entries: [{ name: '..', folder: true, id: 'x' }] });
        return fetch(origin + url.pathname + url.search, options);
    };
    const client = await crossStore(config, secrets, transport);
    await client.sync();
    const mirror = client.mirrors[2];
    assert.equal(mirror.status.state, 'ready');
    await client.sync();
    assert.equal(transfers, 1);
    const key = randomBytes(32);
    const web = fileLibrary({ ...config, fileIdKey: key, mirrors: client.mirrors });
    let identity = { storeIds: ['1', '2'] };
    const address = await listen(t, { library: web, employeeSession: async () => identity, storeNames: { 1: 'Skeldon', 2: 'Rosheall' } });
    const api = path => fetch(address + '/employees/drive/api/' + path);
    const stores = await (await api('stores')).json();
    assert.deepEqual(stores.map(item => item.name), ['Skeldon', 'Rosheall']);
    assert.equal(stores[1].manage, false);
    await assert.rejects(web.folder(identity, stores[1].id));
    const folders = await (await api('files?id=' + stores[1].id)).json();
    assert.deepEqual(folders.map(item => item.name), ['Orders']);
    const [order] = await (await api('files?id=' + folders[0].id)).json();
    await writeFile(file, 'newer');
    const lowSpace = await crossStore({ ...config, minimumFreeBytes: Number.MAX_SAFE_INTEGER }, secrets, transport);
    await lowSpace.sync();
    assert.equal(lowSpace.mirrors[2].status.state, 'retrying');
    assert.equal(await (await api('download?id=' + order.id)).text(), 'original');
    for (mode of ['broken', 'invalid', 'offline']) {
        await client.sync();
        assert.equal(mirror.status.state, 'retrying');
        assert.equal(await (await api('preview?id=' + order.id)).text(), 'original');
        const download = await api('download?id=' + order.id);
        assert.match(download.headers.get('content-disposition'), /attachment/);
        assert.equal(await download.text(), 'original');
    }
    identity = { storeIds: ['1'] };
    assert.equal((await (await api('stores')).json()).length, 1);
    assert.equal((await api('download?id=' + order.id)).status, 404);
    assert.equal((await api('files?id=' + folders[0].id)).status, 404);
    const parent = join(mirror.root, '..', '..');
    await rename(join(parent, 'current'), join(parent, 'previous'));
    const restarted = await crossStore(config, secrets, transport);
    assert.ok(restarted.mirrors[2].status.lastSync);
    const copy = join(mirror.root, 'Orders', 'order.pdf');
    assert.equal(await readFile(copy, 'utf8'), 'original');
    mode = 'online';
    await restarted.sync();
    assert.equal(await readFile(copy, 'utf8'), 'newer');
    await writeFile(join(source, 'second.txt'), 'second');
    const before = transfers;
    await restarted.sync();
    assert.equal(transfers, before + 1);
    assert.equal(await readFile(copy, 'utf8'), 'newer');
    await rename(file, join(source, 'Orders', 'renamed.pdf'));
    await restarted.sync();
    await assert.rejects(readFile(copy), { code: 'ENOENT' });
    assert.equal(await readFile(join(mirror.root, 'Orders', 'renamed.pdf'), 'utf8'), 'newer');
});

test('installer keeps the remote store out of writable shares and strips peer secrets', async () => {
    const input = JSON.parse(await readFile(new URL('../config.setup.example.json', import.meta.url), 'utf8'));
    input.storeNames = { 1: 'Skeldon', 2: 'Rosheall' };
    input.crossStore = { publish: ['1'], peers: [{ store: '2', origin: 'https://drive.example.org/', token: 'omit' }] };
    const config = installationConfig(input);
    assert.deepEqual(Object.keys(config.storeRoots), ['1']);
    assert.deepEqual(config.storeNames, input.storeNames);
    assert.deepEqual(config.crossStore.peers, [{ store: '2', origin: 'https://drive.example.org' }]);
    input.crossStore.publish.push('2');
    assert.throws(() => installationConfig(input), /local stores/);
});

test('refuses insecure origins, local store collisions and credentials missing from the server', async () => {
    const config = { storeRoots: { 1: tmpdir() }, backupStateRoot: tmpdir(), crossStore: { peers: [] } };
    const auth = { token: randomBytes(32).toString('hex'), clientId: 'id', clientSecret: 'secret' };
    for (const [store, origin] of [['1', 'https://a.example'], ['2', 'http://a.example'], ['2', 'https://a.example/path']]) {
        config.crossStore.peers = [{ store, origin }];
        await assert.rejects(crossStore(config, JSON.stringify({ peers: { [store]: auth } })), /Invalid cross-store peer/);
    }
    config.crossStore = { publish: ['1'] };
    await assert.rejects(crossStore(config), /publisher/);
});
