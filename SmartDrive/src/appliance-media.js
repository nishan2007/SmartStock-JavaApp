import { execFile } from 'node:child_process';
import { constants } from 'node:fs';
import { chmod, open } from 'node:fs/promises';
import { extname, join } from 'node:path';
import { promisify } from 'node:util';

const execute = promisify(execFile);
const database = '/data/state/clamav';
const MiB = 1024 ** 2;

// No shared network, home, host /proc, private service state or inherited keys.
// Only the converter gets a writable bind mount, unique to that preview job.
async function sandbox(args, scan = false) {
    return execute('/usr/bin/prlimit', [
        scan ? '--cpu=540' : '--cpu=120', '--fsize=' + (scan ? 256 : 32) * MiB, '--nofile=256', '--nproc=192',
        '--', ...(scan ? ['/usr/bin/flock', '-n', '/run/clamav.lock'] : []),
        '/usr/bin/bwrap', '--unshare-all', '--unshare-user', '--disable-userns', '--new-session',
        '--die-with-parent', '--clearenv', '--ro-bind', '/opt/runtime', '/', '--proc', '/proc',
        '--dev', '/dev', '--size', String(256 * MiB), '--tmpfs', '/tmp', '--chdir', '/tmp',
        '--setenv', 'PATH', '/usr/bin:/bin', '--setenv', 'HOME', '/tmp', '--setenv', 'LANG', 'C.UTF-8',
        ...args
    ], { env: {}, timeout: scan ? 600000 : 150000, killSignal: 'SIGKILL', maxBuffer: 65536 });
}

async function hasDatabase(folder, name) {
    for (const extension of ['cld', 'cvd']) {
        let file;
        try {
            file = await open(join(folder, name + '.' + extension),
                constants.O_RDONLY | constants.O_NOFOLLOW | constants.O_NONBLOCK);
            const stat = await file.stat();
            if (!stat.isFile() || stat.size <= 512 || stat.nlink !== 1) return false;
            const header = Buffer.alloc(512);
            if ((await file.read(header, 0, header.length, 0)).bytesRead !== header.length) return false;
            const fields = header.toString('ascii').split(':');
            if (fields[0] !== 'ClamAV-VDB' || !/^[1-9]\d*$/u.test(fields[3]) ||
                !/^[1-9]\d*$/u.test(fields[8]?.trim())) return false;
            // Main and bytecode are updated much less often. Use the signed
            // daily header timestamp, even on a freshly restored filesystem.
            const age = Date.now() - Number(fields[8]) * 1000;
            return age >= -3600000 && (name !== 'daily' || age < 7 * 86400000);
        } catch (error) { if (error.code !== 'ENOENT') throw error; }
        finally { await file?.close(); }
    }
    return false;
}

export async function scanDatabaseReady(folder = database) {
    // FreshClam may be interrupted after only the daily file was downloaded.
    // The scanner additionally verifies the databases when it loads them.
    for (const name of ['daily', 'main', 'bytecode']) {
        if (!await hasDatabase(folder, name)) throw new Error('Current ClamAV signatures are required.');
    }
}

export async function copyScan(source, destination) {
    const file = await open(source, constants.O_RDONLY | constants.O_NOFOLLOW | constants.O_NONBLOCK);
    try {
        const before = await file.stat();
        if (!before.isFile() || before.nlink !== 1 || before.size > 50 * MiB) throw new Error('Invalid scanner input.');
        const output = await open(destination, 'wx', 0o600);
        try {
            const buffer = Buffer.alloc(65536);
            let remaining = before.size;
            while (remaining) {
                const { bytesRead } = await file.read(buffer, 0, Math.min(buffer.length, remaining), null);
                if (!bytesRead) throw new Error('Scanner upload changed.');
                await output.writeFile(buffer.subarray(0, bytesRead));
                remaining -= bytesRead;
            }
            const after = await file.stat();
            if (after.nlink !== 1 || before.size !== after.size || before.ctimeMs !== after.ctimeMs) {
                throw new Error('Scanner upload changed.');
            }
            await output.sync();
        } finally { await output.close(); }
    } finally { await file.close(); }
}

export function applianceMedia(broker, run = sandbox, checkSignatures = scanDatabaseReady) {
    // Do not run a copy of the signature database for every connected copier.
    let tail = Promise.resolve();
    function serial(task) {
        const pending = tail.then(task);
        tail = pending.catch(() => {});
        return pending;
    }
    return {
        convert: (input, output) => serial(async () => {
            const extension = extname(input);
            if (!['.docx', '.pptx', '.xlsx'].includes(extension)) throw new Error('Unsupported Office format.');
            const document = '/tmp/document' + extension;
            await run(['--setenv', 'SAL_USE_VCLPLUGIN', 'svp', '--setenv', 'SAL_DISABLESKIA', '1',
                '--ro-bind', input, document, '--bind', output, '/tmp/output',
                '/bin/sh', '-ec', 'cp -R /opt/drive-profile /tmp/profile; exec "$@"', 'preview',
                '/usr/bin/soffice', '-env:UserInstallation=file:///tmp/profile', '--headless', '--nologo',
                '--nodefault', '--norestore', '--convert-to', 'pdf', '--outdir', '/tmp/output', document]);
        }),
        scans: {
            // The upload is already renamed outside every SMB share. An
            // existing handle may still be writing even after two stable polls.
            isClosed: (scanner, job) => broker({ action: 'scanner-closed', account: scanner.account, id: scanner.id, job }),
            copyClosed: copyScan,
            malwareCheck: path => serial(async () => {
                await checkSignatures();
                let result;
                try {
                    result = await run(['--ro-bind', database, '/var/lib/clamav', '--ro-bind', path, '/tmp/upload',
                        '/usr/bin/clamscan', '--database=/var/lib/clamav', '--stdout', '--no-summary',
                        '--fail-if-cvd-older-than=7', '--alert-exceeds-max=yes', '--alert-encrypted=yes',
                        '--max-filesize=50M', '--max-scansize=200M', '--max-scantime=0', '/tmp/upload'], true);
                } catch (error) {
                    if (error.code === 1 && /\/tmp\/upload: .+ FOUND$/mu.test(error.stdout)) return false;
                    throw new Error('Scanner protection unavailable.');
                }
                if (result.stdout.trim() !== '/tmp/upload: OK' || result.stderr) throw new Error('Inconclusive scan result.');
                return true;
            }),
            resetAcl: path => chmod(path, 0o640),
            prepareDestination: path => chmod(path, 0o750)
        }
    };
}
