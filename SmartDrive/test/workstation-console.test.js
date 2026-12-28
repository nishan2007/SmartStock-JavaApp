import assert from 'node:assert/strict';
import { test } from 'node:test';

// Exercise the actual browser event handlers without an employee session or a live share.
async function openConsole(t, panel) {
    const node = () => ({
        children: [], dataset: {}, textContent: '', value: '',
        append(...items) {
            if (this === get('scannerStore') && !this.children.length) this.value = items[0].value;
            this.children.push(...items);
        },
        replaceChildren(...items) { this.children = items;this.textContent = '';this.value = ''; },
        get options() { return this.children; },
        querySelector(selector) { return selector === 'button' ? this : null; },
        close() {}, reset() {}, removeAttribute() {},
        setAttribute() {}
    });
    const elements = new Map();
    function get(id) {
        if (!elements.has(id)) elements.set(id, node());
        return elements.get(id);
    }
    const tab = node();
    tab.dataset.panel = panel;
    get('scannerProtocol').querySelector = () => get('legacyOption');
    get('managementNav').querySelectorAll = () => [tab];
    const document = { getElementById: get, createElement: node, createTextNode: text => ({ textContent: text }),
        querySelectorAll: () => [] };
    const requests = [];
    const devices = [];
    const stores = [{ store: '1' }, { store: '2' }, { store: '3', manage: false }];
    const responses = {
        branding: { name: 'Test' }, 'account/auth/session': {}, session: { canManage: true },
        'management/status': { service: 'running', stores: [], scanners: [], dependencies: { copiers: { state: 'idle' } } },
        stores, 'management/workstations': devices, 'management/scanners': [],
        'management/settings': { copierReceiver: '192.168.80.1/24', restrictedPilot: true },
        'account/auth/logout': {}, 'account/auth/login': {}
    };
    t.mock.method(globalThis, 'fetch', async (url, options) => {
        const path = url.slice('./api/'.length);
        const body = options.body && JSON.parse(options.body);
        requests.push({ path, body });
        if (path === 'management/workstations/enroll') {
            const expiresAt = new Date(Date.now() + 900000).toISOString();
            devices.push({ id: 'test', name: body.name, stores: body.stores, status: 'issued', expiresAt });
            return Response.json({ id: 'test', code: 'example', expiresAt });
        }
        assert.ok(Object.hasOwn(responses, path), path);
        if (typeof responses[path] === 'function') return responses[path]();
        return Response.json(responses[path]);
    });
    let warning;
    const globals = { document, location: new URL('https://example.invalid/'), confirm(message) { warning = message;return false; } };
    for (const [key, value] of Object.entries(globals)) {
        const previous = Object.getOwnPropertyDescriptor(globalThis, key);
        t.after(() => { if (previous) Object.defineProperty(globalThis, key, previous);else delete globalThis[key]; });
        globalThis[key] = value;
    }
    await import('../web/app.js?' + encodeURIComponent(t.name));
    const event = { preventDefault() {} };
    return { get, tab, event, requests, devices, responses, warning: () => warning };
}

test('Drive Console loads workstation access on entry and shows current copier and enrollment states', async t => {
    const { get, tab, event, requests, devices, responses, warning } = await openConsole(t, 'workstations');
    await get('managementTab').onclick(event);
    assert.ok(get('health').children.some(row => row.textContent.includes('Idle. Add or enable a copier')));
    await tab.onclick(event);
    assert.equal(get('notice').textContent, '');
    assert.deepEqual(get('workstationStore').options.map(option => option.value), ['1', '2']);
    assert.equal(get('workstationList').textContent, 'No enrolled workstations.');
    get('workstationStore').value = '2';
    get('workstationName').value = 'Test PC';
    await get('enrollWorkstation').onsubmit(event);
    assert.equal(get('notice').textContent, '');
    assert.deepEqual(requests.filter(r => r.path === 'management/workstations/enroll').map(r => r.body),
        [{ name: 'Test PC', stores: ['2'] }]);
    assert.equal(get('workstationStore').value, '2');
    assert.match(get('workstationList').children[0].children[0].textContent, /Test PC · Stores 2 · issued/u);
    assert.match(get('setupCode').textContent, /example/u);
    await get('loadWorkstations').onclick(event);
    assert.match(get('setupCode').textContent, /example/u, 'An unused, current code survives refresh');
    devices[0].status = 'active';
    get('managementNav').querySelector = () => tab;
    responses['management/status'].dependencies.copiers.state = 'ready';
    await get('managementTab').onclick(event);
    assert.ok(get('health').children.some(row => row.textContent.includes('Listening for enrolled copiers')));
    assert.match(get('workstationList').children[0].children[0].textContent, /active/u);
    assert.equal(get('setupCode').textContent, '');
    await get('workstationList').children[0].children[1].onclick(event);
    assert.match(warning(), /Test PC.*disconnect/u);
    assert.ok(!requests.some(r => r.path === 'management/workstations/revoke'), 'Cancel must not revoke access');
});

