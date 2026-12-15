import {test} from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {runInNewContext} from 'node:vm';

const script = readFileSync(new URL('../../src/shared-mobile/store-network.js', import.meta.url), 'utf8');

test('signed-out status identifies the answering store and rejects a mismatched hostname', async () => {
  const nodes = [];
  function element() {
    return {
      append() {}, prepend() {}, setAttribute() {}, querySelectorAll: () => [],
      classList: {remove() {}, toggle() {}},
      addEventListener(type, listener) { this[type] = listener; }
    };
  }
  let rosehallOnline = true;
  const calls = [];
  runInNewContext(script, {
    document: {querySelector: element, createElement: () => {
      const node = element();
      nodes.push(node);
      return node;
    }, addEventListener() {}},
    window: {addEventListener() {}},
    MutationObserver: class {}, AbortController, setTimeout, clearTimeout,
    async fetch(url, options) {
      calls.push({url, options});
      if (url.endsWith('/store-networks')) return Response.json([{id: 1, name: 'Skeldon'}, {id: 2, name: 'Rosehall'}]);
      // Skeldon's hostname responds with Rosehall's identity and must be ignored.
      if (url.includes('store-1-') || rosehallOnline) return Response.json({storeId: 2});
      throw new TypeError('Store unreachable');
    }
  });
  await new Promise(resolve => setImmediate(resolve));
  const [, , status, retry] = nodes;
  assert.equal(status.textContent, 'Connected to Rosehall store network');
  assert.ok(calls.every(({options}) => options.credentials === 'omit' && options.redirect === 'error'));
  assert.ok(calls.filter(({url}) => url.startsWith('https:')).every(({options}) => options.targetAddressSpace === 'local'));
  rosehallOnline = false;
  await retry.click();
  assert.equal(status.textContent, 'No store network verified');
});
