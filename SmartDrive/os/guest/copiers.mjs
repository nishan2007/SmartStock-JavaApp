import { spawn } from 'node:child_process';
import { once } from 'node:events';
import { chmodSync, readFileSync, writeFileSync } from 'node:fs';
import { setTimeout as delay } from 'node:timers/promises';
import { checkCopierAddress, copierAlias, copierHost, copierShare, ipv4Range } from '../../src/scanner-setup.js';
import { scannerId } from './policy.mjs';

// This is a separate Samba instance. There is no staff share, workstation
// passdb, web state, management socket or cloud credential inside its root.
export function copierFiles(receiver, devices, pilotServer) {
    const shares = new Set(), addresses = new Set();
    const sections = [], aliases = [];
    const host = pilotServer ? copierHost(pilotServer).toUpperCase() : null;
    for (const [account, record] of devices) {
        const share = copierShare(account);
        const alias = copierAlias(receiver, record.copierIp);
        if (!scannerId(record.id)) throw new Error('Invalid copier folder.');
        if (addresses.has(record.copierIp) || shares.has(share)) throw new Error('Duplicate copier binding.');
        addresses.add(record.copierIp);
        shares.add(share);
        if (!record.enabled) continue;
        // Both destinations use the same account, password, inbox and access policy.
        // Existing address books keep their original share and machine-ID subfolder.
        aliases.push(account + ' = ' + alias);
        const section = (name, path) => `[${name}]
    hosts allow = ${record.copierIp}
    hosts deny = ALL
    valid users = ${account}
    path = /incoming/${account}${path}
    force group = sdread
    browseable = no
    guest ok = no
    read only = no
    follow symlinks = no
    wide links = no
    nt acl support = no
    create mask = 0240
    force create mode = 0240
    directory mask = 0000
    store dos attributes = no
    map archive = no`;
        sections.push(section(share, ''), section(alias, '/' + record.id));
    }
    const config = `[global]
    netbios name = SDCANON${host ? '\n    netbios aliases = ' + host : ''}
    username map = /etc/samba/copiers.map
    server role = standalone server
    interfaces = ${ipv4Range(receiver).ip}
    bind interfaces only = yes
    smb ports = 445 139
    server min protocol = NT1
    server max protocol = NT1
    ntlm auth = ntlmv2-only
    server signing = auto
    map to guest = Never
    restrict anonymous = 2
    smb1 unix extensions = no
    passdb backend = tdbsam
    private dir = /var/lib/samba/private
    state directory = /var/lib/samba
    lock directory = /run/samba
    pid directory = /run/samba
    load printers = no
    disable spoolss = yes
    printcap name = /dev/null
    logging = stdout
${sections.join('\n')}
`;
    return { config, userMap: aliases.join('\n') + '\n', host };
}

const sandbox = ['netns', 'exec', 'canon', '/usr/bin/bwrap',
    '--unshare-pid', '--unshare-ipc', '--unshare-uts', '--hostname', 'SDCANON',
    '--new-session', '--die-with-parent', '--clearenv', '--setenv', 'PATH', '/usr/sbin:/usr/bin:/sbin:/bin',
    '--cap-drop', 'ALL', ...['CHOWN', 'DAC_OVERRIDE', 'FOWNER', 'FSETID', 'SETGID', 'SETUID', 'KILL', 'NET_BIND_SERVICE']
        .flatMap(cap => ['--cap-add', 'CAP_' + cap]),
    '--ro-bind', '/bin', '/bin', '--ro-bind', '/sbin', '/sbin', '--ro-bind', '/usr', '/usr', '--ro-bind', '/lib', '/lib',
    '--ro-bind', '/run/copier-config', '/etc', '--proc', '/proc', '--dev', '/dev',
    '--size', '16777216', '--tmpfs', '/tmp', '--dir', '/run/samba', '--symlink', '/run', '/var/run',
    '--dir', '/var/log/samba', '--dir', '/var/cache/samba',
    '--bind', '/data/copier-intake', '/incoming', '--bind', '/data/state/copier-auth', '/var/lib/samba',
    '--chdir', '/'];

