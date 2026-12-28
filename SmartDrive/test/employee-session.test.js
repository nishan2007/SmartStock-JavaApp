import assert from 'node:assert/strict';
import { test } from 'node:test';
import { smartStockEmployees } from '../src/employee-session.js';
import { driveServer } from '../src/server.js';

test('a new browser must pair and sign in, then lose management access when the store revokes it', async t => {
    const origin = 'https://drive.example';
    const device = 'ss_mobile_device=' + 'd'.repeat(43);
    const user = 'ss_employee=' + 'u'.repeat(43);
    let approved = false;
    const employees = smartStockEmployees({
        publicOrigin: origin, employeeOrigin: 'https://staff.example', employeeServer: 'https://store.example'
    }, async (url, { headers, body }) => {
        assert.equal(url.origin, 'https://store.example');
        const result = (data, cookie) => {
            const output = Response.json({ ok: true, data });
            if (cookie) output.headers.append('Set-Cookie', cookie + '; Path=/; Secure; HttpOnly; SameSite=Lax');
            output.headers.append('Set-Cookie', 'other=private; Path=/; Secure; HttpOnly');
            output.headers.append('Set-Cookie', 'ss_employee=unencrypted; Path=/');
            output.headers.append('Set-Cookie', 'ss_mobile_device=shared; Domain=example; Secure; HttpOnly');
            return output;
        };
        if (url.pathname === '/employees/mobile-management/pair') {
            assert.deepEqual(JSON.parse(body), { token: 't'.repeat(43) });
            approved = true;
            return result({ paired: true }, device);
        }
        if (!approved || !headers.Cookie.split('; ').includes(device)) return Response.json({ error: { code: 'DEVICE_REQUIRED' } }, { status: 401 });
        if (url.pathname === '/employees/api/v1/auth/drive-login') return result({ csrfToken: 'synthetic' }, user);
        assert.equal(url.pathname, '/employees/api/v1/auth/drive-session');
        assert.ok(headers.Cookie.split('; ').includes(user));
        return result({ userId: 23, storeIds: ['1'], permissions: ['MANAGE_SMARTDRIVE'] });
    });
    const server = driveServer({ employeeSession: employees.session, auth: employees.auth,
        settings: identity => ({ store: identity.storeIds[0], restrictedPilot: true }) });
    await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
    t.after(() => new Promise(resolve => server.close(resolve)));
    const endpoint = 'http://127.0.0.1:' + server.address().port + '/employees/drive/api/';
    const request = (route, cookie, body) => fetch(endpoint + route, {
        headers: { Origin: origin, Cookie: cookie, 'Content-Type': 'application/json' },
        ...(body ? { method: 'POST', body: JSON.stringify(body) } : {})
    });
    assert.equal((await request('account/auth/session', '', {})).status, 401);
    const pair = await request('account/pair', '', { token: 't'.repeat(43) });
    assert.deepEqual(pair.headers.getSetCookie(), [device + '; Path=/; Secure; HttpOnly; SameSite=Lax']);
    assert.equal((await request('management/settings', device)).status, 401);
    const login = await request('account/auth/login', device, {});
    assert.deepEqual(login.headers.getSetCookie(), [user + '; Path=/; Secure; HttpOnly; SameSite=Lax']);
    assert.deepEqual(await (await request('management/settings', device + '; ' + user)).json(), { store: '1', restrictedPilot: true });
    approved = false;
    assert.equal((await request('management/settings', device + '; ' + user)).status, 401);
});

