import * as THREE from './three.module.min.js';
import { OrbitControls } from './OrbitControls.js';

const stage = document.getElementById('stage');
const status = document.getElementById('status');
const bottleTints = new Map([
  [1, '#eca125'], [27, '#dd4887'], [6, '#4ea68c'],
  [7, '#72c819'], [8, '#e5c51c'], [9, '#247ac1']
]);
const glitterTints = new Map([
  [38, ['#a9b2b5', '#d8ad19']], [39, ['#c27992', '#187a99']]
]);

function finishTexture(top, bottom, glitter = false) {
  const canvas = document.createElement('canvas');
  canvas.width = glitter ? 1024 : 8;
  canvas.height = 512;
  const ctx = canvas.getContext('2d');
  const gradient = ctx.createLinearGradient(0, 0, 0, canvas.height);
  gradient.addColorStop(0, top);
  gradient.addColorStop(.4, top);
  gradient.addColorStop(glitter ? .8 : .88, bottom);
  gradient.addColorStop(1, bottom);
  ctx.fillStyle = gradient;
  ctx.fillRect(0, 0, canvas.width, canvas.height);
  if (glitter) {
    let seed = 17;
    const next = () => (seed = seed * 16807 % 2147483647) / 2147483647;
    for (let i = 0; i < 94000; i++) {
      ctx.fillStyle = next() < .5 ? 'rgba(255,255,255,.68)' : 'rgba(18,16,24,.32)';
      ctx.fillRect(next() * canvas.width, next() * canvas.height, 1 + next() * 1.5, 1 + next());
    }
  }
  const map = new THREE.CanvasTexture(canvas);
  map.colorSpace = THREE.SRGBColorSpace;
  return map;
}

function panel(model, unit, material) {
  const outline = new THREE.Shape(model.outline.map(p =>
    new THREE.Vector2((p.x - .5) * model.widthMm * unit, (.5 - p.y) * model.heightMm * unit)));
  const depth = model.depthMm * unit;
  const geometry = new THREE.ExtrudeGeometry(outline, { depth, bevelEnabled: false });
  geometry.translate(0, 0, -depth / 2);
  return new THREE.Mesh(geometry, material);
}

function round(model, unit, material, lining) {
  const points = model.profile.map(p =>
    new THREE.Vector2(p.radiusMm * unit, (p.heightMm - model.heightMm / 2) * unit));
  const axis = p => new THREE.Vector2(0, p.y);
  const inside = model.profile.filter(p => p.innerRadiusMm != null).reverse().map(p =>
    new THREE.Vector2(p.innerRadiusMm * unit, (p.heightMm - model.heightMm / 2) * unit));
  const profile = [axis(points[0]), ...points, ...inside, axis(inside.at(-1) ?? points.at(-1))];
  const lathe = (rings, finish) => {
    const geometry = new THREE.LatheGeometry(rings, 96);
    if (finish.map) {
      const { position, uv } = geometry.attributes;
      for (let i = 0; i < uv.count; i++) uv.setY(i, position.getY(i) / (model.heightMm * unit) + .5);
    }
    return new THREE.Mesh(geometry, finish);
  };
  if (!lining) return [lathe(profile, material)];
  // Leave the rolled lip and inner glaze separate from the exterior coating.
  return [lathe(profile.slice(0, points.length), material),
    lathe(profile.slice(points.length - 1), lining)];
}

function attachment(part, unit, finish) {
  const geometry = part.shape === 'BOX' ? new THREE.BoxGeometry()
    : part.shape === 'RING' ? new THREE.TorusGeometry(.37, .13, 16, 48)
      : new THREE.SphereGeometry(.5, 32, 20);
  const material = finish ?? new THREE.MeshStandardMaterial({ color: part.color, roughness: .65 });
  const mesh = new THREE.Mesh(geometry, material);
  mesh.scale.set(part.widthMm * unit, part.heightMm * unit, part.depthMm * unit / (part.shape === 'RING' ? .26 : 1));
  mesh.position.set(part.xMm * unit, part.yMm * unit, part.zMm * unit);
  mesh.rotation.z = part.angleDegrees * Math.PI / 180;
  return mesh;
}

function faceArtwork(model, surface, placement, unit, material) {
  const face = new THREE.Mesh(new THREE.PlaneGeometry(surface.widthMm * unit, surface.heightMm * unit), material);
  const sign = placement.face === 'BACK' ? -1 : 1;
  face.position.set(sign * placement.xMm * unit,
    (placement.bottomMm + surface.heightMm / 2 - model.heightMm / 2) * unit,
    sign * (model.depthMm * unit / 2 + .0005));
  face.rotation.y = sign < 0 ? Math.PI : 0;
  return face;
}

