import assert from 'node:assert/strict';
import { copyFile, mkdir, mkdtemp, readFile, readdir, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { once } from 'node:events';
import { test } from 'node:test';
import { scannerEnrollment } from '../src/scanner-enrollment.js';
import { scannerControls } from '../src/scanner-controls.js';
import { scannerCredentials } from '../src/scanner-credentials.js';
import { scanIntake } from '../src/scans.js';
import { driveServer } from '../src/server.js';
import { managementAudit } from '../src/audit.js';
import { gateway } from '../cloudflare/src/index.mjs';
import { effectiveSettings } from '../src/management-overview.js';

async function fixture(t, broker) {
    const dataRoot = await mkdtemp(join(tmpdir(), 'smartdrive-enroll-scanner-'));
    t.after(() => rm(dataRoot, { recursive: true, force: true }));
    const storeRoots = { 1: join(dataRoot, 'Stores', '1') };
    await mkdir(storeRoots[1], { recursive: true });
    const options = { root: join(dataRoot, 'Private', 'ScanState'), dataRoot, scanners: [], storeRoots,
        connection: { serverName: 'DECKERSDRIVE', shareName: 'DeckersDrive' }, broker };
    return { options, registry: await scannerEnrollment(options) };
}
const manager = { userId: 7, storeIds: ['1'], permissions: ['MANAGE_SMARTDRIVE'] };
const input = { id: 'Canon-C5040', storeId: '1', displayName: 'Office copier', model: 'Canon imageRUNNER ADVANCE C5040' };

test('enrolled copier joins existing controls, credentials and intake without restart; registry survives restart without passwords', async t => {
    const calls = [];
    const { options, registry } = await fixture(t, async request => {
        calls.push(request);
        if (request.action === 'scanner-create') await mkdir(join(options.dataRoot, 'Private', 'Intake', request.id), { recursive: true });
    });
    const controls = scannerControls(options.root, options.scanners, options.connection);
    const credentials = scannerCredentials({ root: join(options.root, 'Credentials'), scanners: options.scanners, broker: options.broker });
    const poll = scanIntake({ scanners: options.scanners, storeRoots: options.storeRoots, stateRoot: options.root,
        copyClosed: copyFile, malwareCheck: async () => true, resetAcl: async () => {}, isEnabled: controls.enabled });
    assert.deepEqual(await poll(), []);
    const result = await registry.enroll(manager, input);
    assert.match(result.password, /^[A-Za-z0-9!_-]{32,100}$/u);
    assert.equal(calls[0].action, 'scanner-create');assert.equal(calls[0].store, '1');
    assert.equal(result.setup.destination, '\\\\DECKERSDRIVE\\ScanIntake\\Canon-C5040');
    assert.equal((await controls.list(manager))[0].setup.model, input.model);
    assert.equal((await credentials.list(manager))[0].account, result.account);
    const intake = options.scanners[0].intake;
    const pdf = '%PDF-1.7\nscanner enrollment test\n%%EOF\n';
    await writeFile(join(intake, 'test.pdf'), pdf);
    assert.equal((await poll())[0].status, 'fulfilled');
    assert.equal((await poll())[0].status, 'fulfilled');
    const published = join(options.storeRoots[1], 'Scans', input.id);
    const names = await readdir(published);assert.equal(names.length, 1);
    assert.equal(await readFile(join(published, names[0]), 'utf8'), pdf);
    const saved = await readFile(join(options.root, 'enrolled-scanners.json'), 'utf8');
    assert.ok(!saved.includes(result.password));
    const restarted = { ...options, scanners: [] };
    await scannerEnrollment(restarted);
    assert.equal(restarted.scanners.length, 1);assert.equal(restarted.scanners[0].intake, intake);
    await credentials.disable(manager, input.id);assert.equal(calls.at(-1).action, 'scanner-disable');
});

test('enrollment serializes duplicate IDs and retains failed setup for review across restart', async t => {
    const calls = [];
    const { options, registry } = await fixture(t, async request => { calls.push(request);throw new Error('Synthetic account service timeout'); });
    const results = await Promise.allSettled([registry.enroll(manager, input), registry.enroll(manager, { ...input, id: input.id.toLowerCase() })]);
    assert.ok(results.every(result => result.status === 'rejected'));
    assert.equal(calls.filter(request => request.action === 'scanner-create').length, 1);
    assert.equal(calls.at(-1).action, 'scanner-disable');assert.equal(options.scanners.length, 0);
    assert.equal(registry.pending(manager)[0].enrollmentPending, true);
    assert.deepEqual(registry.pending({ storeIds: ['2'] }), []);
    const restarted = await scannerEnrollment({ ...options, scanners: [] });
    assert.equal(restarted.pending(manager)[0].credentialState, 'requires-review');
    for (const invalid of [{ ...input, storeId: '2' }, { ...input, id: '../escape' }, { ...input, id: 'CON' },
        { ...input, reservedAddress: 'example.com' }, { ...input, intake: 'C:\\unsafe' }]) {
        await assert.rejects(restarted.enroll(manager, invalid));
    }
    assert.equal(calls.length, 2);
});

test('scanner enrollment API enforces manager, CSRF, assigned store and audit without exposing passwords in listings', async t => {
    const calls = [];
    const { options, registry } = await fixture(t, async request => calls.push(request));
    const audit = managementAudit(join(options.root, 'Audit'));
    const server = driveServer({ library: {}, audit, scannerEnrollmentControl: registry,
        scannerControl: scannerControls(options.root, options.scanners, options.connection),
        employeeSession: async (request, write) => write && request.headers['x-csrf-token'] !== 'valid' ? null :
            { ...manager, permissions: request.headers.authorization === 'manager' ? manager.permissions : [] } });
    server.listen(0, '127.0.0.1');await once(server, 'listening');
    t.after(() => new Promise(resolve => server.close(resolve)));
    const base = `http://127.0.0.1:${server.address().port}/employees/drive/api/management/`;
    const post = { method: 'POST', body: JSON.stringify(input), headers: { authorization: 'manager', 'x-csrf-token': 'valid' } };
    assert.equal((await fetch(base + 'scanner-enroll', { ...post, headers: { authorization: 'manager' } })).status, 401);
    assert.equal((await fetch(base + 'scanner-enroll', { ...post, headers: { ...post.headers, authorization: 'employee' } })).status, 403);
    assert.equal((await fetch(base + 'scanner-enroll', { ...post, body: JSON.stringify({ ...input, storeId: '2' }) })).status, 400);
    assert.equal(calls.length, 0);
    const response = await fetch(base + 'scanner-enroll', post);assert.equal(response.status, 200);
    assert.equal(response.headers.get('cache-control'), 'private, no-store');
    const result = await response.json();assert.ok(result.password);
    const listing = await (await fetch(base + 'scanners', { headers: post.headers })).json();assert.equal(listing[0].id, input.id);
    const events = await audit.list(manager);assert.equal(events.length, 2);
    assert.ok(!JSON.stringify({ listing, events }).includes(result.password));
    const legacy = { ...input, id: 'Rear', smb1: true, reservedAddress: '192.168.80.2' };
    const disabled = await fetch(base + 'scanner-enroll', { ...post, body: JSON.stringify(legacy) });
    assert.equal(disabled.status, 400);
    assert.match((await disabled.json()).error, /Isolated copier intake is unavailable/u);
    assert.equal(calls.length, 1);
});

test('isolated copier enrollment binds one reserved IP to a short share, including rotation and restart', async t => {
    const calls = [];
    const { options } = await fixture(t, async request => calls.push(request));
    Object.assign(options.connection, { encryptedSmb: true, copierReceiver: '192.168.80.1/24' });
    options.intakeFor = (account, id, isolated) => join(options.dataRoot, isolated ? 'copier-intake' : 'intake', account, id);
    const registry = await scannerEnrollment(options);
    const credentials = scannerCredentials({ root: join(options.root, 'Credentials'), scanners: options.scanners, broker: options.broker });
    const legacy = { ...input, smb1: true, reservedAddress: '192.168.80.21' };
    for (const reservedAddress of [null, '', '::1', '192.168.80.0', '192.168.80.255', '192.168.80.1', '192.168.81.2']) {
        await assert.rejects(registry.enroll(manager, { ...legacy, reservedAddress }));
    }
    for (const smb1 of [null, false, 1, 'true']) await assert.rejects(registry.enroll(manager, { ...legacy, smb1 }));
    await assert.rejects(registry.enroll({ storeIds: ['2'] }, legacy));
    assert.equal(calls.length, 0);
    const result = await registry.enroll(manager, legacy);
    assert.match(result.password, /^[abcdefghjkmnpqrstuvwxyz23456789]{14}$/u);
    assert.equal(result.setup.share, 'scan21');
    assert.equal(result.setup.username, result.setup.share);
    assert.equal(result.setup.ipHostName, undefined);
    assert.equal(result.setup.hostName, '\\\\192.168.80.1\\' + result.setup.share);
    assert.equal(result.setup.folderPath, '');
    assert.equal(result.setup.hostName + result.setup.folderPath, result.setup.destination);
    assert.equal(result.setup.destination, '\\\\192.168.80.1\\scan21');
    assert.equal(result.setup.publishedFolder, '\\\\DECKERSDRIVE\\DeckersDrive\\1\\Scans\\Canon-C5040');
    assert.match(result.setup.protocol, /SMB1 .*NTLMv2/u);
    assert.equal(options.scanners[0].intake, options.intakeFor(result.account, input.id, true));
    assert.equal(calls[0].copierIp, legacy.reservedAddress);
    await assert.rejects(registry.enroll(manager, { ...legacy, id: 'Rear' }), /already registered/u);
    await credentials.disable(manager, input.id);
    const rotated = await credentials.rotate(manager, input.id);
    assert.equal(rotated.disabled, true);
    assert.notEqual(rotated.password, result.password);
    assert.match(rotated.password, /^[abcdefghjkmnpqrstuvwxyz23456789]{14}$/u);
    assert.equal(calls.at(-1).copierIp, legacy.reservedAddress);
    const disk = await readFile(join(options.root, 'enrolled-scanners.json'), 'utf8');
    for (const password of [rotated.password, result.password]) assert.ok(!disk.includes(password));
    const restarted = { ...options, scanners: [] };
    await scannerEnrollment(restarted);
    assert.deepEqual(restarted.scanners, options.scanners);
    await assert.rejects(scannerEnrollment({ ...options, scanners: [], connection: { ...options.connection, copierReceiver: null } }));
    const modern = await registry.enroll(manager, { ...input, id: 'NewDevice' });
    assert.equal(calls.at(-1).copierIp, undefined);
    assert.equal(modern.setup.share, 'ScanIntake');
});

test('the employee gateway carries isolated copier settings, CSRF and enrollment without caching or listing credentials', async t => {
    const calls = [];
    const { options } = await fixture(t, async request => calls.push(request));
    const connection = { ...options.connection, encryptedSmb: true, copierReceiver: '192.168.80.1/24' };
    const publicOrigin = 'https://drive.example.test';
    const config = { ...connection, publicOrigin, storeRoots: options.storeRoots, installationName: connection.shareName,
        dataParent: '/data/shares', platform: 'smartdrive-os' };
    const server = driveServer({
        library: {}, settings: identity => effectiveSettings(config, identity),
        scannerEnrollmentControl: await scannerEnrollment({ ...options, connection,
            intakeFor: (account, id) => join(options.dataRoot, 'copier-intake', account, id) }),
        scannerControl: scannerControls(options.root, options.scanners, connection),
        audit: managementAudit(join(options.root, 'Audit')),
        employeeSession: async (request, write) => {
            if (write && request.headers['x-csrf-token'] !== 'valid') return null;
            if (request.headers.cookie === 'ss_employee=staff') return { ...manager, permissions: [] };
            return request.headers.cookie === 'ss_employee=manager' ? manager : null;
        }
    });
    server.listen(0, '127.0.0.1');
    await once(server, 'listening');
    t.after(() => new Promise(resolve => server.close(resolve)));
    const env = { PUBLIC_ORIGIN: publicOrigin, DRIVE_ORIGIN: 'https://origin.example.test',
        DRIVE_ACCESS_CLIENT_ID: 'fixture', DRIVE_ACCESS_CLIENT_SECRET: 'fixture' };
    const worker = gateway((url, options) => fetch('http://127.0.0.1:' + server.address().port + url.pathname, options));
    const send = (route, body, user = 'manager', csrf = 'valid') => worker.fetch(
        new Request(publicOrigin + '/employees/drive/api/management/' + route, {
            headers: { Cookie: 'ss_employee=' + user, Origin: publicOrigin, 'X-CSRF-Token': csrf, 'Content-Type': 'application/json' },
            ...(body ? { method: 'POST', body: JSON.stringify(body) } : {})
        }), env);
    const legacy = { ...input, reservedAddress: '192.168.80.23', smb1: true };
    assert.equal((await send('settings', null, 'staff')).status, 403);
    assert.equal((await (await send('settings')).json()).copierReceiver, connection.copierReceiver);
    assert.equal((await send('scanner-enroll', legacy, 'staff')).status, 403);
    assert.equal((await send('scanner-enroll', legacy, 'manager', 'expired')).status, 401);
    const invalid = await send('scanner-enroll', { ...legacy, reservedAddress: '192.168.1.5' });
    assert.equal(invalid.status, 400);
    assert.match((await invalid.json()).error, /isolated copier subnet/u);
    assert.equal(calls.length, 0);
    const response = await send('scanner-enroll', legacy);
    assert.equal(response.status, 200);
    assert.equal(response.headers.get('cache-control'), 'private, no-store');
    const result = await response.json();
    assert.equal(result.password.length, 14);
    assert.equal(calls[0].copierIp, legacy.reservedAddress);
    const list = await (await send('scanners')).json();
    assert.equal(list[0].setup.hostName, result.setup.hostName);
    assert.ok(!JSON.stringify(list).includes(result.password));
    assert.equal((await send('scanner-enroll', { ...legacy, id: 'Duplicate' })).status, 400);
    assert.equal(calls.length, 1);
});