test('managed browser pairing and authorized Drive sessions use only their designated SmartStock routes', async () => {
    const origin = 'https://drive.example';
    const conf = { publicOrigin: origin, employeeOrigin: 'https://employee.example', employeeServer: 'https://stock.example' };
    const device = 'ss_mobile_device=' + 'v'.repeat(43);
    const user = 'ss_employee=' + 'u'.repeat(43);
    const legacy = 'ss_employee_browser=' + 'b'.repeat(43);
    const headers = { origin, cookie: [user, device, legacy, 'secret=ignored'].join('; ') };
    const token = 'x'.repeat(43);
    const calls = [];
    const { auth, session } = smartStockEmployees(conf, async (url, options) => {
        calls.push({ route: url.href, ...options });
        assert.equal(options.headers.Origin, conf.employeeOrigin);
        assert.equal(options.redirect, 'error');
        return Response.json({ ok: true, data: { userId: 1, storeIds: ['1'] } });
    });
    for (const body of [{}, { token: 'short' }, { token: token + '\n' }, { token: [token] }]) {
        assert.equal((await auth({ headers }, 'pair', JSON.stringify(body))).status, 400);
    }
    assert.equal((await auth({ headers: { origin: 'https://other.example' } }, 'pair', JSON.stringify({ token }))).status, 403);
    assert.equal((await auth({ headers }, 'approve-link', '{}')).status, 404);
    for (const cookie of [device, user, device + '; ' + legacy, device + '; ' + user + '; ' + device]) {
        assert.equal(await session({ headers: { cookie } }), null);
    }
    assert.equal(calls.length, 0);
    assert.equal((await auth({ headers }, 'pair', JSON.stringify({ token, url: 'https://invalid.example' }))).status, 200);
    assert.equal(calls[0].route, conf.employeeServer + '/employees/mobile-management/pair');
    assert.equal(calls[0].body, JSON.stringify({ token }));
    assert.equal(calls[0].headers.Cookie, device);
    assert.deepEqual(await session({ headers }), { userId: 1, storeIds: ['1'] });
    assert.equal(calls[1].headers.Cookie, user + '; ' + device);
    assert.equal(calls[1].route, conf.employeeServer + '/employees/api/v1/auth/drive-session');
    assert.equal(await session({ headers: { ...headers, origin: 'https://other.example' } }, true), null);
    await session({ headers: { ...headers, 'x-csrf-token': 'test' } }, true);
    assert.equal(calls.length, 3);
    assert.equal(calls[2].route, conf.employeeServer + '/employees/api/v1/auth/drive-authorize');
    assert.equal(calls[2].headers['X-CSRF-Token'], 'test');
});

test('validates the employee session with SmartStock and forwards only its two cookies', async () => {
    const employee = 'ss_employee=' + 'a'.repeat(40);
    const browser = 'ss_employee_browser=' + 'b'.repeat(40);
    let calls = 0;
    const identity = { userId: 7, storeIds: ['2'], permissions: [] };
    const { session: check } = smartStockEmployees({
        employeeServer: 'https://stock.internal',
        employeeOrigin: 'https://drive.example'
    }, async (url, options) => {
        calls++;
        assert.equal(url.href, 'https://stock.internal/employees/api/v1/auth/drive-session');
        assert.equal(options.headers.Origin, 'https://drive.example');
        assert.equal(options.headers.Cookie, employee + '; ' + browser);
        assert.equal(options.redirect, 'error');
        return calls === 1 ? Response.json({ ok: true, data: identity }) : new Response(null, { status: 403 });
    });
    assert.equal(await check({ headers: { cookie: employee } }), null);
    const request = { headers: { cookie: employee + '; unrelated=private; ' + browser } };
    assert.deepEqual(await check(request), identity);
    assert.equal(await check(request), null);
    assert.equal(calls, 2);
});

test('allows employee sign-in only from the configured browser origin and only for auth routes', async () => {
    let calls = 0;
    const { auth } = smartStockEmployees({
        employeeServer: 'https://stock.internal',
        employeeOrigin: 'https://employee.example',
        publicOrigin: 'https://drive.example'
    }, async (url, options) => {
        calls++;
        assert.equal(url.href, 'https://stock.internal/employees/api/v1/auth/drive-login');
        assert.equal(options.headers.Origin, 'https://employee.example');
        assert.equal(options.body, '{}');
        return Response.json({ ok: true });
    });
    assert.equal((await auth({ headers: { origin: 'https://other.example' } }, 'auth/login', '{}')).status, 403);
    const request = { headers: { origin: 'https://drive.example' } };
    assert.equal((await auth(request, 'history', '{}')).status, 404);
    assert.equal((await auth(request, 'auth/login', '{}')).status, 200);
    assert.equal(calls, 1);
});
