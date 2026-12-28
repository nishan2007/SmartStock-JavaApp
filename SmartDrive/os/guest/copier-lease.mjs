#!/usr/bin/node
// udhcpc hook. It runs *inside* the second network namespace. Never install
// DHCP-provided routes, hostnames, resolver settings or arbitrary options.
import { execFileSync } from 'node:child_process';
import { existsSync, readFileSync, renameSync, rmSync, writeFileSync } from 'node:fs';
import { copierSettings } from './policy.mjs';

process.umask(0o077);
const current = '/run/canon.cidr';
const ip = args => execFileSync('/sbin/ip', args, { timeout: 5000 });
const clear = () => {
    rmSync(current, { force: true });
    execFileSync('nft', ['flush', 'set', 'inet', 'copiers', 'allowed_v4'], { timeout: 5000 });
    ip(['-4', 'address', 'flush', 'dev', 'scan0']);
};
const env = process.env;
const action = process.argv[2];
if (env.interface !== 'scan0') throw new Error('Unexpected DHCP interface.');
if (action === 'deconfig') clear();
if (action === 'bound' || action === 'renew') {
    try {
        const seed = JSON.parse(readFileSync('/run/canon-network.json', 'utf8'));
        const cidr = env.ip + '/' + env.mask;
        const link = copierSettings(seed, undefined, cidr);
        if (!link.pilotDhcpServer || link.pilotDhcpServer !== env.serverid ||
            !/^[1-9][0-9]{0,9}$/u.test(env.lease) || Number(env.lease) > 0xffffffff) {
            throw new Error('Unexpected DHCP server or lease.');
        }
        if (!existsSync(current) || readFileSync(current, 'utf8') !== cidr) clear();
        // The kernel expires the address even if udhcpc unexpectedly exits.
        ip(['-4', 'address', 'replace', cidr, 'dev', 'scan0', 'valid_lft', env.lease, 'preferred_lft', env.lease]);
        writeFileSync(current + '.new', cidr, { mode: 0o600 });
        renameSync(current + '.new', current);
    } catch {
        clear();
        throw new Error('Rejected the restricted copier DHCP lease.');
    }
}
