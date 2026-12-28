import test from 'node:test';
import assert from 'node:assert/strict';
import { createHash, randomUUID } from 'node:crypto';
import { once } from 'node:events';
import { mkdtemp, rm, writeFile } from 'node:fs/promises';
import { join } from 'node:path';
import { tmpdir } from 'node:os';
import { driveServer } from '../src/server.js';
import { managementAudit } from '../src/audit.js';
import { recoveryDownloads } from '../src/recovery-downloads.js';
import { recoveryCatalog } from '../src/recovery-catalog.js';

test('headless recovery links check session, role, employee, store, lifetime, file digest and single use', async t => {
    const root = await mkdtemp(join(tmpdir(), 'drive-recovery-'));
    t.after(() => rm(root, { recursive: true, force: true }));
    const path = join(root, randomUUID());
    const bytes = Buffer.from('Example');
    await writeFile(path, bytes);
    const version = { id: randomUUID(), store: '1', status: 'verified', size: bytes.length,
        parts: ['Reports', 'One.txt'], sha256: createHash('sha256').update(bytes).digest('hex') };
    const manager = { userId: 4, storeIds: ['1'], permissions: ['MANAGE_SMARTDRIVE'] };
    const audit = managementAudit(root);
    let now = 100;
    const server = driveServer({
        library: {}, audit,
        employeeSession: async (request, write) => {
            if (write && request.headers['x-csrf-token'] !== 'ok') return null;
            switch (request.headers.authorization) {
                case 'manager': return manager;
                case 'other': return { ...manager, userId: 9 };
                case 'reassigned': return { ...manager, storeIds: ['2'] };
                case 'demoted': return { ...manager, permissions: [] };
                default: return null;
            }
        },
        recovery: recoveryDownloads(root, () => now),
        backups: {
            versions: async () => [version],
            restore: async () => ({ path, originalPath: version.parts.join('/'), sha256: version.sha256 })
        }
    }).listen(0, '127.0.0.1');
    await once(server, 'listening');
    t.after(() => server.close());
    const base = 'http://127.0.0.1:' + server.address().port + '/employees/drive/api/management/';
    async function restore() {
        const result = await (await fetch(base + 'restore', { method: 'POST', body: JSON.stringify({ id: version.id }),
            headers: { authorization: 'manager', 'x-csrf-token': 'ok', 'content-type': 'application/json' } })).json();
        assert.ok(result.recoveryId);
        assert.equal(result.path, undefined);
        return (authorization = 'manager') => fetch(base + 'recovery?id=' + result.recoveryId, { headers: { authorization } });
    }
    const get = await restore();
    for (const [role, status] of [['anonymous', 401], ['demoted', 403], ['reassigned', 404], ['other', 404]]) {
        assert.equal((await get(role)).status, status);
    }
    const received = await get();
    assert.equal(received.status, 200);
    assert.match(received.headers.get('content-disposition'), /attachment.*One\.txt/u);
    assert.deepEqual(Buffer.from(await received.arrayBuffer()), bytes);
    assert.equal((await get()).status, 404);
    const expired = await restore();
    now += 600000;
    assert.equal((await expired()).status, 404);
    const modified = await restore();
    await writeFile(path, Buffer.from('Altered'));
    assert.equal((await modified()).status, 404);
    assert.ok((await audit.list(manager)).some(row => row.action === 'DOWNLOAD_RECOVERY' && row.result === 'completed'));
});

test('catalog rebuild requires the local store and serializes with backup collection and itself', async () => {
    let collecting = true, finish, fail = false;
    const operations = [];
    const backups = { async recoverCatalog() {
        if (fail) throw new Error('Internal service details');
        return new Promise(resolve => { finish = resolve; });
    } };
    const audit = { async action(identity, action, stores, details, run) {
        operations.push({ action, stores });
        return run();
    } };
    const catalog = recoveryCatalog('1', backups, audit, () => collecting);
    const manager = { storeIds: ['1', '2'] };
    assert.equal(catalog.status({ storeIds: ['2'] }), undefined);
    assert.throws(() => catalog.start({ storeIds: ['2'] }));
    assert.equal(catalog.start(manager), false);
    collecting = false;
    assert.equal(catalog.start(manager), true);
    assert.equal(catalog.start(manager), false);
    assert.deepEqual(operations, [{ action: 'RECOVER_BACKUP_CATALOG', stores: ['1'] }]);
    finish({ recovered: 2, retained: 4 });
    await new Promise(resolve => setImmediate(resolve));
    assert.deepEqual(catalog.status(manager), { state: 'completed', recovered: 2, retained: 4 });
    fail = true;
    assert.equal(catalog.start(manager), true);
    await new Promise(resolve => setImmediate(resolve));
    assert.deepEqual(catalog.status(manager), { state: 'failed' });
});