test('reopening Scanners after sign-in reloads the current manager’s stores and the Canon receiver', async t => {
    const { get, tab, event, requests, responses } = await openConsole(t, 'scanners');
    await tab.onclick(event);
    assert.deepEqual(get('scannerStore').options.map(option => option.value), ['1', '2']);
    get('managementNav').querySelector = () => tab;
    await get('logout').onclick(event);
    assert.equal(get('scannerStore').options.length, 0);
    assert.equal(get('scannerNetwork').hidden, true);
    responses.stores = [{ store: '3', manage: false, mirror: true }, { store: '2', manage: true }];
    await get('login').onsubmit(event);
    await get('managementTab').onclick(event);
    assert.equal(get('notice').textContent, '');
    assert.deepEqual(get('scannerStore').options.map(option => option.value), ['2']);
    assert.equal(get('scannerStore').value, '2');
    assert.equal(get('scannerNetwork').hidden, false);
    assert.match(get('legacyOption').textContent, /restricted LAN pilot/u);
    assert.ok(!requests.some(r => r.path === 'management/scanner-enroll'));
});

test('scanner setup explains missing stores or settings, blocks submission and recovers without losing input', async t => {
    const { get, tab, event, requests, responses } = await openConsole(t, 'scanners');
    const form = get('enrollScanner');
    const submit = form.querySelector('button');
    const refresh = get('loadScannerControls');
    const status = get('scannerLoadStatus');
    responses.stores = [{ store: '5', manage: false }];
    await tab.onclick(event);
    assert.match(status.textContent, /No local stores/u);
    assert.ok(submit.disabled);
    await form.onsubmit(event);
    get('scannerId').value = 'FrontOffice';
    responses.stores = [{ store: '1', manage: true }];
    const settings = responses['management/settings'];
    responses['management/settings'] = () => Response.json({ error: 'Service unavailable' }, { status: 503 });
    await refresh.onclick(event);
    assert.match(status.textContent, /Refresh scanners and stores/u);
    assert.ok(submit.disabled);
    await form.onsubmit(event);
    assert.ok(!requests.some(r => r.path === 'management/scanner-enroll'));
    responses['management/settings'] = settings;
    await refresh.onclick(event);
    assert.equal(get('scannerId').value, 'FrontOffice');
    assert.equal(get('scannerStore').value, '1');
    assert.equal(get('scannerNetwork').hidden, false);
    assert.equal(submit.disabled, false);
    assert.equal(status.textContent, '');
});

test('Canon enrollment and rotation show the short login and clear the one-time card on close', async t => {
    const { get, tab, event, responses, requests } = await openConsole(t, 'scanners');
    const setup = { hostName: '\\\\TEST-SCAN\\scan25', ipHostName: '\\\\192.168.80.1\\scan25',
        username: 'scan25', folderPath: '', steps: [] };
    const card = get('scannerCredential');
    card.showModal = () => { card.open = true; };
    card.close = () => { card.open = false;card.onclose(); };
    await tab.onclick(event);
    get('scannerProtocol').value = 'smb1';
    get('scannerId').value = 'Canon';
    get('scannerAddress').value = '192.168.80.25';
    responses['management/scanner-enroll'] = { setup, account: 'internal', password: 'sample' };
    responses['management/scanners'] = [{ id: 'Canon', setup, credentialState: 'active' }];
    await get('enrollScanner').onsubmit(event);
    assert.ok(requests.find(request => request.path === 'management/scanner-enroll').body.smb1);
    assert.equal(card.open, true);
    assert.equal(get('scannerCredentialAccount').textContent, 'scan25');
    assert.equal(get('scannerHostName').textContent, setup.hostName);
    assert.equal(get('scannerFolderPath').textContent, 'Leave blank');
    assert.equal(get('scannerIpFallback').hidden, false);
    assert.equal(get('scannerIpFallback').open, false);
    assert.equal(get('scannerIpHostName').textContent, setup.ipHostName);
    assert.equal(get('scannerPassword').type, 'password');
    get('revealScannerPassword').onclick();
    assert.equal(get('scannerPassword').type, 'text');
    assert.equal(get('scannerPassword').value, 'sample');
    get('scannerIpFallback').open = true;
    get('closeScannerCredential').onclick();
    assert.equal(get('scannerPassword').value, '');
    assert.equal(get('scannerCredentialAccount').textContent, '');
    assert.equal(get('scannerIpHostName').textContent, '');
    assert.equal(get('scannerIpFallback').open, false);
    const [row, details] = get('scannerControls').children;
    assert.ok(details.children.some(line => line.textContent === 'User Name: scan25'));
    assert.ok(details.children.some(line => line.textContent === 'Folder Path: Leave blank'));
    t.mock.method(globalThis, 'confirm', () => true);
    responses['management/scanner-rotate'] = { account: 'internal', password: 'replacement', disabled: true };
    await row.children.find(control => control.textContent === 'Rotate password').onclick(event);
    assert.equal(card.open, true);
    assert.equal(get('scannerCredentialAccount').textContent, 'scan25');
    assert.equal(get('scannerLoginDisabled').hidden, false);
    assert.equal(get('scannerPassword').type, 'password');
    assert.equal(get('scannerPassword').value, 'replacement');
    card.close();
    assert.equal(get('scannerPassword').value, '');
});
