import test from 'node:test';
import assert from 'node:assert/strict';
import worker from '../src/index.mjs';

const origin = 'https://osv.deckers.gy';
const instance = '23fcb44f-ce9b-4dbf-b19b-aec7a90d418c';
const token = 'a'.repeat(43);
const endpoint = origin + '/api?instance=' + instance;

test('serves the protected entry page without proxying another hostname', async () => {
  const env = { ASSETS: { fetch: () => new Response('entry') } };
  const page = await worker.fetch(new Request(origin), env);
  assert.equal(await page.text(), 'entry');
  assert.match(page.headers.get('Content-Security-Policy'), /frame-ancestors 'none'/);
  assert.equal((await worker.fetch(new Request('https://unrelated.example/'), env)).status, 404);
});

test('proxies only the permit operation and preserves the store-assigned number', async () => {
  const request = new Request(endpoint, {
    method: 'POST', headers: { Origin: origin, 'Content-Type': 'application/json' },
    body: JSON.stringify({ action: 'SUBMIT', token, portal: 'unrelated', payload: { values: {} } }),
  });
  const result = await worker.fetch(request, { STOREFRONT: { fetch(url, options) {
    assert.equal(url.toString(), 'https://www.deckers.gy/shop/template-submit/api?instance=' + instance);
    assert.equal(options.headers.Origin, 'https://www.deckers.gy');
    assert.equal(JSON.parse(options.body).portal, 'OREALLA');
    return Response.json({ permitNumber: 'OSV-0001' });
  } } });
  assert.equal(result.headers.get('Cache-Control'), 'no-store');
  assert.deepEqual(await result.json(), { permitNumber: 'OSV-0001' });
});

test('rejects cross-origin posts, staff operations, and oversized uploads before the store binding', async () => {
  const post = (value, caller = origin) => new Request(endpoint, {
    method: 'POST', headers: { Origin: caller, 'Content-Type': 'application/json' }, body: JSON.stringify(value),
  });
  const denied = { STOREFRONT: { fetch() { assert.fail('Rejected requests cannot reach the storefront'); } } };
  assert.equal((await worker.fetch(post({ action: 'INFO', token }, 'https://unrelated.example'), denied)).status, 403);
  assert.equal((await worker.fetch(post({ action: 'QUEUE_LIST', token }), denied)).status, 400);
  assert.equal((await worker.fetch(post({ action: 'SUBMIT', token, photo: 'a'.repeat(3 * 1024 * 1024) }), denied)).status, 413);
});

test('shares confirmed colors with another signed-in user on the same store only', async () => {
  const stores = new Map();
  let lookups = 0;
  const env = {
    EYE_COLORS: { getByName(name) {
      lookups++;
      if (!stores.has(name)) stores.set(name, new Set());
      const colors = stores.get(name);
      return { remember: color => colors.add(color), list: () => [...colors] };
    } },
    STOREFRONT: { fetch(url, options) {
      const input = JSON.parse(options.body);
      if (input.session === 'denied') return Response.json({ message: 'Sign in.' }, { status: 403 });
      if (input.action === 'SUBMIT') return Response.json({ received: true, permitNumber: 'OSV-0017' });
      return Response.json({ form: { fields: { eyeColor: 'Eye color' }, schema: 'current' } });
    } },
  };
  const post = (body, target = endpoint) => worker.fetch(new Request(target, {
    method: 'POST', headers: { Origin: origin, 'Content-Type': 'application/json' },
    body: JSON.stringify({ token, ...body }),
  }), env);

  const submit = { action: 'SUBMIT', session: 'writer', payload: { values: { eyeColor: '  Light   Hazel  ' } } };
  assert.equal((await post({ ...submit, session: 'denied' })).status, 403);
  assert.equal((await post({ action: 'FORM', session: 'denied' })).status, 403);
  assert.equal(lookups, 0);
  const receipt = await post(submit);
  assert.deepEqual(await receipt.json(), { received: true, permitNumber: 'OSV-0017' });
  await post(submit);

  const refreshed = await post({ action: 'FORM', session: 'reader' });
  assert.equal(refreshed.headers.get('Cache-Control'), 'no-store');
  assert.deepEqual((await refreshed.json()).form, {
    fields: { eyeColor: 'Eye color' }, schema: 'current', eyeColors: ['LIGHT HAZEL'],
  });
  const otherStore = await post({ action: 'LOGIN' }, origin + '/api?instance=23fcb44f-ce9b-4dbf-b19b-aec7a90d419c');
  assert.deepEqual((await otherStore.json()).form.eyeColors, []);
});