function radiusAt(profile, height) {
  const end = profile.findIndex(ring => ring.heightMm >= height);
  if (end <= 0) return profile[end === 0 ? 0 : profile.length - 1].radiusMm;
  const a = profile[end - 1], b = profile[end];
  return a.radiusMm + (b.radiusMm - a.radiusMm) * (height - a.heightMm) / (b.heightMm - a.heightMm);
}

function chartUv(rows, height, across) {
  const upper = rows.findIndex(row => row.heightMm >= height);
  const high = upper < 0 ? rows.length - 1 : upper;
  const a = rows[Math.max(0, high - 1)], b = rows[high];
  const vertical = a === b ? 0 : (height - a.heightMm) / (b.heightMm - a.heightMm);
  const position = across * (a.points.length - 1);
  const left = Math.floor(position), right = Math.min(left + 1, a.points.length - 1);
  const acrossRow = row => ({
    x: THREE.MathUtils.lerp(row.points[left].x, row.points[right].x, position - left),
    y: THREE.MathUtils.lerp(row.points[left].y, row.points[right].y, position - left)
  });
  const p = acrossRow(a), q = acrossRow(b);
  return [THREE.MathUtils.lerp(p.x, q.x, vertical), 1 - THREE.MathUtils.lerp(p.y, q.y, vertical)];
}

function wrapArtwork(model, surface, placement, unit, material, useMap = false) {
  const bottom = placement.bottomMm, top = bottom + surface.heightMm;
  const rows = useMap ? placement.uvRows ?? [] : [];
  const boundaries = [...model.profile, ...rows].map(p => p.heightMm).filter(y => y > bottom && y < top);
  const levels = [...new Set([bottom, ...boundaries, top])].sort((a, b) => a - b);
  const position = [], uv = [], indices = [];
  const segments = rows.length ? rows[0].points.length - 1 : 1;
  const steps = segments * Math.ceil(96 / segments), stride = steps + 1;
  for (const height of levels) {
    const radius = radiusAt(model.profile, height) * unit + .001;
    for (let j = 0; j <= steps; j++) {
      const u = j / steps;
      const angle = Math.PI * (placement.startDegrees + u * placement.sweepDegrees - 180) / 180;
      position.push(radius * Math.sin(angle), (height - model.heightMm / 2) * unit, radius * Math.cos(angle));
      uv.push(...(rows.length ? chartUv(rows, height, u) : [u, (height - bottom) / surface.heightMm]));
    }
  }
  for (let i = 0; i < levels.length - 1; i++) {
    for (let j = 0; j < steps; j++) {
      const a = i * stride + j;
      indices.push(a, a + 1, a + stride, a + 1, a + stride + 1, a + stride);
    }
  }
  const geometry = new THREE.BufferGeometry();
  geometry.setAttribute('position', new THREE.Float32BufferAttribute(position, 3));
  geometry.setAttribute('uv', new THREE.Float32BufferAttribute(uv, 2));
  geometry.setIndex(indices);
  geometry.computeVertexNormals();
  return new THREE.Mesh(geometry, material);
}

function photoUrl(encoded) {
  return 'data:image/' + (encoded.startsWith('iVBOR') ? 'png' : 'jpeg') + ';base64,' + encoded;
}

function displayPhotos(references) {
  if (!references?.length) return;
  const details = document.getElementById('photos');
  const list = document.getElementById('photo-list');
  for (const { view, photo } of references) {
    const figure = document.createElement('figure');
    const image = document.createElement('img');
    image.src = photoUrl(photo);
    image.alt = view.name;
    const caption = document.createElement('figcaption');
    caption.textContent = view.name;
    figure.append(image, caption);
    list.append(figure);
  }
  details.hidden = false;
}

function drawTriangle(context, image, source, dest, mask) {
  const [a, b, c] = source, [d, e, f] = dest;
  const bx = b.x - a.x, by = b.y - a.y, cx = c.x - a.x, cy = c.y - a.y;
  const det = bx * cy - by * cx;
  if (Math.abs(det) < 1e-6) return;
  const ex = e.x - d.x, ey = e.y - d.y, fx = f.x - d.x, fy = f.y - d.y;
  const xx = (ex * cy - fx * by) / det, xy = (fx * bx - ex * cx) / det;
  const yx = (ey * cy - fy * by) / det, yy = (fy * bx - ey * cx) / det;
  context.save();
  context.beginPath();
  context.moveTo(d.x, d.y);
  context.lineTo(e.x, e.y);
  context.lineTo(f.x, f.y);
  context.closePath();
  context.clip();
  context.transform(xx, yx, xy, yy, d.x - xx * a.x - xy * a.y, d.y - yx * a.x - yy * a.y);
  context.beginPath();
  context.moveTo(mask[0].x, mask[0].y);
  mask.slice(1).forEach(p => context.lineTo(p.x, p.y));
  context.closePath();
  context.clip();
  context.drawImage(image, 0, 0);
  context.restore();
}

