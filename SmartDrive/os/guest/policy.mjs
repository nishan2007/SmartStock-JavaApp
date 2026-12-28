import { isIPv4 } from 'node:net';
import { createHash } from 'node:crypto';
import { resolveBranding } from '../../src/branding.js';
import { checkCopierAddress, ipv4Range } from '../../src/scanner-setup.js';

function privateAddress(ip, prefix = 32) {
    if (!isIPv4(ip) || !Number.isInteger(prefix) || prefix > 32) return false;
    const [a, b] = ip.split('.').map(Number);
    return (a === 10 && prefix >= 8) || (a === 172 && b >= 16 && b <= 31 && prefix >= 12)
        || (a === 192 && b === 168 && prefix >= 16);
}

function origin(value) {
    const url = new URL(value);
    if (url.protocol !== 'https:' || ![url.origin, url.origin + '/'].includes(value) ||
        !/^[a-z0-9.-]+$/u.test(url.hostname)) throw new Error('Invalid HTTPS origin.');
    return url.origin;
}

// The normal two-NIC installation still requires a non-overlapping network.
// A LAN pilot uses a DHCP-only second NIC and an additional Hyper-V ACL.
// Never infer pilot mode from overlapping ranges or an invalid static address.
export function copierSettings(seed, staffCidr, lease) {
    if (!Object.hasOwn(seed, 'copier')) return;
    const link = seed.copier;
    const mac = value => typeof value === 'string' && /^[0-9a-f][02468ace][0-9a-f]{10}$/u.test(value) && value !== '000000000000';
    if (!link || Object.keys(link).length !== 3 || !mac(link.mac) || !mac(link.staffMac) || link.mac === link.staffMac) {
        throw new Error('Use separate, explicitly identified copier and staff network adapters.');
    }
    if (Object.hasOwn(link, 'pilotDhcpServer')) {
        const lan = ipv4Range(seed.network);
        const host = value => {
            if (!isIPv4(value)) return false;
            const ip = ipv4Range(value + '/32');
            return ip.number > lan.first && ip.number < lan.last;
        };
        if (!privateAddress(lan.ip, lan.prefix) || lan.prefix < 16 || !host(link.pilotDhcpServer) ||
            !host(seed.connector) || link.pilotDhcpServer === seed.connector) {
            throw new Error('Invalid restricted pilot network or DHCP server.');
        }
        if (!staffCidr && !lease) return link; // Before either DHCP client starts.
        const acquired = ipv4Range(lease);
        const staff = staffCidr && ipv4Range(staffCidr);
        if (!host(acquired.ip) || acquired.prefix !== lan.prefix ||
            [link.pilotDhcpServer, seed.connector].includes(acquired.ip) ||
            (staff && (!host(staff.ip) || staff.prefix !== lan.prefix ||
                [link.pilotDhcpServer, seed.connector, acquired.ip].includes(staff.ip)))) {
            throw new Error('Unexpected address or subnet on a restricted pilot adapter.');
        }
        return { ...link, receiver: lease };
    }
    const lan = ipv4Range(link.receiver);
    if (!privateAddress(lan.ip, lan.prefix) || lan.number === lan.first || lan.number === lan.last) {
        throw new Error('Use a private host IPv4 address and prefix for the copier receiver.');
    }
    for (const value of [seed.network, seed.connector + '/32', staffCidr].filter(Boolean)) {
        const other = ipv4Range(value);
        if (lan.first <= other.last && other.first <= lan.last) throw new Error('Copier and staff networks overlap.');
    }
    return link;
}

