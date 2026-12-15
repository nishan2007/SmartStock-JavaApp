import { createHash, timingSafeEqual } from 'node:crypto';
import { constants, createReadStream, createWriteStream } from 'node:fs';
import { copyFile, lstat, mkdir, readFile, rename, rm, utimes, writeFile } from 'node:fs/promises';
import { dirname, isAbsolute, join, relative, resolve, sep } from 'node:path';
import { pipeline } from 'node:stream/promises';
import { FileUnavailable, safeName } from './files.js';
import { storageReserve } from './storage-reserve.js';

const hex = /^[a-f0-9]{64}$/u;
const validStore = id => typeof id === 'string' && /^[1-9]\d{0,8}$/u.test(id);
const endpoint = '/internal/cross-store/';
async function digest(stream) {
    const hash = createHash('sha256');
    for await (const chunk of stream) hash.update(chunk);
    return hash.digest('hex');
}

// The peer credential grants one local store only. Never relay a mirror.
export async function servePeer(library, exports, request, url, json) {
    const token = request.headers['x-smartdrive-sync'];
    const store = url.searchParams.get('store');
    if (request.method !== 'GET' || !validStore(store) || !exports?.[store] ||
        typeof token !== 'string' || !hex.test(token) ||
        !timingSafeEqual(Buffer.from(token), Buffer.from(exports[store]))) throw new FileUnavailable();
    const identity = { storeIds: [store] };
    const id = url.searchParams.get('id');
    if (url.pathname === endpoint + 'file' && id) return library.preview(identity, id, true);
    if (url.pathname !== endpoint + 'list') throw new FileUnavailable();
    const root = library.stores(identity).find(item => item.store === store && item.manage);
    if (!root) throw new FileUnavailable();
    const entries = await library.list(identity, id ?? root.id, true);
    for (const entry of entries) {
        if (entry.folder) continue;
        const file = await library.preview(identity, entry.id, true);
        try {
            entry.sha256 = await digest(file.handle.createReadStream({ autoClose: false }));
            const after = await file.handle.stat();
            if (after.size !== entry.sizeBytes || after.mtime.toISOString() !== entry.modifiedAt) throw new FileUnavailable();
        } finally { await file.handle.close(); }
    }
    json(200, { store, entries });
}

async function exists(path) {
    try { return await lstat(path); }
    catch (error) { if (!['ENOENT', 'ENOTDIR'].includes(error.code)) throw error; }
}

