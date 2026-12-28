import { execFileSync, fork, spawn } from 'node:child_process';
import { randomBytes, X509Certificate } from 'node:crypto';
import { chownSync, chmodSync, existsSync, lstatSync, mkdirSync, readFileSync, readdirSync, renameSync, writeFileSync } from 'node:fs';
import { networkInterfaces } from 'node:os';
import { isIPv4 } from 'node:net';
import { setTimeout as delay } from 'node:timers/promises';
import { isDeepStrictEqual } from 'node:util';
import { settings, services, mergeServices, sambaConfig, validAccount, scannerAccount, validateRequest } from './policy.mjs';
import { scannerBroker, signatureUpdates } from './scanners.mjs';

process.umask(0o077);
const staff = networkInterfaces().eth0?.find(item => item.family === 'IPv4');
const address = staff?.address;
const state = '/data/state';
const accounts = state + '/accounts';
const web = 2001, read = 2000, writers = 2006, updater = 2005;
function directory(path, mode, owner = 0, group = 0) {
    mkdirSync(path, { recursive: true });
    if (!lstatSync(path).isDirectory()) throw new Error('Invalid appliance directory.');
    chownSync(path, owner, group);
    chmodSync(path, mode);
}
function run(file, args, input) {
    return execFileSync(file, args, { input, encoding: 'utf8', timeout: 12000, stdio: ['pipe', 'pipe', 'pipe'] });
}
function immutable(path, value) {
    writeFileSync(path + '.new', value, { mode: 0o600, flush: true });
    renameSync(path + '.new', path);
}
function json(path) {
    const bytes = readFileSync(path);
    if (bytes.length > 8192) throw new Error('Setup metadata too large.');
    try { return JSON.parse(bytes.toString('utf8').replace(/^\uFEFF/u, '')); }
    catch { throw new Error('Invalid appliance metadata.'); }
}
const saved = state + '/store.json';
const seed = json(existsSync('/seed/drive.jsn') ? '/seed/drive.jsn' : saved);
function copierLease() {
    if (!seed.copier?.pilotDhcpServer) return;
    const cidr = readFileSync('/run/canon.cidr', 'utf8');
    const actual = run('/sbin/ip', ['-n', 'canon', '-4', '-o', 'addr', 'show', 'dev', 'scan0']).trim().split(/\s+/u);
    if (actual[2] !== 'inet' || actual[3] !== cidr || actual.lastIndexOf('inet') !== 2 ||
        run('/sbin/ip', ['-n', 'canon', '-4', 'route', 'show', 'default']).trim()) {
        throw new Error('The restricted copier adapter must have one valid lease and no default route.');
    }
    return cidr;
}
const lease = copierLease();
const { config, brand } = settings(seed, address, staff?.cidr, lease);
if (existsSync(saved) && !isDeepStrictEqual(seed, json(saved))) {
    throw new Error('This volume is already bound to another configuration. Check the setup DVD.');
}
directory(state, 0o711);
const privateFile = state + '/services.json';
const supplied = existsSync('/auth/options.jsn');
const options = mergeServices(seed, existsSync(privateFile) ? json(privateFile) : undefined,
    supplied ? json('/auth/options.jsn') : undefined);
let serviceEnv;
try { serviceEnv = services(seed, config, options); }
catch { throw new Error('Check the private SmartDrive services DVD, store assignment and credentials.'); }
if (supplied) {
    if (Buffer.byteLength(JSON.stringify(options)) > 8192) throw new Error('Service settings exceed the storage limit.');
    immutable(privateFile, JSON.stringify(options));
    run('umount', ['/auth']);
}
if (!existsSync(saved)) immutable(saved, JSON.stringify(seed));
directory(accounts, 0o700);
directory(state + '/samba', 0o700);
directory(state + '/samba/private', 0o700);
directory(state + '/web', 0o700, web, read);
directory('/data/shares', 0o711);
directory(brand.dataRoot, 0o711);
directory(brand.filesRoot, 0o750, 0, read);
// The sticky parent lets staff manage their own files but protects Scans
// from being swapped out under the web worker. Its parent limits traversal.
directory(config.storeRoots[seed.store], 0o1775, 0, writers);
directory(config.storeRoots[seed.store] + '/Scans', 0o750, web, read);
directory('/data/intake', 0o711);
directory(state + '/scanner-accounts', 0o700);
directory(state + '/clamav', 0o750, updater, read);
directory('/run/drive', 0o750, 0, read);
run('hostname', [seed.server]);
writeFileSync('/etc/hosts', '127.0.0.1 localhost\n' + address + ' ' + seed.server + '\n');
writeFileSync('/etc/samba/smb.conf', sambaConfig(seed, brand, address));
run('testparm', ['-s']);
if (!existsSync(state + '/file.key')) immutable(state + '/file.key', randomBytes(32).toString('hex'));
const dns = new URL(config.publicOrigin).hostname;
if (!existsSync(state + '/tls.key')) {
    run('openssl', ['genpkey', '-algorithm', 'EC', '-pkeyopt', 'ec_paramgen_curve:P-256', '-out', state + '/tls.key.new']);
    renameSync(state + '/tls.key.new', state + '/tls.key');
}
if (!existsSync(state + '/tls.pem')) {
    run('openssl', ['req', '-x509', '-new', '-key', state + '/tls.key', '-days', '825', '-subj', '/CN=' + dns,
        '-addext', 'subjectAltName=' + (isIPv4(dns) ? 'IP:' : 'DNS:') + dns, '-out', state + '/tls.pem.new']);
    renameSync(state + '/tls.pem.new', state + '/tls.pem');
}
const certificate = new X509Certificate(readFileSync(state + '/tls.pem'));
for (const [name, bytes] of [['cert.pem', certificate.toString()], ['key.pem', readFileSync(state + '/tls.key')],
    ['installation.json', JSON.stringify(config)]]) {
    const path = '/run/drive/' + name;
    writeFileSync(path, bytes);
    chownSync(path, web, read);
    chmodSync(path, 0o400);
}

