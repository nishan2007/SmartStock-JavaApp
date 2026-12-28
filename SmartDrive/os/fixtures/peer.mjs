// A second, isolated SmartDrive publisher for the QEMU loopback network.
// The test verifies the Access headers without using an external service.
import { randomBytes } from 'node:crypto';
import { mkdir, readFile, writeFile } from 'node:fs/promises';
import { resolve } from 'node:path';
import { crossStore } from '../../src/cross-store.js';
import { fileLibrary } from '../../src/files.js';
import { driveServer } from '../../src/server.js';

const root = resolve('peer');
await mkdir(root);
await writeFile(resolve(root, 'Peer.txt'), 'Sample peer document\n');
const config = { storeRoots: { 2: root }, crossStore: { publish: ['2'] } };
const peer = await crossStore(config, JSON.stringify({ publish: { 2: 'b'.repeat(64) } }));
const server = driveServer({
    library: fileLibrary({ ...config, fileIdKey: randomBytes(32) }), syncExports: peer.exports,
    originPeer: address => address === '127.0.0.1',
    tls: { key: await readFile('peer.key'), cert: await readFile('peer.pem') }
});
server.prependListener('request', request => {
    if (request.headers['cf-access-client-id'] !== 'fixture-client' ||
        request.headers['cf-access-client-secret'] !== 'fixture-access') {
        request.socket.destroy();
    }
});
server.listen(0, '127.0.0.1', () => console.log(server.address().port));