export function settings(seed, address, staffCidr = address + '/32', lease) {
    const fields = ['version', 'server', 'share', 'store', 'name', 'network', 'connector', 'publicOrigin', 'employeeOrigin', 'employeeServer'];
    if (Object.hasOwn(seed, 'servicesId')) {
        if (!/^[a-f0-9]{32}$/u.test(seed.servicesId)) throw new Error('Invalid service binding.');
        fields.push('servicesId');
    }
    const copier = copierSettings(seed, staffCidr, lease);
    if (seed.version !== 1 || Object.keys(seed).length !== fields.length + (copier ? 1 : 0) ||
        !fields.slice(1).every(key => typeof seed[key] === 'string') ||
        !/^[a-zA-Z][a-zA-Z0-9-]{0,14}$/u.test(seed.server) || seed.server.endsWith('-') ||
        !/^[1-9]\d{0,8}$/u.test(seed.store) || !seed.name.trim() || seed.name.length > 100 ||
        /[\x00-\x1f\x7f]/u.test(seed.name) || /^(scanintake|global|homes|printers|con|prn|aux|nul|com[1-9]|lpt[1-9])$/iu.test(seed.share)) {
        throw new Error('Invalid SmartDrive OS store configuration.');
    }
    const [network, prefix] = seed.network.split('/');
    if (!/^[0-9.]+\/[1-9]\d?$/u.test(seed.network) || !privateAddress(network, Number(prefix)) ||
        !privateAddress(address) || !privateAddress(seed.connector)) throw new Error('Use private LAN addresses.');
    const config = {
        platform: 'smartdrive-os', installationName: seed.share, dataParent: '/data/shares',
        serverName: seed.server, storeNames: { [seed.store]: seed.name },
        publicOrigin: origin(seed.publicOrigin), employeeOrigin: origin(seed.employeeOrigin),
        employeeServer: origin(seed.employeeServer),
        originTls: {
            listenAddress: address, allowedAddresses: [seed.connector],
            certificatePath: '/run/drive/cert.pem', privateKeyPath: '/run/drive/key.pem'
        },
        enrollmentRoot: '/data/state/web/enrollment', backupStateRoot: '/data/state/web/audit',
        scanStateRoot: '/data/state/web/scanners', scanners: [],
        ...(copier ? { copierReceiver: copier.receiver } : {}),
        ...(copier?.pilotDhcpServer ? { pilotExcluded: [address, seed.connector, copier.pilotDhcpServer] } : {}),
        office: { cacheRoot: '/data/state/web/office', maxCacheBytes: 1024 ** 3 }
    };
    const brand = resolveBranding(config);
    config.storeRoots = { [seed.store]: brand.filesRoot + '/' + seed.store };
    return { config, brand };
}

// A maintenance DVD may update only one integration. Never persist the
// placeholder or import credentials from a differently bound installation.
export function mergeServices(seed, saved, supplied) {
    if (supplied === undefined) return saved;
    const result = { ...supplied };
    for (const field of ['sync', 'oneDrive']) {
        if (result[field] !== 'keep') continue;
        if (saved && (saved.version !== 1 || saved.server !== seed.server || saved.store !== seed.store ||
            saved.servicesId !== (seed.servicesId ?? null))) throw new Error('Mismatched saved service binding.');
        result[field] = saved?.[field] ?? null;
    }
    return result;
}

// Validate the private DVD independently of the wizard. Only non-secret fields
// go into the installation JSON. Never derive executable paths from this input.
export function services(seed, config, options) {
    const env = {};
    if (options === undefined && !seed.servicesId) return env;
    const validText = (value, max = 512) => typeof value === 'string' && value.length <= max &&
        value.trim() && !/[\x00-\x1f\x7f]/u.test(value);
    const validKey = value => typeof value === 'string' && /^[a-f0-9]{64}$/u.test(value);
    const exact = (value, fields) => value && typeof value === 'object' && !Array.isArray(value) &&
        Object.keys(value).length === fields.length && fields.every(field => Object.hasOwn(value, field));
    if (!exact(options, ['version','server','store','servicesId','sync','oneDrive']) || options.version !== 1 ||
        options.server !== seed.server || options.store !== seed.store ||
        options.servicesId !== (seed.servicesId ?? null)) throw new Error('Missing or mismatched private services configuration.');
    const { sync, oneDrive } = options;
    if (sync !== null) {
        if (!exact(sync, ['store','name','origin','publish','token','clientId','clientSecret']) ||
            typeof sync.store !== 'string' || !/^[1-9]\d{0,8}$/u.test(sync.store) || sync.store === seed.store ||
            !validText(sync.name, 100) || !validText(sync.origin) || origin(sync.origin) === config.publicOrigin ||
            !validKey(sync.publish) || !validKey(sync.token) || sync.publish === sync.token ||
            !validText(sync.clientId) || !validText(sync.clientSecret)) throw new Error('Invalid store pair.');
        config.storeNames[sync.store] = sync.name;
        config.crossStore = { publish: [seed.store], peers: [{ store: sync.store, origin: origin(sync.origin) }] };
        env.SMARTDRIVE_SYNC_JSON = JSON.stringify({ publish: { [seed.store]: sync.publish },
            peers: { [sync.store]: { token: sync.token, clientId: sync.clientId, clientSecret: sync.clientSecret } } });
    }
    if (oneDrive !== null) {
        const fields = ['tenantId','clientId','driveId','folderId','clientSecret'];
        if (!exact(oneDrive, fields) || !fields.every(field => validText(oneDrive[field])) ||
            !fields.slice(0, 4).every(field => /^[A-Za-z0-9_!.-]+$/u.test(oneDrive[field]) &&
                !['.', '..'].includes(oneDrive[field]))) throw new Error('Invalid company OneDrive settings.');
        const { clientSecret, ...destination } = oneDrive;
        config.oneDrive = destination;
        // A different drive or folder must never inherit another target's
        // pending uploads, selection rules or already-verified records.
        const id = createHash('sha256').update(JSON.stringify(fields.slice(0, 4).map(k => destination[k]))).digest('hex');
        config.oneDriveStateRoot = '/data/state/web/onedrive/' + id;
        config.recoveryRoot = config.oneDriveStateRoot + '/recovery';
        env.SMARTDRIVE_ONEDRIVE_CLIENT_SECRET = clientSecret;
    }
    return env;
}

