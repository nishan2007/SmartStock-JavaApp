import { spawn } from 'node:child_process';
import { chmodSync, chownSync, lstatSync, readdirSync, readlinkSync, realpathSync, statSync, writeFileSync } from 'node:fs';
import { scannerAccount, scannerId } from './policy.mjs';
import { checkCopierAddress, copierShare } from '../../src/scanner-setup.js';
import { copierService } from './copiers.mjs';

// A rename out of a share on Linux does not invalidate an existing SMB
// writer. Once claimed, only an already-open descriptor can still write.
function closed(id, job) {
    const path = '/data/state/web/scanners/' + id + '/' + job;
    const file = lstatSync(path);
    if (!file.isFile() || file.nlink !== 1 || realpathSync(path) !== path) throw new Error('Invalid scan claim.');
    for (const pid of readdirSync('/proc')) {
        if (!/^\d+$/u.test(pid)) continue;
        const base = '/proc/' + pid;
        try {
            if (!readlinkSync(base + '/exe').endsWith('/smbd')) continue;
            for (const fd of readdirSync(base + '/fd')) {
                try {
                    const open = statSync(base + '/fd/' + fd);
                    if (file.dev === open.dev && file.ino === open.ino) return false;
                } catch (error) { if (error.code !== 'ENOENT') throw error; }
            }
        } catch (error) { if (!['ENOENT', 'ESRCH'].includes(error.code)) throw error; }
    }
    return true;
}

export async function scannerBroker({ store, run, directory, addLocal, json, immutable, allocate, reserve, receiver, pilotServer, excluded = [] }) {
    const root = '/data/state/scanner-accounts/';
    const records = new Map();
    const ids = new Set();
    const copiers = receiver ? copierService({ receiver, records, directory, run, pilotServer }) : null;
    function checkBinding(account, ip) {
        checkCopierAddress(receiver, ip);
        if (excluded.includes(ip)) throw new Error('A server address cannot be assigned to a copier.');
        for (const [other, record] of records) {
            if (record.copierIp && (record.copierIp === ip || copierShare(other) === copierShare(account))) {
                throw new Error('Duplicate isolated copier address or share.');
            }
        }
    }
    function remember(account, record) {
        if (!scannerAccount(account) || !scannerId(record.id) || record.store !== store ||
            !Number.isInteger(record.uid) || record.uid < 10000 || record.uid > 60000 ||
            typeof record.enabled !== 'boolean' || ids.has(record.id.toLowerCase())) throw new Error('Invalid scanner record.');
        if (Object.hasOwn(record, 'copierIp')) checkBinding(account, record.copierIp);
        else addLocal(account, record.uid);
        reserve(record.uid);
        const home = (record.copierIp ? '/data/copier-intake/' : '/data/intake/') + account;
        directory(home, 0o550, record.uid, 2000);
        // The scanner can create, but cannot list or read uploaded documents.
        directory(home + '/' + record.id, 0o730, 2001, 2000);
        records.set(account, record);
        ids.add(record.id.toLowerCase());
    }
    function save(account, record, enabled) {
        record.enabled = enabled;
        immutable(root + account, JSON.stringify(record));
    }
    function exists(account) {
        return run('pdbedit', ['-L']).split('\n').some(line => line.startsWith(account + ':'));
    }
    for (const account of readdirSync(root)) {
        if (account.endsWith('.new')) continue;
        const record = json(root + account);
        remember(account, record);
        if (!record.copierIp && !record.enabled && exists(account)) run('smbpasswd', ['-d', account]);
    }
    await copiers?.apply();
    function broker({ action, id, account, password, disabled, job, copierIp }) {
        const record = records.get(account);
        if (action === 'scanner-create') {
            if (record || ids.has(id.toLowerCase()) || exists(account)) throw new Error('Duplicate scanner.');
            if (copierIp) checkBinding(account, copierIp);
            const entry = { store, id, uid: allocate(), enabled: false };
            if (entry.uid > 60000) throw new Error('Scanner account limit exceeded.');
            if (copierIp) entry.copierIp = copierIp;
            save(account, entry, false);
            remember(account, entry);
            if (copierIp) return copiers.apply({ account, password, enabled: true,
                save: enabled => save(account, entry, enabled) }).then(() => true);
            run('smbpasswd', ['-a', '-s', account], password + '\n' + password + '\n');
            save(account, entry, true);
            return true;
        }
        if (!record) throw new Error('Unknown scanner account.');
        if (action === 'scanner-closed') return record.id === id && closed(id, job);
        if (action === 'scanner-rotate' && record.copierIp !== copierIp) throw new Error('Wrong scanner credential type.');
        if (record.copierIp) {
            if (!['scanner-disable', 'scanner-enable', 'scanner-rotate'].includes(action)) throw new Error('Invalid copier action.');
            return copiers.apply({ account, password: action === 'scanner-rotate' ? password : undefined,
                enabled: action === 'scanner-enable' || (action === 'scanner-rotate' && !disabled),
                save: enabled => save(account, record, enabled) }).then(() => true);
        }
        if (action === 'scanner-rotate' || action === 'scanner-disable') {
            // Persist disabled intent first, so a power loss cannot re-enable it.
            save(account, record, false);
            run('smbpasswd', ['-d', account]);
            // Invalidate existing tree connections as well as future logins.
            run('smbcontrol', ['smbd', 'close-share', 'ScanIntake']);
            if (action === 'scanner-disable') return true;
            run('smbpasswd', ['-s', account], password + '\n' + password + '\n');
            if (disabled) {
                run('smbpasswd', ['-d', account]);
                return true;
            }
        }
        if (action !== 'scanner-enable' && action !== 'scanner-rotate') throw new Error('Invalid scanner action.');
        run('smbpasswd', ['-e', account]);
        save(account, record, true);
        return true;
    }
    broker.stop = () => copiers?.stop();
    broker.health = () => copiers?.health();
    return broker;
}

