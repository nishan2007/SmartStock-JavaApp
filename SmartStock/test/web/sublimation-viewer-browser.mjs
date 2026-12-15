import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { createServer } from 'node:http';
import { createRequire } from 'node:module';
import path from 'node:path';

const require = createRequire(import.meta.url);
const modules = process.env.CODEX_NODE_MODULES
  || 'C:/Users/decke/.cache/codex-runtimes/codex-primary-runtime/dependencies/node/node_modules';
const { chromium } = require(path.join(modules, 'playwright'));

const root = new URL('../../src/sublimation-viewer/', import.meta.url);
const mime = { '.html': 'text/html', '.js': 'text/javascript', '.css': 'text/css' };
const outline = [{ x: 0, y: 0 }, { x: 1, y: 0 }, { x: 1, y: 1 }, { x: 0, y: 1 }];
const surface = { id: 'print', widthMm: 80, heightMm: 55, outline, exclusions: [] };
const model = { widthMm: 100, heightMm: 100, depthMm: 12, shape: 'PANEL', color: '#eeeeee',
  outline, profile: [], verified: false, placements: [{ surfaceId: 'print', face: 'FRONT', xMm: 0, bottomMm: 22 }] };
let scene;

const server = createServer(async (request, response) => {
  const name = request.url.slice(1);
  response.setHeader('Content-Security-Policy', "default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self'; img-src data:; frame-ancestors 'none'");
  try {
    if (name === 'scene.json') {
      response.setHeader('Content-Type', 'application/json');
      response.end(JSON.stringify(scene));
      return;
    }
    if (!/^[a-zA-Z0-9.-]+$/.test(name)) {
      response.writeHead(404).end();
      return;
    }
    response.setHeader('Content-Type', mime[path.extname(name)]);
    response.end(await readFile(new URL(name, root)));
  } catch {
    response.writeHead(404).end();
  }
});
await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
let browser;
try {
  browser = await chromium.launch({ channel: 'msedge', headless: true, args: ['--use-gl=angle', '--use-angle=swiftshader', '--enable-unsafe-swiftshader'] });
  const page = await browser.newPage({ viewport: { width: 900, height: 710 } });
  await page.addInitScript(() => {
    window.proofMessages = [];
    window.chrome.webview = { postMessage: message => window.proofMessages.push(message) };
  });
  const errors = [];
  page.on('pageerror', error => errors.push(error.message));
  const colorPng = async (color, inset = 0) => page.evaluate(({ color, inset }) => {
    const canvas = document.createElement('canvas');
    canvas.width = canvas.height = 64;
    const context = canvas.getContext('2d');
    context.fillStyle = color;
    context.fillRect(inset, inset, 64 - 2 * inset, 64 - 2 * inset);
    return canvas.toDataURL('image/png').split(',')[1];
  }, { color, inset });
  const artwork = await colorPng('#ff2000');
  const reference = await colorPng('#84bbd7');
  const references = [{ surfaceId: 'print', photo: reference, view: {
    name: 'Front blank', from: 0, to: 1, top: outline.slice(0, 2), bottom: [outline[3], outline[2]], mask: outline
  } }];
  const url = 'http://127.0.0.1:' + server.address().port + '/index.html';
  scene = { title: 'Panel proof', model, surfaces: [surface], artworkSurface: 'print', artwork, references };
  await page.goto(url);
  await page.getByRole('status').filter({ hasText: 'Draft model' }).waitFor();
  assert.deepEqual(await page.evaluate(() => window.proofMessages), ['ready']);
  const canvas = page.locator('#stage canvas');
  await page.getByRole('button', { name: 'Front', exact: true }).click();
  const front = await canvas.screenshot();
  await page.getByRole('button', { name: 'Back', exact: true }).click();
  const back = await canvas.screenshot();
  const colorPixels = (screenshot, color) => page.evaluate(async ({ data, color }) => {
    const image = new Image();
    image.src = 'data:image/png;base64,' + data;
    await image.decode();
    const canvas = document.createElement('canvas');
    canvas.width = image.width;
    canvas.height = image.height;
    const ctx = canvas.getContext('2d');
    ctx.drawImage(image, 0, 0);
    const pixels = ctx.getImageData(0, 0, canvas.width, canvas.height).data;
    let count = 0;
    for (let i = 0; i < pixels.length; i += 4) {
      const [red, green, blue] = pixels.subarray(i, i + 3);
      if (color === 'red' ? red > 170 && red > green * 2 && red > blue * 2
        : blue > 165 && blue > red + 55 && green > red + 30) count++;
    }
    return count;
  }, { data: screenshot.toString('base64'), color });
  const redPixels = screenshot => colorPixels(screenshot, 'red');
  assert.ok(await redPixels(front) > 100, 'Current artwork must appear on the measured front face.');
  assert.equal(await redPixels(back), 0, 'Front artwork must not show through the back.');
  await page.locator('#photos summary').click();
  assert.equal(await page.getByRole('img', { name: 'Front blank' }).count(), 1);

  scene = { ...scene, title: 'Taper proof', artwork: await colorPng('#ff2000', 16), references: [], model: {
    ...model, shape: 'ROUND', widthMm: 82, depthMm: 82,
    profile: [{ heightMm: 0, radiusMm: 26 }, { heightMm: 50, radiusMm: 41 }, { heightMm: 100, radiusMm: 41 }],
    placements: [{ surfaceId: 'print', face: 'WRAP', bottomMm: 10, startDegrees: 40, sweepDegrees: 270,
      uvRows: [{ heightMm: 10, points: [{ x: .15, y: .85 }, { x: .85, y: .85 }] },
        { heightMm: 65, points: [{ x: 0, y: .1 }, { x: 1, y: .1 }] }] }]
  } };
  await page.goto(url);
  await page.getByRole('status').filter({ hasText: 'Draft model' }).waitFor();
  await page.getByRole('button', { name: 'Front', exact: true }).click();
  const beforeRotate = await canvas.screenshot();
  assert.ok(await redPixels(beforeRotate) > 100, 'The design must appear on the curved model.');

  scene = { ...scene, references: references.map(({ view, ...reference }) => ({
    ...reference, view: { ...view, from: .52, to: 1 }
  })) };
  await page.reload();
  await page.getByRole('status').filter({ hasText: 'Draft model' }).waitFor();
  await page.getByRole('button', { name: 'Front', exact: true }).click();
  const withReference = await canvas.screenshot();
  assert.equal(await colorPixels(withReference, 'blue'), 0, 'The blue reference photo must stay off the ceramic.');
  assert.ok(await redPixels(withReference) > 100, 'The artwork must remain visible with reference photos.');
  await page.locator('#photos summary').click();
  assert.ok(await page.getByRole('img', { name: 'Front blank' }).isVisible());
  await page.locator('#photos summary').click();

  const box = await canvas.boundingBox();
  await page.mouse.move(box.x + box.width / 2, box.y + box.height / 2);
  await page.mouse.down();
  await page.mouse.move(box.x + box.width / 2 + 140, box.y + box.height / 2 + 25, { steps: 7 });
  await page.mouse.up();
  assert.ok(!(await canvas.screenshot()).equals(withReference), 'Dragging should rotate the tapered model.');
  const warmProof = { ...scene, itemId: 9, model: { ...scene.model, profile: [
    { heightMm: 0, radiusMm: 26 }, { heightMm: 50, radiusMm: 41, innerRadiusMm: 38 },
    { heightMm: 100, radiusMm: 41, innerRadiusMm: 38 }
  ] } };
  scene = warmProof;
  await page.reload();
  await page.getByRole('status').filter({ hasText: 'Estimated warm reveal' }).waitFor();
  assert.ok(await redPixels(await canvas.screenshot()) > 100, 'The revealed finish should show the proof artwork.');
  await page.getByRole('button', { name: 'Cold finish' }).click();
  assert.equal(await redPixels(await canvas.screenshot()), 0, 'The cold coating should hide the artwork.');
  await page.getByRole('button', { name: 'Warm reveal (estimate)' }).click();
  assert.ok(await redPixels(await canvas.screenshot()) > 100, 'Switching back should reveal the artwork again.');
  assert.deepEqual(errors, []);
  const fallback = await browser.newPage();
  scene = { ...scene, references };
  await fallback.addInitScript(() => {
    window.proofMessages = [];
    window.chrome.webview = { postMessage: message => window.proofMessages.push(message) };
    const getContext = HTMLCanvasElement.prototype.getContext;
    HTMLCanvasElement.prototype.getContext = function (type, ...args) {
      return type.includes('webgl') ? null : getContext.call(this, type, ...args);
    };
  });
  await fallback.goto(url);
  await fallback.getByRole('status').filter({ hasText: '3D is unavailable' }).waitFor();
  assert.deepEqual(await fallback.evaluate(() => window.proofMessages), ['error']);
  assert.ok(await fallback.getByRole('img', { name: 'Front blank' }).isVisible());
  console.log('Panel artwork, reference photo, tapered map, rotation and WebGL fallback passed.');
} finally {
  await browser?.close();
  server.close();
}