export function sambaConfig(seed, brand, address) {
    return `[global]
    server role = standalone server
    netbios name = ${seed.server}
    interfaces = ${address}
    bind interfaces only = yes
    hosts allow = ${seed.network}
    hosts deny = ALL
    smb ports = 445
    disable netbios = yes
    server min protocol = SMB3_00
    server signing = mandatory
    server smb encrypt = required
    map to guest = Never
    passdb backend = tdbsam
    private dir = /data/state/samba/private
    state directory = /data/state/samba
    load printers = no
    disable spoolss = yes
    printcap name = /dev/null
    logging = stdout
[${brand.shareName}]
    path = ${brand.filesRoot}
    valid users = @sdclients
    force user = sdshare
    force group = sdread
    read only = no
    guest ok = no
    follow symlinks = no
    wide links = no
    nt acl support = no
    create mask = 0640
    force create mode = 0640
    directory mask = 0750
    force directory mode = 0750
[ScanIntake]
    path = /data/intake/%U
    valid users = @sdscanners
    force group = sdread
    read only = no
    browseable = no
    guest ok = no
    follow symlinks = no
    wide links = no
    nt acl support = no
    create mask = 0240
    force create mode = 0240
    directory mask = 0000
    store dos attributes = no
    map archive = no
`;
}

export function validAccount(name) {
    return typeof name === 'string' && /^sdpc_[a-f0-9]{12}$/u.test(name);
}

export function scannerAccount(name) {
    return typeof name === 'string' && /^sdscan_[a-f0-9]{12}$/u.test(name);
}

export function scannerId(id) {
    return typeof id === 'string' && /^[A-Za-z0-9][A-Za-z0-9_-]{0,47}$/u.test(id) &&
        !/^(credentials|con|prn|aux|nul|com[1-9]|lpt[1-9])$/iu.test(id);
}

export function validateRequest(request, store, receiver) {
    const { action, account, password, accounts, stores } = request;
    if (action === 'health') return;
    if (action === 'copier-health' && receiver) return;
    if (scannerAccount(account)) {
        const legacy = Object.hasOwn(request, 'copierIp');
        if (legacy) checkCopierAddress(receiver, request.copierIp);
        const credential = typeof password === 'string' && (legacy
            ? /^[A-Za-z0-9_-]{14}$/u.test(password) : /^Sd!9[A-Za-z0-9_-]{32}$/u.test(password));
        if (action === 'scanner-create' && scannerId(request.id) && request.store === store && credential) return;
        if (action === 'scanner-rotate' && credential && typeof request.disabled === 'boolean') return;
        if (action === 'scanner-enable' || action === 'scanner-disable') return;
        if (action === 'scanner-closed' && scannerId(request.id) && typeof request.job === 'string' &&
            /^scan-[0-9T-]{19}-[a-f0-9-]{36}\.(pdf|jpe?g|tiff?)$/u.test(request.job)) return;
    }
    if (action === 'workstation-activity' && Array.isArray(accounts) && accounts.length <= 128 &&
        accounts.every(validAccount)) return;
    if (validAccount(account) && (action === 'revoke' || action === 'create' &&
        typeof password === 'string' && /^Sd!9[A-Za-z0-9_-]{40}$/u.test(password) &&
        Array.isArray(stores) && stores.length === 1 && stores[0] === store)) return;
    throw new Error('Invalid account request.');
}
