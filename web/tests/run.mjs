// Web sürümü uçtan uca testleri (Playwright + Chrome, iPhone boyutunda dokunmatik ekran)
// Kullanım: node run.mjs <dist klasörü> <testdata klasörü> <ekran görüntüsü klasörü>
import { chromium } from 'playwright';
import http from 'node:http';
import fs from 'node:fs';
import path from 'node:path';

const [dist, testdata, shots] = process.argv.slice(2);
fs.mkdirSync(shots, { recursive: true });
const MIME = { '.html': 'text/html', '.js': 'text/javascript', '.css': 'text/css', '.wasm': 'application/wasm', '.png': 'image/png', '.webmanifest': 'application/manifest+json', '.txt': 'text/plain' };
const server = http.createServer((req, res) => {
  let p = decodeURIComponent(new URL(req.url, 'http://x').pathname);
  if (p.endsWith('/')) p += 'index.html';
  const f = path.join(dist, p);
  if (!f.startsWith(path.resolve(dist)) || !fs.existsSync(f)) { res.writeHead(404); res.end(); return; }
  res.writeHead(200, { 'Content-Type': MIME[path.extname(f)] || 'application/octet-stream' });
  fs.createReadStream(f).pipe(res);
});
await new Promise(r => server.listen(0, r));
const URL0 = `http://127.0.0.1:${server.address().port}/`;

const results = [];
let failures = 0;
const log = (s) => { console.log(s); results.push(s); };
function check(name, cond, detail = '') { log(`  [${cond ? 'OK' : 'HATA'}] ${name}${detail ? ' — ' + detail : ''}`); if (!cond) failures++; }
const near = (a, b, tol = 1e-6) => Math.abs(a - b) <= tol;

const browser = await chromium.launch({ args: ['--use-gl=angle', '--use-angle=swiftshader', '--enable-unsafe-swiftshader', '--ignore-gpu-blocklist'] });
const ctx = await browser.newContext({ viewport: { width: 390, height: 844 }, deviceScaleFactor: 2, isMobile: true, hasTouch: true, locale: 'tr-TR' });
const page = await ctx.newPage();
const errors = [];
page.on('pageerror', e => errors.push(String(e)));
page.on('console', m => { if (m.type() === 'error') errors.push(m.text()); });
const cdp = await ctx.newCDPSession(page);

async function shot(name) { await page.waitForTimeout(400); await page.screenshot({ path: path.join(shots, name + '.png') }); log(`  ekran görüntüsü: ${name}`); }
async function canvasBox() { return page.evaluate(() => { const r = document.getElementById('gl').getBoundingClientRect(); return { x: r.left, y: r.top, w: r.width, h: r.height }; }); }
async function openFile(name) {
  await page.evaluate(() => { if (window.app) window.app.model = null; });
  await page.setInputFiles('#file', path.join(testdata, name));
  const t0 = Date.now();
  await page.waitForFunction((n) => window.app && app.model && app.model.fileName === n && app.isReady() && document.getElementById('loading').hidden, name, { timeout: 120000 });
  const st = await page.evaluate(() => app.model.stats);
  log(`${name}: ${Date.now() - t0} ms ${JSON.stringify(st).slice(0, 160)}`);
  await page.waitForTimeout(300);
  return st;
}
const cam = () => page.evaluate(() => { const c = app.tab.camera; return { eye: c.eye, back: c.back, focusDist: c.focusDist }; });
const dot = (a, b) => a[0] * b[0] + a[1] * b[1] + a[2] * b[2];
async function touch(type, pts) {
  const b = await canvasBox();
  await cdp.send('Input.dispatchTouchEvent', { type, touchPoints: pts.map((p, i) => ({ x: b.x + p[0], y: b.y + p[1], id: i })) });
}
async function drag1(a, b, steps = 20) {
  await touch('touchStart', [a]);
  for (let i = 1; i <= steps; i++) { const t = i / steps; await touch('touchMove', [[a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t]]); }
  await touch('touchEnd', []);
  await page.waitForTimeout(150);
}
async function drag2(s0, s1, e0, e1, steps = 20) {
  await touch('touchStart', [s0, s1]);
  for (let i = 1; i <= steps; i++) {
    const t = i / steps, L = (a, b) => [a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t];
    await touch('touchMove', [L(s0, e0), L(s1, e1)]);
  }
  await touch('touchEnd', []);
  await page.waitForTimeout(150);
}
async function tap(p) { await touch('touchStart', [p]); await page.waitForTimeout(40); await touch('touchEnd', []); await page.waitForTimeout(500); }
const project = (p) => page.evaluate((p) => app.tab.camera.project(p, app.W, app.H), p);

