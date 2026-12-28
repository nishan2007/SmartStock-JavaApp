import test from 'node:test';
import assert from 'node:assert/strict';
import { mkdtemp, mkdir, readFile, writeFile, rm, readdir, link } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { applianceMedia, copyScan, scanDatabaseReady } from '../src/appliance-media.js';
import { scanIntake } from '../src/scans.js';

test('scanner readiness requires all three databases and current daily definitions', async t => {
    const db = await mkdtemp(join(tmpdir(), 'drive-definitions-'));
    t.after(() => rm(db, { recursive: true, force: true }));
    const header = (age, count = 10) => {
        const time = Math.floor(Date.now() / 1000) - age * 86400;
        return ('ClamAV-VDB:date:4321:' + count + ':90:digest:signature:builder:' + time).padEnd(512) + 'records';
    };
    const unavailable = () => assert.rejects(scanDatabaseReady(db), /Current ClamAV signatures/u);
    await unavailable();
    await writeFile(join(db, 'daily.cld'), header(1));
    await unavailable();
    await writeFile(join(db, 'main.cvd'), header(365));
    await unavailable();
    await writeFile(join(db, 'bytecode.cvd'), header(366));
    await scanDatabaseReady(db);
    for (const data of [header(8), header(-1), header(1, 0), header(1).slice(0, 512), 'x'.repeat(513)]) {
        await writeFile(join(db, 'daily.cld'), data);
        await unavailable();
    }
});

test('a claimed upload stays private while a copier holds it or protection is unavailable', async t => {
    const base = await mkdtemp(join(tmpdir(), 'drive-appliance-'));
    t.after(() => rm(base, { recursive: true, force: true }));
    const store = join(base, 'store');
    const stateRoot = join(base, 'state');
    const intake = join(base, 'private');
    const scanner = { id: 'Front', storeId: '1', account: 'sdscan_112233445566', intake };
    const out = join(store, 'Scans', scanner.id);
    const work = join(stateRoot, scanner.id);
    await mkdir(intake);
    await mkdir(store);
    const input = join(intake, 'one.pdf');
    const content = '%PDF-1.4\nExample\n%%EOF\n';
    await writeFile(input, content);
    let isOpen = true, available = false, calls = 0;
    const media = applianceMedia(async request => {
        assert.equal(request.id, scanner.id);
        assert.equal(request.account, scanner.account);
        assert.equal(request.action, 'scanner-closed');
        assert.match(request.job, /^scan-.*\.pdf$/u);
        return !isOpen;
    }, async (args, scan) => {
        assert.equal(scan, true);
        assert.ok(args.includes('/usr/bin/clamscan'));
        assert.ok(args.includes('--fail-if-cvd-older-than=7'));
        assert.ok(args.includes('--alert-exceeds-max=yes'));
        calls++;
        return { stdout: '/tmp/upload: OK\n' };
    }, async () => { if (!available) throw new Error('No signatures.'); });
    const poll = scanIntake({ scanners: [scanner], storeRoots: { 1: store }, stateRoot, ...media.scans });
    await poll();
    await poll();
    assert.equal((await readdir(work)).length, 1);
    assert.deepEqual(await readdir(out), []);
    isOpen = false;
    assert.equal((await poll())[0].status, 'rejected');
    assert.deepEqual(await readdir(out), []);
    assert.equal(calls, 0);
    available = true;
    assert.equal((await poll())[0].status, 'fulfilled');
    assert.equal(calls, 1);
    const results = await readdir(out);
    assert.equal(results.length, 1);
    assert.equal(await readFile(join(out, results[0]), 'utf8'), content);
    const duplicate = join(base, 'alias');
    await link(join(out, results[0]), duplicate);
    await assert.rejects(copyScan(duplicate, join(base, 'copy')), /Invalid scanner input/u);
});

test('an inconclusive scanner result is never interpreted as clean or as a confirmed detection', async () => {
    for (const response of [
        { stdout: '' }, { stdout: '/tmp/upload: OK', stderr: 'warning' }, { stdout: 'Other: OK' },
        Object.assign(new Error('timeout'), { code: 2 }), Object.assign(new Error('failed'), { code: 1 })
    ]) {
        const media = applianceMedia(null, async () => {
            if (response instanceof Error) throw response;
            return response;
        }, async () => {});
        await assert.rejects(media.scans.malwareCheck('input'));
    }
    const detected = applianceMedia(null, async () => {
        throw Object.assign(new Error('detection'), { code: 1, stdout: '/tmp/upload: Sample FOUND\n' });
    }, async () => {});
    assert.equal(await detected.scans.malwareCheck('input'), false);
});

test('conversion and scanning share one execution slot and only supported input extensions enter the converter', async () => {
    let running = 0, count = 0;
    const media = applianceMedia(null, async (args, scan) => {
        assert.equal(++running, 1);
        count++;
        if (!scan) {
            assert.ok(args.includes('/usr/bin/soffice'));
            assert.equal(args.at(-1), '/tmp/document.pptx');
            assert.ok(args.includes('/tmp/output'));
        }
        await new Promise(resolve => setImmediate(resolve));
        running--;
        return { stdout: '/tmp/upload: OK' };
    }, async () => {});
    await Promise.all([media.convert('document.pptx', 'output'), media.scans.malwareCheck('input')]);
    await assert.rejects(media.convert('document.xlsm', 'output'));
    assert.equal(count, 2);
});
