import test from 'node:test';
import assert from 'node:assert/strict';
import { settings, copierSettings, services, mergeServices, sambaConfig, validateRequest, validAccount } from '../os/guest/policy.mjs';
import { scannerSetup } from '../src/scanner-setup.js';
import { effectiveSettings } from '../src/management-overview.js';
import { copierFiles } from '../os/guest/copiers.mjs';

const seed = {
    version: 1, server: 'DriveTest', share: 'Drive', name: 'Sample', store: '1',
    network: '10.0.2.0/24', connector: '10.0.2.2',
    publicOrigin: 'https://drive.example.test', employeeOrigin: 'https://employees.example.test',
    employeeServer: 'https://stock.example.test'
};
const ip = '10.0.2.15';

test('restricted pilot requires an explicit second DHCP lease and protects infrastructure IPs', () => {
    const copier = { mac: '020000000301', staffMac: '020000000201', pilotDhcpServer: '10.0.2.10' };
    const pilot = { ...seed, copier };
    const address = '10.0.2.32/24';
    assert.equal(copierSettings(pilot).receiver, undefined);
    const { config, brand } = settings(pilot, ip, ip + '/24', address);
    assert.equal(config.copierReceiver, address);
    assert.equal(effectiveSettings(config, { storeIds: ['1'] }).restrictedPilot, true);
    assert.equal(effectiveSettings(config, { storeIds: ['2'] }).restrictedPilot, undefined);
    assert.equal(sambaConfig(pilot, brand, ip), sambaConfig(seed, brand, ip));
    for (const lease of [undefined, ip + '/24', '10.0.2.2/24', '10.0.2.10/24', '10.0.2.32/23',
        '10.0.2.0/24', '10.0.2.255/24', '10.0.3.32/24', '10.0.2.32/24\n']) {
        assert.throws(() => settings(pilot, ip, ip + '/24', lease));
    }
    for (const change of [{ receiver: address }, { pilotDhcpServer: seed.connector }, { pilotDhcpServer: '10.0.2.255' },
        { pilotDhcpServer: '10.0.2.10\n' }, { pilotDhcpServer: '192.168.1.1' }, { mac: copier.staffMac }]) {
        assert.throws(() => settings({ ...seed, copier: { ...copier, ...change } }, ip, ip + '/24', address));
    }
    assert.throws(() => settings(pilot, ip, ip + '/16', address));
    const connection = { ...config, shareName: 'Drive', encryptedSmb: true };
    const scanner = { id: 'canon1', account: 'sdscan_001122334455', storeId: '1', smb1: true };
    for (const reservedAddress of [ip, seed.connector, copier.pilotDhcpServer, '10.0.2.32']) {
        assert.throws(() => scannerSetup({ ...scanner, reservedAddress }, connection));
    }
    const setup = scannerSetup({ ...scanner, reservedAddress: '10.0.2.47' }, connection);
    assert.equal(setup.server, '10.0.2.32');
    assert.equal(setup.hostName, '\\\\DRIVETEST-SCAN\\scan47');
    assert.equal(setup.ipHostName, '\\\\10.0.2.32\\scan47');
    assert.equal(setup.folderPath, '');
    assert.equal(setup.username, 'scan47');
    assert.match(setup.protocol, /restricted pilot LAN/u);
});

test('copier receiver requires a private non-overlapping subnet and two different unicast MACs', () => {
    const copier = { mac: '020000000301', staffMac: '020000000201', receiver: '10.0.3.15/24' };
    const { config, brand } = settings({ ...seed, copier }, ip, ip + '/24');
    assert.equal(effectiveSettings(config, { storeIds: ['1'] }).copierReceiver, copier.receiver);
    assert.equal(effectiveSettings(config, { storeIds: ['2'] }).copierReceiver, undefined);
    assert.equal(settings(seed, ip).config.copierReceiver, undefined);
    assert.equal(sambaConfig({ ...seed, copier }, brand, ip), sambaConfig(seed, brand, ip));
    assert.match(sambaConfig(seed, brand, ip), /server min protocol = SMB3_00/u);
    for (const change of [{ mac: copier.staffMac }, { mac: '030000000301' }, { mac: '000000000000' },
        { staffMac: 'not-a-nic' }, { vlan: 20 }, { receiver: '172.16.1.1/11' }, { receiver: '10.0.2.254/24' },
        { receiver: '10.0.2.1/23' }, { receiver: '192.168.4.0/24' }, { receiver: '192.168.4.255/24' },
        { receiver: '10.0.3.1/31' }, { receiver: '10.0.3.1' }, { receiver: '10.0.3.1/24\n' }, { receiver: '10.0.3.1/24/9' }]) {
        assert.throws(() => settings({ ...seed, copier: { ...copier, ...change } }, ip));
    }
    assert.throws(() => settings({ ...seed, copier, connector: '10.0.3.9' }, ip), /overlap/u);
    assert.throws(() => settings({ ...seed, copier }, ip, ip + '/16'), /overlap/u);
});