try {
  await page.goto(URL0);
  await page.waitForFunction(() => !!window.app);
  await shot('w00_baslangic');

  // ---- 1) montaj, hareketler, ağaç, sekme, saydam, kesit, patlatma
  log('Test 1: montaj ve hareketler');
  await openFile('montaj_test.step');
  await shot('w01_montaj');
  const { w, h } = await canvasBox();
  let c0 = await cam();
  await drag1([w * 0.3, h * 0.5], [w * 0.7, h * 0.5]);
  let c1 = await cam();
  check('tek parmak döndürür', 1 - dot(c0.back, c1.back) > 0.01);
  await shot('w02_dondurme');
  c0 = await cam();
  await drag2([w * 0.35, h * 0.5], [w * 0.55, h * 0.5], [w * 0.55, h * 0.55], [w * 0.75, h * 0.55]);
  c1 = await cam();
  check('iki parmak kaydırırken dönmez', 1 - dot(c0.back, c1.back) < 1e-9);
  check('iki parmak kaydırır', Math.hypot(...c0.eye.map((v, i) => v - c1.eye[i])) > 1e-3);
  c0 = await cam();
  await drag2([w * 0.45, h * 0.5], [w * 0.55, h * 0.5], [w * 0.25, h * 0.5], [w * 0.75, h * 0.5]);
  c1 = await cam();
  check('sıkıştırma yakınlaştırır', c1.focusDist < c0.focusDist * 0.8, `${c0.focusDist.toFixed(1)} -> ${c1.focusDist.toFixed(1)}`);
  await page.evaluate(() => app.fitView(true));
  const tabs = await page.evaluate(() => {
    const m = app.model, br = m.nodes.find(n => n.name === 'Braket Grubu'), pl = m.nodes.find(n => n.name === 'Taban Plakasi');
    app.toggleHideNode(pl.id); app.toggleHideNode(pl.id);
    app.openNodeInNewTab(br.id);
    return { n: app.tabs.length, vis: app.tabs[1].visibleList().length };
  });
  check('yeni sekme', tabs.n === 2 && tabs.vis === 3, JSON.stringify(tabs));
  await shot('w03_yeni_sekme');
  await page.evaluate(() => app.switchTab(0));
  await page.evaluate(() => { const br = app.model.nodes.find(n => n.name === 'Braket Grubu'); app.tab.focused = new Set(app.model.instancesUnder(br.id)); app.setGhost(true); });
  await shot('w04_saydam');
  await page.evaluate(() => { app.setGhost(false); app.toggleClip(); });
  await shot('w05_kesit');
  await page.evaluate(() => { app.toggleClip(); app.setExplode(true); app.tab.explode = 1; app.push(); });
  await shot('w06_patlatma');
  await page.evaluate(() => app.setExplode(false));
  // ağaç paneli
  await page.click('#btnTree');
  await shot('w07_agac');
  await page.click('#treeClose');

  // ---- 2) ölçüm
  log('Test 2: ölçüm');
  await openFile('blok_delikli.step');
  await page.evaluate(() => { app.setView('front'); app.setMeasureMode(true); app.setFilter(1); });
  let a = await project([-20, -15, 10]), b = await project([20, 15, 10]);
  await tap([a[0] + 4, a[1] - 4]); await tap([b[0] - 4, b[1] + 4]);
  await page.waitForFunction(() => app.lastMeasureJson, null, { timeout: 10000 });
  let mj = JSON.parse(await page.evaluate(() => app.lastMeasureJson));
  check('köşe-köşe 50 mm', near(mj.min, 50) && near(mj.dx, 40) && near(mj.dy, 30) && near(mj.dz, 0), JSON.stringify([mj.min, mj.dx, mj.dy, mj.dz]));
  await shot('w10_kose_kose');
  await page.evaluate(() => { app.setMeasureMode(true); app.setFilter(2); });
  const e = await project([5, 0, 10]);
  await tap(e);
  await page.waitForFunction(() => app.lastInfoJson && app.lastInfoJson.includes('circle'), null, { timeout: 10000 });
  const ij = JSON.parse(await page.evaluate(() => app.lastInfoJson));
  check('delik çapı Ø10', near(ij.diameter, 10), String(ij.diameter));
  await shot('w11_delik_capi');
  await page.evaluate(() => { app.setMeasureMode(true); app.setView('iso'); app.setFilter(3); });
  const before = await page.evaluate(() => app.lastMeasureJson);
  const hw = await project([-3.5355, -3.5355, 8]), sd = await project([20, 5, 0]);
  await tap(hw); await tap(sd);
  await page.waitForFunction((b) => app.lastMeasureJson !== b, before, { timeout: 10000 });
  mj = JSON.parse(await page.evaluate(() => app.lastMeasureJson));
  check('silindir-düzlem dik 20', near(mj.perp, 20) && near(mj.cperp, 20) && near(mj.centerDist, 20), JSON.stringify([mj.perp, mj.cperp, mj.centerDist]));
  const leg = await page.evaluate(() => { const t = app.tab, m = t.measurements[t.measurements.length - 1]; m.leg = 0; app.showMeasureCard(t, t.measurements.length - 1); const p = m.pair; return [p.key, p.dist, p.delta(0), p.delta(1), p.delta(2), !!app.renderer.state.hlFaces]; });
  check('dik çizgi ΔX=20 ve yüzeyler vurgulu', leg[0] === 'perp' && near(leg[2], 20) && near(leg[3], 0) && near(leg[4], 0) && leg[5], JSON.stringify(leg));
  await shot('w12_dik_olcu_dx');

  // ---- 3) büyüteç
  log('Test 3: büyüteç');
  await page.evaluate(() => { app.setView('front'); app.setMeasureMode(true); app.setFilter(1); app.lastInfoJson = null; });
  const v = await project([20, 15, 10]);
  const start = [v[0] - 60, v[1] + 60];
  await touch('touchStart', [start]);
  await page.waitForTimeout(800);
  for (let i = 1; i <= 15; i++) { const t = i / 15; await touch('touchMove', [[start[0] + (v[0] - start[0]) * t, start[1] + (v[1] - start[1]) * t]]); }
  await page.waitForTimeout(300);
  await shot('w13_buyutec');
  await touch('touchEnd', []);
  await page.waitForFunction(() => app.lastInfoJson && app.lastInfoJson.includes('vertex'), null, { timeout: 10000 });
  const vp = JSON.parse(await page.evaluate(() => app.lastInfoJson)).point;
  check('büyüteçle köşe seçildi (20,15,10)', near(vp[0], 20) && near(vp[1], 15) && near(vp[2], 10), JSON.stringify(vp));

  // ---- 4) DXF ve DWG
  log('Test 4: DXF / DWG');
  await page.evaluate(() => app.setMeasureMode(false));
  await openFile('cizim_test.dxf');
  await shot('w20_dxf');
  c0 = await cam();
  await drag1([w * 0.3, h * 0.5], [w * 0.6, h * 0.6]);
  c1 = await cam();
  check('2D tek parmak kaydırır, döndürmez', 1 - dot(c0.back, c1.back) < 1e-9 && Math.hypot(...c0.eye.map((v, i) => v - c1.eye[i])) > 1e-3);
  await page.evaluate(() => { app.fitView(true); app.setMeasureMode(true); app.setFilter(2); app.lastInfoJson = null; });
  await tap(await project([60, 50, 0]));
  await page.waitForFunction(() => app.lastInfoJson && app.lastInfoJson.includes('circle'), null, { timeout: 10000 });
  check('DXF daire Ø20', near(JSON.parse(await page.evaluate(() => app.lastInfoJson)).diameter, 20));
  await page.evaluate(() => app.setMeasureMode(false));
  const dwg = await page.evaluate(() => app.hasDwg);
  if (dwg) {
    const st = await openFile('ornek_2018.dwg');
    check('DWG açıldı', st.is2D && st.segments > 1000, String(st.segments));
    await shot('w21_dwg');
  } else log('  DWG desteği bu derlemede yok');

  // ---- 5) büyük montaj + önbellek + son açılanlar
  log('Test 5: büyük montaj, önbellek, son açılanlar');
  const st5 = await openFile('buyuk_montaj.step');
  check('400 parça', st5.instances === 400);
  await shot('w30_buyuk_montaj');
  const f0 = await page.evaluate(() => app.renderer.frameCount);
  const t0 = Date.now();
  await drag1([w * 0.2, h * 0.5], [w * 0.8, h * 0.6], 40);
  const fr = (await page.evaluate(() => app.renderer.frameCount)) - f0;
  log(`  döndürme: ${fr} kare / ${Date.now() - t0} ms (yazılımsal GPU)`);
  await page.waitForTimeout(1500); // önbellek kaydı
  await page.reload();
  await page.waitForFunction(() => !!window.app);
  await shot('w31_son_acilanlar');
  const rec = await page.$$eval('#empty .rec', els => els.map(e => e.textContent));
  check('son açılanlar listesi', rec.some(t => t.includes('buyuk_montaj.step')), rec.join(' | ').slice(0, 120));
  const idx = rec.findIndex(t => t.includes('buyuk_montaj.step'));
  await page.locator('#empty .rec').nth(idx).click();
  await page.waitForFunction(() => window.app && app.isReady() && document.getElementById('loading').hidden, null, { timeout: 60000 });
  const st6 = await page.evaluate(() => app.model.stats);
  check('son açılanlardan önbellekle açıldı', st6.fromCache === true, `${await page.evaluate(() => app.model.loadMs)} ms`);
  await shot('w32_onbellekten');
} catch (e) {
  failures++;
  log('İSTİSNA: ' + (e.stack || e));
  try { await page.screenshot({ path: path.join(shots, 'hata.png') }); } catch (x) {}
}
if (errors.length) log('Sayfa hataları:\n  ' + errors.slice(0, 20).join('\n  '));
log(failures ? `BAŞARISIZ: ${failures} hata` : 'BAŞARILI');
fs.writeFileSync(path.join(shots, 'rapor.txt'), results.join('\n'));
await browser.close();
server.close();
process.exit(failures ? 1 : 0);
