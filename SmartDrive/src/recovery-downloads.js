import { createHash, randomUUID } from 'node:crypto';
import { constants } from 'node:fs';
import { open } from 'node:fs/promises';
import { dirname } from 'node:path';
import { FileUnavailable, safeName } from './files.js';

// A headless appliance has no administrator desktop to browse Recovery.
// Keep the private destination off the wire. Each handle can be redeemed
// once by the same manager, subject to a fresh session and store check.
export function recoveryDownloads(root, now = Date.now) {
    const pending = new Map();
    return {
        issue(identity, version, result) {
            const name = version.parts.at(-1);
            if (dirname(result.path) !== root || !safeName(name) || version.status !== 'verified' ||
                !Number.isSafeInteger(identity.userId) || !identity.storeIds.includes(version.store) ||
                version.sha256 !== result.sha256) throw new FileUnavailable();
            for (const [key, entry] of pending) if (entry.expires <= now()) pending.delete(key);
            if (pending.size >= 128) pending.delete(pending.keys().next().value);
            const id = randomUUID();
            pending.set(id, { path: result.path, version, name, userId: identity.userId, expires: now() + 600000 });
            return id;
        },
        async send(id, identity, audit, sendFile) {
            const entry = pending.get(id);
            if (!entry || entry.expires <= now() || entry.userId !== identity.userId ||
                !identity.storeIds.includes(entry.version.store)) throw new FileUnavailable();
            pending.delete(id);
            const { path, version, name } = entry;
            await audit.action(identity, 'DOWNLOAD_RECOVERY', [version.store], { versionId: version.id }, async () => {
                const handle = await open(path, constants.O_RDONLY | (constants.O_NOFOLLOW ?? 0));
                try {
                    const stat = await handle.stat();
                    if (!stat.isFile() || stat.nlink !== 1 || stat.size !== version.size) throw new FileUnavailable();
                    const digest = createHash('sha256');
                    for await (const chunk of handle.createReadStream({ autoClose: false, start: 0 })) digest.update(chunk);
                    if (digest.digest('hex') !== version.sha256) throw new FileUnavailable();
                    await sendFile({ handle, name, size: stat.size, contentType: 'application/octet-stream' }, true);
                } finally { await handle.close(); }
            });
        }
    };
}