test('the isolated NT1 instance has no staff paths and enforces the account and IP per enabled share', () => {
    const receiver = '10.0.3.15/24';
    const device = ['sdscan_001122334455', { id: 'Canon-1', copierIp: '10.0.3.21', enabled: true }];
    const other = ['sdscan_009988776655', { id: 'Canon-2', copierIp: '10.0.3.22', enabled: false }];
    const { config, userMap } = copierFiles(receiver, [device, other]);
    assert.equal(userMap, 'sdscan_001122334455 = scan21\n');
    assert.ok(config.includes('username map = /etc/samba/copiers.map'));
    assert.ok(config.includes('[scan21]') && config.includes('path = /incoming/sdscan_001122334455/Canon-1'));
    assert.equal(config.match(/hosts allow = 10\.0\.3\.21\n/gu).length, 2);
    assert.equal(config.match(/valid users = sdscan_001122334455\n/gu).length, 2);
    assert.doesNotMatch(config, /netbios aliases|scan22/u);
    for (const rule of ['interfaces = 10.0.3.15', 'bind interfaces only = yes', 'server min protocol = NT1',
        'server max protocol = NT1', 'ntlm auth = ntlmv2-only', 'restrict anonymous = 2', 'guest ok = no',
        'hosts deny = ALL', 'hosts allow = 10.0.3.21', 'valid users = sdscan_001122334455',
        'path = /incoming/sdscan_001122334455', 'force create mode = 0240', '[SC1122334455]']) assert.ok(config.includes(rule), rule);
    assert.doesNotMatch(config, /sdclients|sdscan_009988776655|10\.0\.3\.22|\/data|ScanIntake/u);
    for (const entry of [[other[0], device[1]], ['sdscan_aa1122334455', other[1]], ['root', other[1]],
        [other[0], { copierIp: '10.0.3.15', enabled: true }], [other[0], { copierIp: '10.0.3.22\n[homes]', enabled: true }]]) {
        assert.throws(() => copierFiles(receiver, [device, entry]));
    }
    assert.throws(() => copierFiles(receiver, [[device[0], { ...device[1], id: '../Other' }]]));
    const create = { action: 'scanner-create', id: 'Canon', store: '1', copierIp: '10.0.3.21', account: device[0], password: 'z'.repeat(14) };
    validateRequest(create, '1', receiver);
    validateRequest({ ...create, action: 'scanner-rotate', disabled: true }, '1', receiver);
    assert.throws(() => validateRequest(create, '1'));
    assert.throws(() => validateRequest({ action: 'copier-health' }, '1'));
    for (const change of [{ copierIp: '10.0.2.2' }, { store: '2' }, { password: 'z'.repeat(13) + '\n' }, { account: 'sdpc_001122334455' }]) {
        assert.throws(() => validateRequest({ ...create, ...change }, '1', receiver));
    }
});

test('Canon names survive receiver lease changes and distinguish matching last octets across a /20', () => {
    const a = { id: 'Canon-A', copierIp: '10.4.1.16', enabled: true };
    const b = { id: 'Canon-B', copierIp: '10.4.0.16', enabled: true };
    const devices = [['sdscan_001122334455', a], ['sdscan_009988776655', b]];
    const scan = { id: a.id, account: devices[0][0], storeId: '1', smb1: true, reservedAddress: a.copierIp };
    for (const copierReceiver of ['10.4.0.31/20', '10.4.0.32/20']) {
        const { config, userMap } = copierFiles(copierReceiver, devices, 'DriveOSPilot');
        const setup = scannerSetup(scan, { serverName: 'DriveOSPilot', shareName: 'Store', encryptedSmb: true,
            copierReceiver, pilotExcluded: ['10.4.0.1'] });
        assert.equal(setup.hostName, '\\\\DRIVEOSPIL-SCAN\\scan272');
        assert.ok(config.includes('netbios aliases = DRIVEOSPIL-SCAN'));
        assert.equal(userMap, 'sdscan_001122334455 = scan272\nsdscan_009988776655 = scan16\n');
        assert.equal(setup.username, setup.share);
        assert.equal(setup.username, 'scan272');
        assert.equal(setup.ipHostName, '\\\\' + copierReceiver.split('/')[0] + '\\scan272');
    }
    assert.throws(() => copierFiles('10.4.0.31/20', devices, 'bad\nname'));
});