export function copierService({ receiver, records, directory, run, pilotServer }) {
    directory('/data/copier-intake', 0o711);
    directory('/data/state/copier-auth', 0o700);
    directory('/data/state/copier-auth/private', 0o700);
    directory('/run/copier-config', 0o755);
    directory('/run/copier-config/samba', 0o755);
    const devices = () => [...records].filter(([, record]) => record.copierIp);
    const active = () => devices().filter(([, record]) => record.enabled);
    const program = (args, input) => run('/sbin/ip', [...sandbox, ...args], input);
    function writeConfig() {
        const list = devices();
        const passwd = ['root:x:0:0:root:/root:/sbin/nologin', 'nobody:x:65534:65534:nobody:/:/sbin/nologin'];
        for (const [account, device] of list) {
            if (!Number.isInteger(device.uid) || device.uid < 10000 || device.uid > 60000) throw new Error('Invalid copier UID.');
            passwd.push(account + ':x:' + device.uid + ':2000:scanner:/:/sbin/nologin');
        }
        const file = (name, data) => writeFileSync('/run/copier-config/' + name, data, { mode: 0o644 });
        const { config, userMap, host } = copierFiles(receiver, list, pilotServer);
        file('samba/copiers.map', userMap);
        // The supervisor's 077 umask overrides the creation mode. Samba also
        // looks up aliases after dropping privileges. Only this read-only
        // name mapping is needed there, never the private passdb.
        chmodSync('/run/copier-config/samba/copiers.map', 0o644);
        file('samba/smb.conf', config);
        file('passwd', passwd.join('\n') + '\n');
        file('group', 'root:x:0:\nsdread:x:2000:\nnobody:x:65534:\n');
        file('hosts', '127.0.0.1 localhost\n' + ipv4Range(receiver).ip + ' SDCANON' + (host ? ' ' + host : '') + '\n');
    }
    function firewall(allowed = []) {
        const addresses = allowed.map(([, record]) => {
            checkCopierAddress(receiver, record.copierIp);
            return record.copierIp;
        });
        run('/sbin/ip', ['netns', 'exec', 'canon', 'nft', '-f', '-'],
            'flush set inet copiers allowed_v4\n' + (addresses.length
                ? 'add element inet copiers allowed_v4 { ' + addresses.join(', ') + ' }\n' : ''));
    }
    let daemon, changing = false;
    // /proc/net/tcp lists the local IPv4 address in host byte order on x86-64.
    const local = Buffer.from(ipv4Range(receiver).ip.split('.').map(Number)).reverse().toString('hex').toUpperCase();
    function listening() {
        if (!daemon?.pid || daemon.exitCode !== null || daemon.signalCode) return false;
        try {
            const tcp = readFileSync('/proc/' + daemon.pid + '/net/tcp', 'utf8');
            const ports = new Set(tcp.split('\n').map(line => line.trim().split(/\s+/u))
                .filter(fields => fields[3] === '0A').map(fields => fields[1]));
            return ports.has(local + ':01BD') && ports.has(local + ':008B');
        } catch { return false; }
    }
    function reconcileDisabled() {
        const disabled = devices().filter(([, record]) => !record.enabled);
        if (!disabled.length) return;
        const accounts = new Set(program(['pdbedit', '-L']).split('\n').map(line => line.split(':')[0]));
        // Interrupted enrollment can leave a reserved binding without a login.
        for (const [account] of disabled) {
            if (accounts.has(account)) program(['smbpasswd', '-d', account]);
        }
    }
    function stop() {
        const old = daemon;
        daemon = undefined;
        if (old && old.exitCode === null && !old.signalCode) {
            const done = once(old, 'exit');
            old.kill('SIGKILL');
            return done;
        }
    }
    async function start() {
        writeConfig();
        program(['testparm', '-s']);
        const allowed = active();
        if (!allowed.length) return;
        const child = spawn('/sbin/ip', [...sandbox, 'smbd', '-F', '--no-process-group', '--debug-stdout'],
            { env: { PATH: process.env.PATH }, stdio: ['ignore', 'inherit', 'inherit'] });
        daemon = child;
        child.once('exit', () => {
            if (daemon !== child) return;
            daemon = undefined;
            firewall();
            console.error('The isolated copier listener stopped. Verify its configuration before enabling access.');
        });
        for (let i = 0; i < 80 && daemon; i++) {
            if (listening()) {
                firewall(allowed);
                return;
            }
            await delay(100);
        }
        throw new Error('Isolated copier listener failed its readiness check.');
    }
    // Serialize changes. Removing the allowlist and closing the entire legacy
    // process tree invalidates sessions even when the password is rotated.
    let tail = Promise.resolve();
    function apply(change) {
        const task = tail.then(async () => {
            changing = true;
            try {
                firewall();
                await stop();
                writeConfig();
                if (change) {
                    // A power interruption must leave the identity disabled. Remove
                    // the login as well as its route to the share on revocation.
                    const { account, password, enabled, save } = change;
                    save(false);
                    if (password) program(['smbpasswd', '-a', '-s', account], password + '\n' + password + '\n');
                    program(['smbpasswd', enabled ? '-e' : '-d', account]);
                    if (enabled) save(true);
                } else reconcileDisabled();
                await start();
            } catch (error) {
                await stop();
                if (change) {
                    // Restore access to unrelated machines only after reconciling
                    // the failed operation and validating the reduced configuration.
                    change.save(false);
                    firewall();
                    writeConfig();
                    reconcileDisabled();
                    try { await start(); } catch { await stop(); }
                }
                throw error;
            } finally { changing = false; }
        });
        tail = task.catch(() => {});
        return task;
    }
    return { apply, stop, health() {
        const enabled = active().length > 0;
        if (changing || (enabled && !listening())) throw new Error('Copier listener unavailable.');
        return enabled ? 'ready' : 'idle';
    } };
}