async function createMirror(config, peer, secrets, fetchPeer) {
    const { store, origin } = peer;
    const base = join(config.backupStateRoot, 'CrossStore', store);
    const current = join(base, 'current');
    const previous = join(base, 'previous');
    const stage = join(base, 'incoming');
    for (const root of Object.values(config.storeRoots)) {
        for (const path of [relative(root, base), relative(base, root)]) {
            if (!isAbsolute(path) && path !== '..' && !path.startsWith('..' + sep)) throw new Error('Keep mirrors outside staff storage.');
        }
    }
    for (let path = resolve(base); ; path = dirname(path)) {
        if ((await exists(path))?.isSymbolicLink()) throw new Error('Linked mirror path.');
        if (path === dirname(path)) break;
    }
    for (const path of [current, previous, stage]) {
        if ((await exists(path))?.isSymbolicLink()) throw new Error('Linked snapshot.');
    }
    const reserve = storageReserve(config.minimumFreeBytes);
    await mkdir(base, { recursive: true });
    if (!await exists(current) && await exists(previous)) await rename(previous, current);
    const status = { state: 'waiting', lastSync: null };
    if (await exists(current)) status.lastSync = (await readFile(join(current, 'verified'), 'utf8')).trim();
    const root = join(current, 'files');
    async function get(action, id) {
        const url = new URL(endpoint + action, origin);
        url.searchParams.set('store', store);
        if (id) url.searchParams.set('id', id);
        const response = await fetchPeer(url, { redirect: 'error', signal: AbortSignal.timeout(300000),
            headers: { 'CF-Access-Client-Id': secrets.clientId, 'CF-Access-Client-Secret': secrets.clientSecret,
                'X-SmartDrive-Sync': secrets.token } });
        if (response.status !== 200) { await response.body?.cancel(); throw new Error('Peer unavailable.'); }
        return response;
    }
    async function collect(parts, id, entries) {
        if (parts.length > 64) throw new Error('Folder too deep.');
        const data = await (await get('list', id)).json();
        if (data.store !== store || !Array.isArray(data.entries)) throw new Error('Unexpected peer listing.');
        const names = new Set();
        for (const item of data.entries) {
            if (!safeName(item.name) || names.has(item.name.toUpperCase()) || typeof item.folder !== 'boolean' ||
                typeof item.id !== 'string' || !item.id || item.id.length > 8192 || entries.length >= 100000 ||
                !item.folder && (!Number.isSafeInteger(item.sizeBytes) || item.sizeBytes < 0 ||
                    !Number.isFinite(Date.parse(item.modifiedAt)) || !hex.test(item.sha256))) throw new Error('Invalid peer entry.');
            names.add(item.name.toUpperCase());
            const path = [...parts, item.name];
            entries.push({ ...item, path });
            if (item.folder) await collect(path, item.id, entries);
        }
    }
    async function refresh() {
        const entries = [];
        await collect([], null, entries);
        const manifest = JSON.stringify(entries);
        const now = () => new Date().toISOString();
        const unchanged = status.lastSync && await readFile(join(current, 'manifest'), 'utf8') === manifest;
        if (unchanged) {
            let intact = true;
            for (const item of entries) {
                const path = join(root, ...item.path);
                const info = await exists(path);
                if (item.folder ? !info?.isDirectory() : !info?.isFile() || await digest(createReadStream(path)) !== item.sha256) {
                    intact = false;
                    break;
                }
            }
            if (intact) {
                const date = now();
                await writeFile(join(base, 'timestamp'), date);
                await rename(join(base, 'timestamp'), join(current, 'verified'));
                status.lastSync = date;
                return;
            }
        }
        await rm(stage, { recursive: true, force: true });
        await mkdir(join(stage, 'files'), { recursive: true });
        for (const item of entries) {
            const path = join(stage, 'files', ...item.path);
            if (item.folder) { await mkdir(path); continue; }
            await reserve(base, item.sizeBytes);
            const old = join(root, ...item.path);
            const info = await exists(old);
            if (info?.isFile() && info.size === item.sizeBytes && await digest(createReadStream(old)) === item.sha256) {
                await copyFile(old, path, constants.COPYFILE_FICLONE | constants.COPYFILE_EXCL);
            } else {
                const response = await get('file', item.id);
                let size = 0;
                await pipeline(response.body, async function* (chunks) {
                    for await (const chunk of chunks) {
                        size += chunk.length;
                        if (size > item.sizeBytes) throw new Error('Oversized file.');
                        yield chunk;
                    }
                }, createWriteStream(path, { flags: 'wx' }));
                if (size !== item.sizeBytes) throw new Error('Incomplete file.');
            }
            if (await digest(createReadStream(path)) !== item.sha256) throw new Error('File verification failed.');
            const time = new Date(item.modifiedAt);
            await utimes(path, time, time);
        }
        const date = now();
        await writeFile(join(stage, 'manifest'), manifest);
        await writeFile(join(stage, 'verified'), date);
        await rm(previous, { recursive: true, force: true });
        if (await exists(current)) await rename(current, previous);
        try { await rename(stage, current); }
        catch (error) {
            if (await exists(previous)) await rename(previous, current);
            throw error;
        }
        status.lastSync = date;
        await rm(previous, { recursive: true, force: true });
    }
    return { root, status, async sync() {
        if (status.state === 'syncing') return;
        status.state = 'syncing';
        try { await refresh(); status.state = 'ready'; }
        catch {
            status.state = 'retrying';
            await rm(stage, { recursive: true, force: true }).catch(() => {});
        }
    } };
}

export async function crossStore(config, credentials, fetchPeer = fetch) {
    const { publish = [], peers = [] } = config.crossStore ?? {};
    let secrets;
    try { secrets = JSON.parse(credentials ?? '{}'); }
    catch { throw new Error('Invalid SmartDrive sync credentials.'); }
    if (!Array.isArray(publish) || !Array.isArray(peers)) throw new Error('Invalid cross-store settings.');
    const exports = {};
    const mirrors = {};
    for (const store of publish) {
        const token = secrets.publish?.[store];
        if (!validStore(store) || !config.storeRoots[store] || typeof token !== 'string' || !hex.test(token) ||
            Object.values(exports).includes(token)) throw new Error('Invalid cross-store publisher.');
        exports[store] = token;
    }
    for (const peer of peers) {
        const { store, origin } = peer;
        const auth = secrets.peers?.[store];
        if (!validStore(store) || config.storeRoots[store] || mirrors[store] || !isAbsolute(config.backupStateRoot) ||
            !origin?.startsWith('https://') || new URL(origin).origin !== origin ||
            !auth?.clientId || !auth.clientSecret || !hex.test(auth.token)) throw new Error('Invalid cross-store peer.');
        mirrors[store] = await createMirror(config, peer, auth, fetchPeer);
    }
    // Serialize staging so peers sharing a volume respect the free-space reserve.
    let running = false;
    return { exports, mirrors, async sync() {
        if (running) return;
        running = true;
        try {
            for (const peer of Object.values(mirrors)) await peer.sync();
        } finally { running = false; }
    } };
}