test('appliance publishes only the assigned store and keeps service state outside the share', () => {
    const { config, brand } = settings(seed, ip);
    assert.deepEqual(config.storeRoots, { 1: '/data/shares/Drive/Stores/1' });
    assert.deepEqual(config.scanners, []);
    for (const path of [config.scanStateRoot, config.office.cacheRoot, config.backupStateRoot]) {
        assert.ok(path.startsWith('/data/state/web/'));
    }
    assert.deepEqual(services(seed, config), {});
    assert.ok(!config.enrollmentRoot.startsWith(brand.filesRoot));
    assert.deepEqual(config.originTls.allowedAddresses, [seed.connector]);
    assert.equal(config.originTls.listenAddress, ip);
    const summary = effectiveSettings(config, { storeIds: ['1', '2'] });
    assert.equal(summary.share, '\\\\DriveTest\\Drive');
    assert.deepEqual(summary.stores, ['1']);
    const smb = sambaConfig(seed, brand, ip);
    for (const rule of ['hosts allow = 10.0.2.0/24', 'valid users = @sdclients', 'guest ok = no',
        'server signing = mandatory', 'server smb encrypt = required', 'follow symlinks = no',
        'path = /data/shares/Drive/Stores', 'smb ports = 445']) assert.ok(smb.includes(rule));
    assert.equal(smb.match(/^\[/gmu).length, 3);
    const intake = smb.split('[ScanIntake]')[1];
    assert.match(intake, /path = \/data\/intake\/%U/u);
    assert.match(intake, /valid users = @sdscanners/u);
    assert.match(intake, /force create mode = 0240/u);
});

test('appliance rejects unsafe setup media before using values in paths or Samba configuration', () => {
    for (const patch of [{ version: 2 }, { server: 'Bad\nserver' }, { server: '-name' }, { share: 'global' },
        { share: 'printers' }, { share: 'homes' }, { share: 'scanINTAKE' }, { share: '../data' }, { store: '0' }, { store: 1 },
        { network: '10.0.0.0/7' }, { network: '172.16.0.0/11' }, { network: '192.168.0.0/15' },
        { network: '192.168.1.0/24\n[global]' }, { connector: '127.0.0.1' }, { connector: '8.8.8.8' },
        { publicOrigin: 'http://drive.example.test' }, { employeeOrigin: 'https://x:y@example.test' },
        { employeeServer: 'https://example.test/api' }, { storeRoots: { 1: '/etc' } }]) {
        assert.throws(() => settings({ ...seed, ...patch }, ip), JSON.stringify(patch));
    }
    for (const invalid of ['::1', '169.254.2.3', '0.0.0.0', '8.8.8.8']) assert.throws(() => settings(seed, invalid));
});

test('privileged appliance broker restricts operations, account names, secrets and store scope', () => {
    const account = 'sdpc_1234abcdefab';
    const create = { action: 'create', account, stores: ['1'], password: 'Sd!9' + 'x'.repeat(40) };
    validateRequest(create, '1');
    validateRequest({ action: 'revoke', account }, '1');
    validateRequest({ action: 'workstation-activity', accounts: [account] }, '1');
    validateRequest({ action: 'health' }, '1');
    for (const patch of [{ action: 'scanner-create' }, { account: '-x' }, { account: 'root' },
        { stores: ['2'] }, { stores: ['1', '2'] }, { password: 'Sd!9' + 'x'.repeat(39) + '\n' },
        { action: 'workstation-activity', accounts: ['root'] }, { action: 'revoke', account: 'sdweb' }]) {
        assert.throws(() => validateRequest({ ...create, ...patch }, '1'));
    }
    assert.equal(validAccount('sdpc_1234abcdefab/..'), false);
});

test('only independently validated scanner identities can request private drop folders and existing file checks', () => {
    const account = 'sdscan_012345abcdef';
    const password = 'Sd!9' + 'z'.repeat(32);
    const create = { action: 'scanner-create', account, password, id: 'Front_2', store: '1' };
    validateRequest(create, '1');
    const job = 'scan-2026-01-09T10-00-00-00000000-0000-0000-0000-000000000000.pdf';
    validateRequest({ ...create, action: 'scanner-closed', job }, '1');
    for (const action of ['scanner-enable', 'scanner-disable']) validateRequest({ account, action }, '1');
    validateRequest({ account, action: 'scanner-rotate', password, disabled: true }, '1');
    for (const patch of [{ id: 'Credentials' }, { id: '../file' }, { account: 'sdpc_012345abcdef' }, { account: 'root' },
        { store: '2' }, { action: 'scanner-closed', job: '../' + job }, { action: 'scanner-rotate', disabled: 0 },
        { password: password + '\n' }, { action: 'revoke' }]) {
        assert.throws(() => validateRequest({ ...create, ...patch }, '1'));
    }
});

test('private setup binds a store pair and backup target without exposing service credentials', () => {
    const installation = { ...seed, servicesId: 'a'.repeat(32) };
    const sync = { name: 'West', store: '2', origin: 'https://peer.example.test', publish: 'a'.repeat(64),
        token: 'b'.repeat(64), clientId: 'access-test-id', clientSecret: 'private-access' };
    const oneDrive = { tenantId: 'company.test', clientId: 'app', clientSecret: 'private-backup', driveId: 'b!a', folderId: 'abc' };
    const options = { version: 1, store: '1', server: seed.server, servicesId: installation.servicesId, sync, oneDrive };
    function load(value) {
        const { config } = settings(installation, ip);
        return { env: services(installation, config, value), config };
    }
    const { env, config } = load(options);
    const updated = { ...options, sync: 'keep', oneDrive: { ...oneDrive, clientSecret: 'new-secret' } };
    const merged = mergeServices(installation, options, updated);
    assert.deepEqual(merged.sync, sync);
    assert.equal(load(merged).env.SMARTDRIVE_ONEDRIVE_CLIENT_SECRET, 'new-secret');
    assert.throws(() => mergeServices(installation, { ...options, store: '3' }, updated));
    assert.equal(mergeServices(installation, options, { ...options, sync: null }).sync, null);
    assert.equal(JSON.parse(env.SMARTDRIVE_SYNC_JSON).peers[2].token, sync.token);
    assert.equal(env.SMARTDRIVE_ONEDRIVE_CLIENT_SECRET, oneDrive.clientSecret);
    assert.deepEqual(config.crossStore, { publish: ['1'], peers: [{ store: '2', origin: sync.origin }] });
    assert.equal(config.storeNames[2], 'West');
    assert.deepEqual(Object.keys(config.storeRoots), ['1']);
    const publicFields = JSON.stringify([config, effectiveSettings(config, { storeIds: ['1','2'] })]);
    for (const secret of [sync.publish, sync.token, sync.clientId, sync.clientSecret, oneDrive.clientSecret]) {
        assert.ok(!publicFields.includes(secret));
    }
    assert.ok(config.recoveryRoot.startsWith('/data/state/web/onedrive/'));
    const target = patch => load({ ...options, oneDrive: { ...oneDrive, ...patch } }).config.oneDriveStateRoot;
    assert.equal(target({ clientSecret: 'rotated' }), config.oneDriveStateRoot);
    assert.notEqual(target({ folderId: 'another' }), config.oneDriveStateRoot);
    assert.equal(load({ ...options, oneDrive: null }).config.oneDrive, undefined);
    assert.equal(load({ ...options, sync: null }).config.crossStore, undefined);
    assert.throws(() => load(undefined));
    for (const patch of [{ store: '2' }, { server: 'Another' }, { servicesId: null }, { version: 2 },
        { oneDrive: { ...oneDrive, clientSecret: '' } }, { oneDrive: { ...oneDrive, driveId: '../data' } },
        ...[{ store: '1' }, { origin: seed.publicOrigin }, { origin: 'http://example.test' }, { token: sync.publish },
            { clientId: 'abc\n' }, { clientSecret: null }].map(value => ({ sync: { ...sync, ...value } }))]) {
        assert.throws(() => load({ ...options, ...patch }));
    }
});
