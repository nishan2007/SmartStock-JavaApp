import { FileUnavailable } from './files.js';

// A rebuild can download an entire archive. Start only on an authorized
// request, outside the capture loop, and report completion asynchronously.
export function recoveryCatalog(store, backups, audit, collecting) {
    let result = { state: 'idle' };
    return {
        get active() { return result.state === 'recovering'; },
        status(identity) { return identity.storeIds.includes(store) ? { ...result } : undefined; },
        start(identity) {
            if (!identity.storeIds.includes(store)) throw new FileUnavailable();
            if (this.active || collecting()) return false;
            result = { state: 'recovering' };
            void audit.action(identity, 'RECOVER_BACKUP_CATALOG', [store], {}, () => backups.recoverCatalog())
                .then(({ recovered, retained }) => { result = { state: 'completed', recovered, retained }; })
                .catch(() => { result = { state: 'failed' }; });
            return true;
        }
    };
}
