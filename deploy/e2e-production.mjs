// Validation NAVIGATEUR de bout en bout (Edge piloté par playwright-core), en PRODUCTION par défaut ou en local :
//   A. accès anonyme refusé (API 401, WebSocket sans jeton fermé) ;
//   B. OAuth2 PKCE S256 réel : OCCUPANT sur le Front Office, ADMIN sur le Back Office ; un OCCUPANT est refusé
//      par le Back Office ; périmètre de bâtiments vu par chaque rôle ;
//   C. temps réel : mesures NORMALES publiées sur les 3 étages (101, 201, 301) -> backend -> MongoDB -> WebSocket ->
//      écran, sans rechargement (valeur affichée = dernière valeur reçue par le WebSocket ; persistance relue par l'API) ;
//   D. assistant IA (POST /api/ai/ask) depuis les deux interfaces, réponse du backend affichée avec sa provenance.
//
// Production : jamais de scénario fire, aucun incident créé ou modifié, aucune commande d'actionneur, TLS strict.
// Identifiants lus dans l'environnement, jamais affichés ni écrits (les jetons interceptés restent en mémoire) :
//   production : SBE_PROD_OCCUPANT_USER / _PASSWORD, SBE_PROD_ADMIN_USER / _PASSWORD
//   local      : SBE_E2E_OCCUPANT_USER / _PASSWORD,  SBE_E2E_ADMIN_USER / _PASSWORD
// Cible : SBE_E2E_TARGET=production (défaut) ou local (ng serve 4200/4201, WildFly local 8081, broker local).
// Prérequis : PLAYWRIGHT_CORE (chemin du module playwright-core), Microsoft Edge, py + paho-mqtt (simulateur),
// production : infra/mqtt/certs-serveur/ca.pem et compte MQTT sbe-device configuré pour le simulateur.
// Usage : node deploy/e2e-production.mjs [dossier_de_preuves]
import { spawn } from 'node:child_process';
import { mkdirSync, writeFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TARGET = (process.env.SBE_E2E_TARGET || 'production').toLowerCase();
const LOCAL = TARGET === 'local';
const T = LOCAL
  ? { fo: 'https://127.0.0.1:4200', bo: 'https://127.0.0.1:4201', api: 'http://localhost:8081/api',
      ws: 'ws://localhost:8081/api/ws/events', iamHost: '127.0.0.1:4200|127.0.0.1:4201', mqtt: [] , prefix: 'SBE_E2E' }
  : { fo: 'https://www.sbe-team.me', bo: 'https://admin.sbe-team.me', api: 'https://api.sbe-team.me/api',
      ws: 'wss://api.sbe-team.me/api/ws/events', iamHost: 'iam.sbe-team.me',
      mqtt: ['--host', 'mqtt.sbe-team.me', '--cafile', join(ROOT, 'infra', 'mqtt', 'certs-serveur', 'ca.pem')],
      prefix: 'SBE_PROD' };
const OUT = process.argv[2] ? resolve(process.argv[2])
  : join(ROOT, 'docs', 'rihem-finalization', 'evidence', `e2e-${TARGET}`);
const env = (n) => { if (!process.env[n]) { console.error(`variable ${n} absente`); process.exit(2); } return process.env[n]; };
const creds = {
  occ: [env(`${T.prefix}_OCCUPANT_USER`), env(`${T.prefix}_OCCUPANT_PASSWORD`)],
  adm: [env(`${T.prefix}_ADMIN_USER`), env(`${T.prefix}_ADMIN_PASSWORD`)],
};
const ROOMS = ['101', '201', '301'];
mkdirSync(OUT, { recursive: true });
const pw = process.env.PLAYWRIGHT_CORE ? pathToFileURL(process.env.PLAYWRIGHT_CORE).href : 'playwright-core';
const { chromium } = await import(pw);

const results = [];
const started = Date.now();
let stepStart = Date.now();
const check = (step, ok, detail, status) => {
  const ms = Date.now() - stepStart;
  stepStart = Date.now();
  const s = status ?? (ok ? 'PASS' : 'FAIL');
  results.push({ step, status: s, ms, detail });
  console.log(`[${s}] ${step} (${ms} ms) : ${detail}`);
};
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const secrets = [creds.occ[1], creds.adm[1]];
const clean = (s) => secrets.reduce((t, p) => t.split(p).join('***'), String(s)).replace(/token=[^&\s"]+/g, 'token=***')
  .replace(/Bearer [A-Za-z0-9._-]+/g, 'Bearer ***');
const shot = (page, name) => page.screenshot({ path: join(OUT, `${name}.png`), fullPage: true }).catch(() => {});

// ---------- A. Accès anonyme ----------
for (const path of ['/buildings', '/readings/latest', '/incidents']) {
  const r = await fetch(`${T.api}${path}`).catch((e) => ({ status: e.name }));
  check(`Anonyme : GET /api${path} refusé`, r.status === 401, `HTTP ${r.status}`);
}
const wsAnon = await new Promise((done) => {
  const ws = new WebSocket(T.ws);
  const t = setTimeout(() => { try { ws.close(); } catch { /* */ } done('aucune fermeture en 10 s'); }, 10000);
  ws.onclose = (e) => { clearTimeout(t); done(`fermé ${e.code} ${e.reason}`); };
  ws.onerror = () => {};
});
check('Anonyme : WebSocket sans jeton fermé', /^fermé (1003|1008)/.test(wsAnon), wsAnon);

// ---------- B. Connexions OAuth2 PKCE ----------
const browser = await chromium.launch({ channel: 'msedge', headless: true });
const problems = [];
async function openApp(name, url, [user, password]) {
  const ctx = await browser.newContext({ ignoreHTTPSErrors: LOCAL, viewport: { width: 1440, height: 1100 }, locale: 'fr-FR' });
  const page = await ctx.newPage();
  const app = { page, name, buildings: null, ws: null, token: null, frames: [], wsReadings: new Map() };
  page.on('console', (m) => { if (m.type() === 'error') problems.push(clean(`${name} console : ${m.text().slice(0, 200)}`)); });
  page.on('request', (req) => {
    const h = req.headers()['authorization'];
    if (h?.startsWith('Bearer ') && /\/api\//.test(req.url())) app.token = h.slice(7);
  });
  page.on('response', async (r) => {
    const u = r.url().split('?')[0];
    if (/\/(api|iam)\//.test(u) && r.status() >= 400) problems.push(`${name} HTTP ${r.status()} ${clean(u)}`);
    if (/\/api\/buildings$/.test(u) && r.status() === 200) app.buildings = (await r.json().catch(() => [])).map((b) => b.id);
  });
  page.on('websocket', (ws) => {
    if (!ws.url().includes('/ws/events')) return;
    app.ws = 'ouvert';
    ws.on('close', () => { app.ws = 'fermé'; });
    ws.on('framereceived', (f) => {
      try {
        const m = JSON.parse(f.payload);
        if (m.kind === 'reading' && m.data) {
          app.frames.push({ at: Date.now(), ...m.data });
          app.wsReadings.set(`${m.data.roomId}|${m.data.type}`, m.data);
        }
      } catch { /* trame non JSON */ }
    });
  });
  const t0 = Date.now();
  await page.goto(url, { waitUntil: 'domcontentloaded' });
  await page.waitForURL(/\/login/, { timeout: 30000, waitUntil: 'commit' });
  await page.locator('button').first().click();
  await page.waitForURL(/\/oauth2\/authorize/, { timeout: 30000, waitUntil: 'commit' });
  const az = new URL(page.url());
  await page.fill('input[name=username]', user);
  await page.fill('input[name=password]', password);
  await page.click('button[type=submit]');
  const ok = await page.waitForURL((u) => u.href.startsWith(url) && !/\/(callback|login)/.test(u.pathname),
    { timeout: 30000, waitUntil: 'commit' }).then(() => true, () => false);
  return { app, ok, az, ms: Date.now() - t0 };
}
const pkceOk = (az) => az.searchParams.get('code_challenge_method') === 'S256' && !!az.searchParams.get('code_challenge')
  && !!az.searchParams.get('state') && new RegExp(T.iamHost.replace(/\./g, '\\.')).test(az.host);

const foLogin = await openApp('Front Office', T.fo, creds.occ);
check('OCCUPANT : connexion OAuth2 PKCE au Front Office', foLogin.ok && pkceOk(foLogin.az),
  `IAM ${foLogin.az.host}, client ${foLogin.az.searchParams.get('client_id')}, PKCE ${foLogin.az.searchParams.get('code_challenge_method')}, `
  + `retour ${foLogin.az.searchParams.get('redirect_uri')}, page ${new URL(foLogin.app.page.url()).pathname}, ${foLogin.ms} ms`);
const boLogin = await openApp('Back Office', T.bo, creds.adm);
check('ADMIN : connexion OAuth2 PKCE au Back Office', boLogin.ok && pkceOk(boLogin.az),
  `IAM ${boLogin.az.host}, client ${boLogin.az.searchParams.get('client_id')}, PKCE ${boLogin.az.searchParams.get('code_challenge_method')}, `
  + `page ${new URL(boLogin.app.page.url()).pathname}, ${boLogin.ms} ms`);
const fo = foLogin.app;
const bo = boLogin.app;

// Un OCCUPANT ne doit pas entrer dans le Back Office (IAM : access_denied pour sbe-admin ; PWA : adminGuard).
const denied = await openApp('Back Office (OCCUPANT)', T.bo, creds.occ);
const deniedPath = new URL(denied.app.page.url()).pathname;
const deniedText = await denied.app.page.locator('body').innerText().catch(() => '');
await shot(denied.app.page, 'back-office-occupant-refuse');
check('OCCUPANT refusé par le Back Office', !denied.ok && !/\/dashboard/.test(deniedPath),
  `page ${deniedPath}${/access_denied|administrateur|refus|denied/i.test(denied.app.page.url() + deniedText) ? ', message de refus affiché' : ''}`);
problems.splice(0, problems.length, ...problems.filter((p) => !p.startsWith('Back Office (OCCUPANT)')));
await denied.app.page.context().close();

await sleep(5000);
check('Périmètre OCCUPANT : bâtiments autorisés uniquement (building-1)',
  JSON.stringify(fo.buildings) === '["building-1"]', `/api/buildings -> ${JSON.stringify(fo.buildings)}`);
check('Périmètre ADMIN : tous les bâtiments', Array.isArray(bo.buildings) && bo.buildings.includes('building-1'),
  `/api/buildings -> ${JSON.stringify(bo.buildings)}`);
check('WebSocket authentifié ouvert (FO et BO)', fo.ws === 'ouvert' && bo.ws === 'ouvert', `FO ${fo.ws}, BO ${bo.ws}`);
// Plan du Back Office : bâtiment building-1 sélectionné, salle de chaque étage (1 -> 101, 2 -> 201, 3 -> 301).
const selectedBuilding = await bo.page.locator('#building-select').inputValue().catch(() => '(un seul bâtiment)');
const floorRooms = [];
for (const [floor, room] of [['1', '101'], ['2', '201'], ['3', '301']]) {
  const option = bo.page.locator('#floor-select option', { hasText: new RegExp(`^\\s*Floor ${floor}\\s*$`) }).first();
  const value = await option.getAttribute('value').catch(() => null);
  if (value) await bo.page.locator('#floor-select').selectOption(value);
  await sleep(300);
  const labels = (await bo.page.locator('.map-room-label').allTextContents().catch(() => [])).join(' '); // <text> SVG
  floorRooms.push(`étage ${floor} : ${new RegExp(`\\b${room}\\b`).test(labels) ? room : `salle ${room} absente (${labels.slice(0, 60)})`}`);
}
const firstFloor = bo.page.locator('#floor-select option', { hasText: /^\s*Floor 1\s*$/ }).first();
const firstValue = await firstFloor.getAttribute('value').catch(() => null);
if (firstValue) await bo.page.locator('#floor-select').selectOption(firstValue);
check('Back Office : plan de building-1, salles 101 / 201 / 301 sur les étages 1 / 2 / 3',
  /building-1|un seul/.test(selectedBuilding) && floorRooms.every((f) => !/absente/.test(f)),
  `bâtiment sélectionné ${selectedBuilding} ; ${floorRooms.join(' ; ')}`);

// ---------- C. Temps réel sur les 3 étages (mesures NORMALES) ----------
const pubStart = Date.now();
const sim = spawn('py', [join(ROOT, 'iot', 'simulator', 'simulator.py'), '--tls', ...T.mqtt, '--rooms', ROOMS.join(','),
  '--scenario', 'normal', '--interval', '2', '--count', '10', '--quiet', '--dashboard', '0'],
  { cwd: ROOT, env: { ...process.env, PYTHONUTF8: '1' }, stdio: ['ignore', 'pipe', 'pipe'] });
let simLog = '';
sim.stdout.on('data', (d) => { simLog += d; });
sim.stderr.on('data', (d) => { simLog += d; });
const simCode = await new Promise((r) => sim.on('close', r));
writeFileSync(join(OUT, 'simulateur-normal.log'), clean(simLog));
check('Publication MQTT de mesures normales (3 étages, 10 cycles)', simCode === 0, `code ${simCode}`);
await sleep(4000);

for (const room of ROOMS) {
  const frames = fo.frames.filter((f) => f.roomId === room && f.at >= pubStart);
  const first = frames[0];
  check(`WebSocket FO : mesures de la salle ${room} reçues`, frames.length > 0,
    frames.length ? `${frames.length} trames, edge ${[...new Set(frames.map((f) => f.edgeId ?? 'non déclaré'))].join(',')}, `
      + `première à +${first.at - pubStart} ms` : 'aucune trame');
}
// Valeur à l'écran = dernière valeur reçue par le WebSocket (aucun rechargement de page depuis la connexion).
const cards = await fo.page.locator('.reading-card').allInnerTexts().catch(() => []);
await shot(fo.page, 'front-office-occupant-3-etages');
for (const room of ROOMS) {
  const last = fo.wsReadings.get(`${room}|TEMPERATURE`) ?? fo.wsReadings.get(`${room}|GAS`);
  const card = last && cards.find((c) => new RegExp(`\\b${room}\\b`).test(c) && c.includes(last.type));
  const shown = card && card.includes(String(last.value));
  check(`Front Office : salle ${room} affichée avec la dernière valeur WebSocket`, !!shown,
    last ? `${last.type} = ${last.value} ${last.unit ?? ''}${card ? '' : ' (carte absente)'}` : 'aucune mesure reçue');
}
// Persistance : relue par l'API (/readings/latest lit MongoDB), avec le jeton de la session ADMIN du navigateur.
if (bo.token) {
  const latest = await (await fetch(`${T.api}/readings/latest`, { headers: { Authorization: `Bearer ${bo.token}` } })).json().catch(() => []);
  for (const room of ROOMS) {
    const last = bo.wsReadings.get(`${room}|TEMPERATURE`);
    const stored = last && latest.find((r) => r.roomId === room && r.type === 'TEMPERATURE' && r.timestamp >= last.timestamp);
    check(`MongoDB : mesure de la salle ${room} persistée (API /readings/latest)`, !!stored,
      stored ? `${stored.type} ${stored.value} ${stored.unit ?? ''}, edge ${stored.edgeId ?? 'non déclaré'}, ${new Date(stored.timestamp).toISOString()}` : 'absente');
  }
} else {
  check('MongoDB : persistance relue par l’API', false, 'jeton ADMIN non intercepté', 'NOT TESTED');
}
const boText = await bo.page.locator('body').innerText();
await shot(bo.page, 'back-office-admin-3-etages');
const unknownCount = (boText.match(/Source not declared/g) || []).length;
check('Back Office : provenance des mesures affichée', /pi-etage|simulateur|sbe-ml/.test(boText),
  `edges visibles : ${[...new Set(boText.match(/pi-etage-\d|simulateur|sbe-ml-(cloud|edge)/g) || [])].join(', ') || 'aucun'} ; `
  + `« Source not declared » : ${unknownCount}`);

// ---------- D. Assistant IA (question rapide : valeurs MongoDB vérifiées, réponse en < 65 s) ----------
async function askAssistant(app, open, ask, answerSel, name) {
  const t0 = Date.now();
  try {
    await open();
    const before = await app.page.locator(answerSel).count();
    await ask();
    const thinkingSeen = await app.page.getByText(/AI is thinking/).first().isVisible({ timeout: 3000 }).catch(() => false);
    // Nouvelle réponse (et non un message déjà présent, comme l'accueil du Front Office).
    await app.page.waitForFunction(([sel, n]) => document.querySelectorAll(sel).length > n,
      [answerSel, before], { timeout: 70000 });
    const answer = (await app.page.locator(answerSel).last().innerText()).trim();
    await shot(app.page, `${name.replace(/\s/g, '-').toLowerCase()}-assistant`);
    check(`${name} : assistant IA, réponse affichée`, answer.length > 0 && !/Request rejected|HTTP \d|did not answer/.test(answer),
      `${Date.now() - t0} ms, indicateur d’attente ${thinkingSeen ? 'vu' : 'non vu'} : ${clean(answer).replace(/\s+/g, ' ').slice(0, 160)}`);
  } catch (e) {
    await shot(app.page, `${name.replace(/\s/g, '-').toLowerCase()}-assistant-echec`);
    check(`${name} : assistant IA, réponse affichée`, false, `${Date.now() - t0} ms : ${String(e.message).slice(0, 160)}`);
  }
}
await askAssistant(bo,
  async () => { await bo.page.locator('a[href="#ai-assistant"]').first().click(); },
  async () => { await bo.page.getByRole('button', { name: 'What are the latest temperature, gas and smoke readings for room 101?' }).click(); },
  '.answer-bubble .answer-text', 'Back Office');
await askAssistant(fo,
  async () => { await fo.page.locator('a[href="/ai-assistant"]').first().click(); await fo.page.waitForURL(/ai-assistant/); },
  async () => { await fo.page.getByRole('button', { name: /Room 101 readings/ }).click(); },
  '.msg-assistant .msg-content', 'Front Office');

check('Aucune erreur HTTP API/IAM ni erreur console', problems.length === 0, problems.slice(0, 8).join(' ; ') || 'aucune');
await browser.close();

const summary = { cible: TARGET, date: new Date().toISOString(), dureeTotaleMs: Date.now() - started, results, problems };
writeFileSync(join(OUT, 'e2e-resultats.json'), JSON.stringify(summary, null, 2));
const md = [`# E2E ${TARGET} — ${summary.date}`, '', '| Étape | Statut | Durée | Détail |', '|---|---|---|---|',
  ...results.map((r) => `| ${r.step} | ${r.status} | ${r.ms} ms | ${String(r.detail).replace(/\|/g, '/').replace(/\n/g, ' ')} |`), ''];
writeFileSync(join(OUT, 'e2e-resultats.md'), md.join('\n'));
const failed = results.filter((r) => r.status === 'FAIL').length;
console.log(`\n${results.filter((r) => r.status === 'PASS').length} PASS / ${failed} FAIL / `
  + `${results.filter((r) => r.status === 'NOT TESTED').length} NOT TESTED — ${OUT}`);
process.exit(failed ? 1 : 0);
