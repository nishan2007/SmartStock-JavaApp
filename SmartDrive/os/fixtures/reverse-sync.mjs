// Read the appliance's HTTPS export from the other store. Use its
// fingerprint-checked certificate and connect only to the QEMU loopback port.
import assert from 'node:assert/strict';
import { readFile, readdir } from 'node:fs/promises';
import { get } from 'node:https';
import { join, resolve } from 'node:path';
import { Readable } from 'node:stream';
import { crossStore } from '../../src/cross-store.js';

const ca = await readFile('cert.pem');
const origin = 'https://drive.example.test:15178';
const client = await crossStore({
    storeRoots: { 2: resolve('peer') }, backupStateRoot: resolve('opposite'), minimumFreeBytes: 0,
    crossStore: { peers: [{ store: '1', origin }] }
}, JSON.stringify({ peers: { 1: { clientId: 'fixture', clientSecret: 'fixture', token: 'a'.repeat(64) } } }),
(url, options) => new Promise((resolve, reject) => {
    assert.equal(url.origin, origin);
    get(url, { ca, headers: options.headers, signal: options.signal, family: 4,
        lookup: (_, __, done) => done(null, '127.0.0.1', 4) }, response => {
        resolve(new Response(Readable.toWeb(response), { status: response.statusCode }));
    }).on('error', reject);
}));
await client.sync();
const mirror = client.mirrors[1];
assert.equal(mirror.status.state, 'ready');
if (process.argv[2]) {
    const folder = join(mirror.root, 'Scans', 'Canon');
    assert.deepEqual(await readdir(folder), [process.argv[2]]);
    assert.deepEqual(await readFile(join(folder, process.argv[2])), await readFile('sample.pdf'));
    console.log('The opposite store verified only the published scan over TLS.');
} else {
    for (const name of ['note.txt', 'sample.docx', 'sample.pptx', 'sample.xlsx']) {
        assert.deepEqual(await readFile(join(mirror.root, 'Reports', name)), await readFile(name));
    }
    console.log('The opposite store verified all four original documents over TLS.');
}
