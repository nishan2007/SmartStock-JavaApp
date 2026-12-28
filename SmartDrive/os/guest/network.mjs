import { execFileSync } from 'node:child_process';
import { existsSync, readFileSync, readdirSync, writeFileSync } from 'node:fs';
import { isDeepStrictEqual } from 'node:util';
import { setTimeout as delay } from 'node:timers/promises';
import { copierSettings } from './policy.mjs';
import { copierHost, ipv4Range } from '../../src/scanner-setup.js';

function read(path) {
    const raw = readFileSync(path);
    if (raw.length > 8192) throw new Error('Setup file too large.');
    return JSON.parse(raw.toString('utf8').replace(/^\uFEFF/u, ''));
}

const saved = '/data/state/store.json';
const seed = read(existsSync('/seed/drive.jsn') ? '/seed/drive.jsn' : saved);
if (existsSync(saved) && !isDeepStrictEqual(seed, read(saved))) {
    throw new Error('This data disk belongs to another setup. Check the setup DVD.');
}
const link = copierSettings(seed);
const adapters = () => readdirSync('/sys/class/net').filter(name => name !== 'lo');
if (!link) {
    if (adapters().length !== 1 || adapters()[0] !== 'eth0') {
        throw new Error('Expected one staff NIC. Configure the isolated copier adapter before adding a second NIC.');
    }
} else {
    // Never select the first NIC by enumeration order. Hyper-V and QEMU can
    // enumerate the two adapters in either order after hardware changes.
    for (let i = 0; i < 20 && adapters().length < 2; i++) await delay(500);
    const names = adapters();
    const find = mac => names.find(name => readFileSync('/sys/class/net/' + name + '/address', 'utf8')
        .trim().replaceAll(':', '') === mac);
    const staff = find(link.staffMac);
    const copier = find(link.mac);
    if (names.length !== 2 || !staff || !copier || copier === staff) {
        throw new Error('Copier or staff MAC mismatch. No network services started.');
    }
    const ip = (args, input) => execFileSync('/sbin/ip', args, { input, timeout: 12000, stdio: ['pipe', 'inherit', 'inherit'] });
    ip(['netns', 'add', 'canon']);
    ip(['link', 'set', copier, 'netns', 'canon']);
    if (staff !== 'eth0') ip(['link', 'set', staff, 'name', 'eth0']);
    ip(['-n', 'canon', 'link', 'set', copier, 'name', 'scan0']);
    ip(['netns', 'exec', 'canon', 'sysctl', '-q', '-w', 'net.ipv6.conf.all.disable_ipv6=1', 'net.ipv4.ip_forward=0']);
    const dhcp = link.pilotDhcpServer;
    const receiver = dhcp ? null : ipv4Range(link.receiver).ip;
    // In pilot mode scan0 has exactly one IPv4 lease. The isolated Samba
    // listener also binds to that address. Never run the staff DHCP script here.
    // This namespace has only the copier NIC, no default route and no
    // forwarding. The allowed set stays empty until the listener is ready.
    ip(['netns', 'exec', 'canon', 'nft', '-f', '-'], `table inet copiers {
        set allowed_v4 { type ipv4_addr; }
        chain input {
            type filter hook input priority 0; policy drop;
            ${dhcp ? `iifname "scan0" ip saddr ${dhcp} udp sport 67 udp dport 68 accept` : ''}
            iifname "scan0" ip saddr @allowed_v4 ${receiver ? 'ip daddr ' + receiver : ''} tcp dport { 139, 445 } accept
        }
        chain output {
            type filter hook output priority 0; policy drop;
            ${dhcp ? `oifname "scan0" ip daddr { ${dhcp}, 255.255.255.255 } udp sport 68 udp dport 67 accept` : ''}
            oifname "scan0" ${receiver ? 'ip saddr ' + receiver : ''} ip daddr @allowed_v4 tcp sport { 139, 445 } ct state established accept
        }
        chain forward {
            type filter hook forward priority 0; policy drop;
        }
    }
`);
    if (!dhcp) ip(['-n', 'canon', 'address', 'add', link.receiver, 'dev', 'scan0']);
    ip(['-n', 'canon', 'link', 'set', 'scan0', 'up']);
    if (dhcp) {
        writeFileSync('/run/canon-network.json', JSON.stringify({
            copier: link, network: seed.network, connector: seed.connector
        }), { mode: 0o600 });
        execFileSync('/sbin/ip', ['netns', 'exec', 'canon', 'udhcpc', '-n', '-a1000', '-t', '6', '-T', '3',
            '-i', 'scan0', '-p', '/run/canon-dhcp.pid', '-s', '/opt/drive/os/guest/copier-lease.mjs',
            '-x', 'hostname:' + copierHost(seed.server)], { timeout: 30000, stdio: 'inherit' });
        if (!existsSync('/run/canon.cidr')) throw new Error('The restricted pilot needs a verified copier lease.');
        console.log('Restricted LAN pilot. SMB1 requires explicit copier enrollment and Hyper-V allow rules.');
    } else console.log('Copier network isolated. Staff DHCP will use only the configured staff NIC.');
}
if (!/^[a-zA-Z][a-zA-Z0-9-]{0,14}$/u.test(seed.server)) throw new Error('Invalid staff hostname.');
execFileSync('hostname', [seed.server]);