async function projectPhotos(surface, references) {
  const canvas = document.createElement('canvas');
  const scale = 1024 / Math.max(surface.widthMm, surface.heightMm);
  const width = canvas.width = Math.ceil(surface.widthMm * scale);
  const height = canvas.height = Math.ceil(surface.heightMm * scale);
  const context = canvas.getContext('2d');
  const path = points => {
    context.moveTo(points[0].x * width, points[0].y * height);
    points.slice(1).forEach(p => context.lineTo(p.x * width, p.y * height));
    context.closePath();
  };
  context.beginPath();
  path(surface.outline);
  surface.exclusions.forEach(path);
  context.clip('evenodd');
  for (const { view, photo } of references) {
    const image = new Image();
    image.src = photoUrl(photo);
    try { await image.decode(); } catch { continue; }
    const source = p => ({ x: p.x * image.width, y: p.y * image.height });
    const mask = view.mask.map(source);
    for (const offset of [0, -1]) {
      const segments = view.top.length - 1;
      for (let i = 0; i < segments; i++) {
        const left = (offset + view.from + i * (view.to - view.from) / segments) * width;
        const right = left + (view.to - view.from) * width / segments;
        if (right <= 0 || left >= width) continue;
        const a = source(view.top[i]), b = source(view.top[i + 1]);
        const c = source(view.bottom[i]), d = source(view.bottom[i + 1]);
        const tl = { x: left, y: 0 }, tr = { x: right, y: 0 };
        const bl = { x: left, y: height }, br = { x: right, y: height };
        drawTriangle(context, image, [a, b, c], [tl, tr, bl], mask);
        drawTriangle(context, image, [b, d, c], [tr, br, bl], mask);
      }
    }
  }
  const texture = new THREE.CanvasTexture(canvas);
  texture.colorSpace = THREE.SRGBColorSpace;
  return texture;
}

