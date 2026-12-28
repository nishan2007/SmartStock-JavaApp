// Private channel to the guest supervisor. No listening socket or setuid tools.
export function applianceAccounts() {
    if (process.platform !== 'linux' || !process.send || !process.getuid()) {
        throw new Error('Start SmartDrive OS through its service supervisor.');
    }
    const pending = new Map();
    let next = 0;
    process.on('disconnect', () => process.exit(1));
    process.on('message', ({ id, ok, result }) => {
        const call = pending.get(id);
        if (!call) return;
        clearTimeout(call.timer);
        pending.delete(id);
        if (ok) call.resolve(result);
        else call.reject(new Error('SmartDrive OS account operation failed.'));
    });
    return request => new Promise((resolve, reject) => {
        const id = ++next;
        const timer = setTimeout(() => {
            pending.delete(id);
            reject(new Error('SmartDrive OS account operation timed out.'));
        }, 30000);
        pending.set(id, { resolve, reject, timer });
        process.send({ id, request });
    });
}
