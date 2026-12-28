// Test overlay only. The production image includes only os/guest.
import { createHash } from 'node:crypto';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { setDefaultCACertificates } from 'node:tls';
const httpsFetch = globalThis.fetch;
setDefaultCACertificates([readFileSync(new URL('peer.pem', import.meta.url), 'utf8')]);
const uploads = new Map();
const archived = Buffer.from('From the prior store server\n');
const archive = { id: '11111111-1111-4111-8111-111111111111', store: '1', parts: ['Earlier', 'Receipt.txt'],
    createdAt: '2026-03-12T03:00:00.000Z', size: archived.length, sequence: 1,
    sha256: createHash('sha256').update(archived).digest('hex') };
uploads.set(archive.id, archived);
globalThis.fetch = async (input, options) => {
    const url = new URL(input);
    if (url.hostname === 'stock.example.test') {
        assert.match(url.pathname, /^\/employees\/api\/v1\/auth\/drive-(authorize|session)$/u);
        const manager = options.headers.Cookie.includes('ss_employee=mockmanager');
        return Response.json({ ok: true, data: { userId: 123, storeIds: ['1', '2'],
            permissions: manager ? ['MANAGE_SMARTDRIVE'] : [] } });
    }
    if (url.hostname === 'peer.example.test') {
        assert.equal(options.headers['X-SmartDrive-Sync'], 'b'.repeat(64));
        assert.equal(options.headers['CF-Access-Client-Id'], 'fixture-client');
        assert.equal(options.headers['CF-Access-Client-Secret'], 'fixture-access');
        assert.equal(url.searchParams.get('store'), '2');
        // QEMU forwards this address to an actual second SmartDrive server.
        return httpsFetch('https://10.0.2.100' + url.pathname + url.search, options);
    }
    if (url.hostname === 'login.microsoftonline.com') {
        assert.equal(url.pathname, '/example.test/oauth2/v2.0/token');
        assert.equal(options.body.get('client_id'), 'sample-id');
        assert.equal(options.body.get('client_secret'), 'fixture-secret');
        return Response.json({ access_token: 'sample', expires_in: 3600 });
    }
    if (url.hostname === 'upload.example.test') {
        assert.equal(options.method, 'PUT');
        assert.equal(options.headers.Authorization, undefined);
        uploads.set(url.pathname.slice(1), Buffer.from(options.body));
        return Response.json({ size: options.body.length }, { status: 201 });
    }
    assert.equal(url.hostname, 'graph.microsoft.com');
    assert.equal(options.headers.Authorization, 'Bearer sample');
    if (url.pathname === '/v1.0/drives/sample-drive/items/sample-folder/children') {
        return Response.json({ value: [{ name: archive.id + '.json', file: {}, size: JSON.stringify(archive).length }] });
    }
    const [, id, extension, operation] = url.pathname.match(
        /^\/v1\.0\/drives\/sample-drive\/items\/sample-folder:\/([0-9a-f-]{36})\.(bin|json):\/(content|createUploadSession)$/u);
    if (operation === 'createUploadSession') return Response.json({ uploadUrl: 'https://upload.example.test/' + id });
    if (extension === 'json') {
        if (id === archive.id) return Response.json(archive);
        const manifest = JSON.parse(options.body);
        assert.equal(manifest.store, '1');
        assert.equal(manifest.sha256, createHash('sha256').update(uploads.get(id)).digest('hex'));
        return Response.json({});
    }
    assert.ok(uploads.has(id));
    return new Response(uploads.get(id));
};