// Only restore names allocated by this broker. Samba's passdb stays in the private volume.
function addLocal(name, uid) {
    if ((!validAccount(name) && !scannerAccount(name)) || !Number.isInteger(uid) || uid < 10000 || uid > 60000) throw new Error('Invalid Samba identity.');
    if (!readFileSync('/etc/passwd', 'utf8').split('\n').some(line => line.startsWith(name + ':'))) {
        run('adduser', ['-D', '-H', '-G', scannerAccount(name) ? 'sdscanners' : 'sdclients', '-s', '/sbin/nologin', '-u', String(uid), name]);
    }
}
let nextUid = 10000;
for (const name of readdirSync(accounts)) {
    if (!validAccount(name)) throw new Error('Unexpected account record.');
    const uid = Number(readFileSync(accounts + '/' + name, 'utf8'));
    addLocal(name, uid);
    nextUid = Math.max(nextUid, uid + 1);
}

const scanners = await scannerBroker({ store: seed.store, run, directory, addLocal, json, immutable, receiver: config.copierReceiver,
    excluded: config.pilotExcluded, pilotServer: config.pilotExcluded ? seed.server : undefined,
    allocate: () => nextUid++, reserve: uid => { nextUid = Math.max(nextUid, uid + 1); } });
let samba, child, definitions;
function stop(code) {
    if (samba?.pid) {
        try { process.kill(-samba.pid, 'SIGTERM'); } catch {}
    }
    child?.kill();
    definitions?.kill();
    scanners.stop();
    process.exit(code);
}
process.on('SIGTERM', () => stop(0));
process.on('uncaughtException', () => {
    console.error('SmartDrive service supervisor failed. Stopping both services.');
    stop(1);
});
function startSamba() {
    const processHandle = spawn('smbd', ['-F', '--no-process-group', '--debug-stdout'], { detached: true, stdio: 'inherit' });
    samba = processHandle;
    processHandle.on('exit', () => { if (samba === processHandle) stop(1); });
}
function broker(request) {
    validateRequest(request, seed.store, config.copierReceiver);
    const { action, account, password } = request;
    if (scannerAccount(account)) return scanners(request);
    if (action === 'health') {
        run('smbcontrol', ['smbd', 'ping']);
        return true;
    }
    if (action === 'copier-health') return scanners.health();
    if (action === 'workstation-activity') {
        const { sessions } = JSON.parse(run('smbstatus', ['--json']));
        const names = new Set(Object.values(sessions).map(row => row.username));
        return request.accounts.filter(name => names.has(name)).map(account => ({ account, lastActiveAt: new Date().toISOString() }));
    }
    const record = accounts + '/' + account;
    if (action === 'create') {
        if (existsSync(record)) throw new Error('Duplicate account.');
        const uid = nextUid++;
        addLocal(account, uid);
        writeFileSync(record, String(uid), { flag: 'wx' });
        run('smbpasswd', ['-a', '-s', account], password + '\n' + password + '\n');
    } else if (existsSync(record)) {
        // Repeated revocation remains safe. Close previously authenticated sessions as well.
        const users = run('pdbedit', ['-L']).split('\n');
        if (users.some(line => line.startsWith(account + ':'))) run('smbpasswd', ['-x', account]);
        process.kill(-samba.pid, 'SIGTERM');
        samba = null;
        // Let the supervisor restart both services before accepting another request.
        setTimeout(() => stop(1), 1000);
    }
    return true;
}
startSamba();
definitions = signatureUpdates(updater, web);
child = fork('src/main.js', ['/run/drive/installation.json'], {
    uid: web, gid: read, env: { PATH: process.env.PATH, ...serviceEnv, SMARTDRIVE_FILE_ID_KEY: readFileSync(state + '/file.key', 'utf8') }
});
child.on('exit', () => stop(1));
let starting = true;
child.on('message', async ({ ready, id, request }) => {
    if (ready && starting) {
        starting = false;
        for (let attempt = 0; ; attempt++) {
            try { broker({ action: 'health' }); break; }
            catch {
                if (attempt >= 9) return stop(1);
                await delay(1000);
            }
        }
        const summary = [
            'SmartDrive OS ready | ' + seed.server + ' | ' + address + ':4178 | SMB 445',
            ...(config.copierReceiver ? [(lease ? 'Restricted LAN pilot' : 'Isolated') +
                ' SMB1 copier receiver | ' + config.copierReceiver + ' | enrolled addresses only'] : []),
            'Secure Boot ' + (existsSync('/run/secure-boot') ? 'enabled' : 'not confirmed'),
            'Origin ' + dns + ' | TLS SHA-256 ' + certificate.fingerprint256
        ].join('\n');
        console.log(summary);
        if (existsSync('/proc/tty/driver/serial') && /^0: uart:16550/mu.test(readFileSync('/proc/tty/driver/serial', 'utf8'))) {
            writeFileSync('/dev/ttyS0', summary + '\n');
        }
        // First heartbeat signals that HTTPS and Samba have both started.
        if (existsSync('/sys/bus/vmbus')) run('modprobe', ['hv_utils']);
        return;
    }
    if (!Number.isSafeInteger(id)) return;
    try { child.send({ id, ok: true, result: await broker(request) }); }
    catch { child.send({ id, ok: false }); }
});
setInterval(() => {
    if (networkInterfaces().eth0?.find(item => item.family === 'IPv4')?.cidr !== staff.cidr || copierLease() !== lease) stop(1);
}, 10000);
