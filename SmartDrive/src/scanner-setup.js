import { isIP, isIPv4 } from 'node:net';

// Only fixed, user-correctable validation messages are safe for API responses.
export class ScannerInputError extends Error {}

export function ipv4Range(cidr) {
    const [ip, bits] = typeof cidr === 'string' ? cidr.split('/') : [];
    if (!isIPv4(ip) || !/^(?:[1-9]|[12]\d|3[0-2])$/u.test(bits) || cidr !== ip + '/' + bits) {
        throw new Error('Invalid IPv4 network.');
    }
    const number = ip.split('.').reduce((a, b) => a * 256 + Number(b), 0);
    const size = 2 ** (32 - Number(bits));
    const first = Math.floor(number / size) * size;
    return { ip, prefix: Number(bits), number, first, last: first + size - 1 };
}

export function checkCopierAddress(receiver, source, pilot = false) {
    if (!receiver || typeof source !== 'string' || !isIPv4(source)) throw new ScannerInputError('A reserved copier IPv4 address is required.');
    const lan = ipv4Range(receiver);
    const { number } = ipv4Range(source + '/32');
    if (number <= lan.first || number >= lan.last || number === lan.number) {
        throw new ScannerInputError('Choose a device on the ' + (pilot ? 'restricted' : 'isolated') +
            ' copier subnet. The receiver, network and broadcast addresses are reserved.');
    }
}

export function copierShare(account) {
    if (!/^sdscan_[a-f0-9]{12}$/u.test(account)) throw new Error('Invalid copier account.');
    // Keep the original destination valid on previously programmed copiers.
    return 'SC' + account.slice(-10);
}

// The host number is unique across the whole receiver subnet, including
// networks wider than /24. A new lease for the receiver does not change it.
export function copierAlias(receiver, address) {
    checkCopierAddress(receiver, address);
    return 'scan' + (ipv4Range(address + '/32').number - ipv4Range(receiver).first);
}

// DHCP option 12, the Samba listener and the Canon setup card must agree.
export function copierHost(server) {
    if (typeof server !== 'string' || !/^[a-zA-Z][a-zA-Z0-9-]{0,14}$/u.test(server) || server.endsWith('-')) {
        throw new Error('Invalid staff hostname.');
    }
    const name = server.slice(0, 10) + '-scan';
    return name.toLowerCase() === server.toLowerCase() ? 'scan-' + server.slice(0, 10) : name;
}

export function scannerMetadata(scanner) {
    const text = (value, fallback, maximum) => {
        const result = value ?? fallback;
        if (typeof result !== 'string' || !result.trim() || result.length > maximum || /[\x00-\x1f\x7f]/u.test(result)) throw new ScannerInputError('Check the scanner name and model.');
        return result.trim();
    };
    const displayName = text(scanner.displayName, scanner.id, 80);
    const model = scanner.model == null ? null : text(scanner.model, '', 120);
    const reservedAddress = scanner.reservedAddress ?? null;
    if (reservedAddress !== null && (typeof reservedAddress !== 'string' || !isIP(reservedAddress))) throw new ScannerInputError('Use a valid reserved scanner IP address.');
    return { displayName, model, reservedAddress };
}

export function scannerSetup(scanner, { serverName, shareName, encryptedSmb = false, copierReceiver, pilotExcluded }) {
    if (typeof serverName !== 'string' || typeof shareName !== 'string' || typeof scanner.id !== 'string' || typeof scanner.account !== 'string' ||
        !/^[A-Za-z][A-Za-z0-9-]{0,14}$/u.test(serverName) || !/^[A-Za-z][A-Za-z0-9_-]{0,39}$/u.test(shareName) ||
        !/^[A-Za-z0-9][A-Za-z0-9_-]{0,47}$/u.test(scanner.id) || !/^sdscan_[a-z0-9_]{1,12}$/u.test(scanner.account) ||
        typeof scanner.storeId !== 'string' || !/^[1-9]\d{0,8}$/u.test(scanner.storeId)) throw new Error('Invalid scanner connection configuration.');
    if (scanner.smb1 === true) {
        if (!encryptedSmb) throw new Error('Legacy intake requires SmartDrive OS.');
        const metadata = scannerMetadata(scanner);
        checkCopierAddress(copierReceiver, metadata.reservedAddress, !!pilotExcluded);
        if (pilotExcluded?.includes(metadata.reservedAddress)) throw new ScannerInputError('This address belongs to a server.');
        const server = ipv4Range(copierReceiver).ip;
        copierShare(scanner.account); // Validate the backing identity, never a user-supplied alias.
        const share = copierAlias(copierReceiver, metadata.reservedAddress);
        const ipHostName = '\\\\' + server + '\\' + share;
        const hostName = pilotExcluded ? '\\\\' + copierHost(serverName).toUpperCase() + '\\' + share : ipHostName;
        return { ...metadata, protocol: 'SMB1 (NT1) with NTLMv2 on the ' + (pilotExcluded ? 'restricted pilot LAN' : 'isolated copier network'), server,
            share, folder: '', username: share, hostName, folderPath: '', destination: hostName,
            ...(pilotExcluded ? { ipHostName } : {}),
            publishedFolder: '\\\\' + serverName + '\\' + shareName + '\\' + scanner.storeId + '\\Scans\\' + scanner.id,
            steps: [
                (pilotExcluded ? 'Confirm the copier’s address in the Hyper-V pilot rules. Reserve the receiver and copier leases. ' :
                    'Connect this copier only to the isolated scanner network. ') + 'Use its reserved address ' + metadata.reservedAddress + '. SMB1 transfers are unencrypted.',
                'Choose Windows (SMB) and NTLMv2. Enter the complete Host Name, leave the folder blank and enter the short user name and current password. Network browsing is disabled.',
                ...(pilotExcluded ? ['If the copier cannot resolve the receiver name, use the IP fallback. Keep the same user and password.'] : []),
                'Send a single-page PDF. Check scanner status and open the published copy from a staff workstation. Files awaiting protection checks stay private.',
                'If delivery fails, check the copier network, reserved IP and NTLMv2 support. Keep SMB1 disabled on Windows and the staff share.'
            ] };
    }
    const protocol = encryptedSmb ? 'SMB3 with encryption and signing' : 'SMB2/3';
    return { ...scannerMetadata(scanner), protocol, server: serverName, share: 'ScanIntake', folder: scanner.id,
        username: serverName + '\\' + scanner.account,
        destination: '\\\\' + serverName + '\\ScanIntake\\' + scanner.id,
        publishedFolder: '\\\\' + serverName + '\\' + shareName + '\\' + scanner.storeId + '\\Scans\\' + scanner.id,
        steps: [
            'Reserve this copier’s actual IP address in DHCP or configure its approved static address. This page does not change DHCP or firewall rules.',
            'In the copier’s Scan and Send address book, create a file destination using ' + protocol + '. Enter the server, share, folder and username shown here, plus the copier’s current password.',
            'Send a one-page test PDF from the copier. A server-side connection check alone cannot verify scanning.',
            'Refresh scanner status, then check the published folder and the file preview in the web app. Malware or format failures go to quarantine.',
            'If no file arrives, check copier credentials, name resolution and the approved network/firewall addresses. If ' + protocol + ' is unavailable, keep access disabled and confirm supported firmware or the isolated intake gateway before proceeding. Do not enable SMB1 on the staff network.'
        ] };
}