// Definitions persist across image replacements. Only this dedicated UID can
// write the database. The converter, scanner and updater have separate mounts.
export function signatureUpdates(uid, web) {
    // Loading the database for a self-test can use as much RAM as a scan.
    // Exclude concurrent loads and release all updater memory between runs.
    const lock = '/run/clamav.lock';
    writeFileSync(lock, '');
    chownSync(lock, web, uid);
    chmodSync(lock, 0o660);
    const conf = '/etc/drive-freshclam.conf';
    writeFileSync(conf, 'DatabaseDirectory /var/lib/clamav\nDatabaseMirror database.clamav.net\n' +
        'ScriptedUpdates yes\nTestDatabases yes\n');
    chmodSync(conf, 0o644);
    let child, timer;
    function launch() {
        child = spawn('/usr/bin/flock', ['-n', lock, '/usr/bin/bwrap', '--unshare-all', '--unshare-user', '--share-net', '--disable-userns', '--new-session',
            '--die-with-parent', '--clearenv', '--ro-bind', '/opt/runtime', '/', '--proc', '/proc', '--dev', '/dev',
            '--tmpfs', '/tmp', '--ro-bind', '/etc/resolv.conf', '/etc/resolv.conf',
            '--ro-bind', conf, '/etc/clamav/freshclam.conf', '--bind', '/data/state/clamav', '/var/lib/clamav',
            '--chdir', '/var/lib/clamav', '--setenv', 'PATH', '/usr/bin:/bin', '--setenv', 'HOME', '/tmp',
            '/bin/sh', '-c', 'umask 022; exec /usr/bin/freshclam --quiet --config-file=/etc/clamav/freshclam.conf'
        ], { uid, gid: uid, env: {}, stdio: ['ignore', 'ignore', 'inherit'], timeout: 1800000 });
        child.once('exit', code => {
            if (code === 0) console.log('ClamAV signature update complete.');
            else console.error('Signature update unavailable. Retrying in one hour.');
            timer = setTimeout(launch, (code === 0 ? 6 : 1) * 3600000);
        });
    }
    launch();
    return { kill() { clearTimeout(timer); child.kill(); } };
}