async function start() {
  const response = await fetch('scene.json', { cache: 'no-store' });
  if (!response.ok) throw new Error('This preview session has expired.');
  const { title, itemId, variantId, model, surfaces, artworkSurface, artwork, references } = await response.json();
  displayPhotos(references);
  document.getElementById('title').textContent = title;
  const scene = new THREE.Scene();
  scene.background = new THREE.Color('#e9e4f2');
  const camera = new THREE.PerspectiveCamera(36, 1, .01, 24);
  let renderer;
  try {
    renderer = new THREE.WebGLRenderer({ antialias: true });
  } catch {
    document.getElementById('photos').open = true;
    stage.hidden = true;
    throw new Error('3D is unavailable on this device. Return to the desktop app for the product photo or proof.');
  }
  renderer.setPixelRatio(Math.min(devicePixelRatio, 2));
  stage.append(renderer.domElement);
  renderer.domElement.setAttribute('aria-label', 'Rotatable product preview. Drag to rotate and scroll to zoom.');
  const controls = new OrbitControls(camera, renderer.domElement);
  const target = new THREE.Vector3();
  let radius = 1.4;
  controls.enablePan = false;
  controls.minDistance = 1;
  controls.maxDistance = 16;
  const draw = () => renderer.render(scene, camera);
  controls.addEventListener('change', draw);
  const resize = new ResizeObserver(() => {
    camera.aspect = stage.clientWidth / Math.max(1, stage.clientHeight);
    camera.updateProjectionMatrix();
    renderer.setSize(stage.clientWidth, stage.clientHeight);
    draw();
  });
  resize.observe(stage);
  scene.add(new THREE.HemisphereLight(0xffffff, 0x635d78, 2.5));
  const light = new THREE.DirectionalLight(0xffffff, 2);
  light.position.set(3, 5, 4);
  scene.add(light);

  const unit = 2 / Math.max(model.widthMm, model.heightMm, model.depthMm);
  const blank = new THREE.MeshStandardMaterial({ color: model.color, roughness: .65 });
  const rounded = model.shape === 'ROUND';
  const frost = rounded && itemId === 3 && bottleTints.get(variantId);
  const glitter = rounded && itemId === 16 && glitterTints.get(variantId);
  const magic = rounded && itemId === 9 && variantId == null;
  const exterior = frost ? new THREE.MeshPhysicalMaterial({
    map: finishTexture(model.color, frost), roughness: .62, transmission: .18, thickness: .025
  }) : glitter ? new THREE.MeshStandardMaterial({
    map: finishTexture(...glitter, true), roughness: .42, metalness: .18
  }) : magic ? new THREE.MeshStandardMaterial({ color: model.color, roughness: .3 }) : blank;
  const lining = glitter || magic ? new THREE.MeshStandardMaterial({ color: '#faf9f5', roughness: .29 }) : null;
  const handleFinish = glitter && new THREE.MeshStandardMaterial({
    map: finishTexture(glitter[0], glitter[0], true), roughness: .42, metalness: .18
  });
  if (rounded) scene.add(...round(model, unit, exterior, lining));
  else scene.add(panel(model, unit, blank));
  for (const part of model.parts ?? []) {
    scene.add(attachment(part, unit, glitter && part.color === glitter[0] ? handleFinish : null));
  }
  for (const surface of surfaces) {
    const placement = model.placements.find(p => p.surfaceId === surface.id);
    const photos = references?.filter(reference => reference.surfaceId === surface.id);
    // Partial-angle reference photos leave visible edges on curved blanks.
    if (!placement || placement.face === 'WRAP' || !photos?.length) continue;
    const texture = await projectPhotos(surface, photos);
    const material = new THREE.MeshBasicMaterial({ map: texture, transparent: true, alphaTest: .01, depthWrite: false });
    scene.add(faceArtwork(model, surface, placement, unit, material));
  }
  const artworkPlacement = artwork && model.placements.find(p => p.surfaceId === artworkSurface);
  let artworkMesh;
  if (artwork) {
    const placement = artworkPlacement;
    const surface = surfaces.find(s => s.id === artworkSurface);
    if (!placement || !surface) throw new Error('This design has no artwork placement on the model.');
    const texture = await new THREE.TextureLoader().loadAsync('data:image/png;base64,' + artwork);
    texture.colorSpace = THREE.SRGBColorSpace;
    const ink = new THREE.MeshStandardMaterial({ map: texture, transparent: true, alphaTest: .01, depthWrite: false });
    const mesh = placement.face === 'WRAP'
      ? wrapArtwork(model, surface, placement, unit, ink, true) : faceArtwork(model, surface, placement, unit, ink);
    mesh.renderOrder = 1;
    scene.add(mesh);
    artworkMesh = mesh;
  }

  const meshes = new THREE.Box3();
  for (const object of scene.children) if (object.isMesh) meshes.expandByObject(object);
  meshes.getCenter(target);
  radius = meshes.getBoundingSphere(new THREE.Sphere()).radius;
  controls.target.copy(target);
  const views = { front: [0, 0, 1], back: [0, 0, -1], side: [1, 0, 0],
    top: [0, 1, .01], reset: [.48, .32, .89] };
  if (artworkPlacement?.face === 'WRAP') {
    const angle = THREE.MathUtils.degToRad(artworkPlacement.startDegrees + artworkPlacement.sweepDegrees / 2 - 180);
    views.reset = [Math.sin(angle), .25, Math.cos(angle)];
  }
  for (const [name, position] of Object.entries(views)) {
    document.getElementById(name).addEventListener('click', () => {
      const aspect = stage.clientWidth / Math.max(1, stage.clientHeight);
      const verticalAngle = THREE.MathUtils.degToRad(camera.fov / 2);
      const horizontalAngle = Math.atan(Math.tan(verticalAngle) * aspect);
      const distance = 1.04 * radius / Math.sin(Math.min(verticalAngle, horizontalAngle));
      controls.maxDistance = Math.max(16, distance * 2);
      camera.far = Math.max(24, distance * 3);
      camera.updateProjectionMatrix();
      camera.position.copy(target).addScaledVector(new THREE.Vector3(...position).normalize(), distance);
      controls.update();
      draw();
    });
  }
  document.getElementById('reset').click();
  const statusText = model.verified ? 'Drag to rotate. Scroll to zoom.'
    : 'Draft model. Compare it with the physical blank before production.';
  status.textContent = statusText;
  if (magic) {
    const cold = document.getElementById('cold');
    const warm = document.getElementById('warm');
    document.getElementById('finish').hidden = false;
    const selectFinish = isWarm => {
      exterior.color.set(isWarm ? model.color : '#202023');
      if (artworkMesh) artworkMesh.visible = isWarm;
      warm.setAttribute('aria-pressed', String(isWarm));
      cold.setAttribute('aria-pressed', String(!isWarm));
      status.textContent = `${isWarm ? 'Estimated warm reveal.' : 'Cold finish.'} ${statusText}`;
      draw();
    };
    warm.addEventListener('click', () => selectFinish(true));
    cold.addEventListener('click', () => selectFinish(false));
    selectFinish(true);
  }
  window.chrome?.webview?.postMessage('ready');
  renderer.domElement.addEventListener('webglcontextlost', () => {
    status.textContent = '3D stopped rendering. Return to the desktop app for the product photo or proof.';
  });
}

start().catch(error => {
  status.textContent = error.message || 'The preview could not be opened.';
  window.chrome?.webview?.postMessage('error');
});
