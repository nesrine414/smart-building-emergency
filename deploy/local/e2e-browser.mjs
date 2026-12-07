// Validation NAVIGATEUR locale (Edge piloté par playwright-core) : connexion OAuth2 PKCE réelle sur l'IAM local,
// Front Office (OCCUPANT) et Back Office (ADMIN), affichage des vraies mesures pendant le scénario incendie.
//
// Prérequis : WildFly local (start-wildfly-local.ps1), ng serve des deux PWA (https://127.0.0.1:4200 et 4201),
// playwright-core installé (variable PLAYWRIGHT_CORE = chemin du module si hors du dépôt), Microsoft Edge.
// Identifiants des comptes LOCAUX : SBE_E2E_OCCUPANT_USER/PASSWORD, SBE_E2E_ADMIN_USER/PASSWORD (non affichés).
// Seule exception TLS : le certificat auto-signé du serveur de développement Angular (ng serve, ssl: true) est
// accepté dans CE navigateur de test ; l'IAM et l'API sont appelés en HTTP sur la boucle locale.
// Usage : node deploy/local/e2e-browser.mjs [dossier_de_preuves]
import { spawn } from 'node:child_process';
import { mkdirSync, writeFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..', '..');
const OUT = process.argv[2] ? resolve(process.argv[2]) : join(ROOT, 'docs', 'evidence-local-e2e', 'navigateur');
mkdirSync(OUT, { recursive: true });
const pw = process.env.PLAYWRIGHT_CORE ? pathToFileURL(process.env.PLAYWRIGHT_CORE).href : 'playwright-core';
const { chromium } = await import(pw);
const FO = 'https://127.0.0.1:4200';
const BO = 'https://127.0.0.1:4201';
const API = 'http://localhost:8081/api';
const results = [];
const check = (step, ok, detail) => { results.push({ step, ok, detail }); console.log(`[${ok ? 'PASS' : 'FAIL'}] ${step} : ${detail}`); };
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const env = (n) => { if (!process.env[n]) throw new Error(`variable ${n} absente`); return process.env[n]; };

// Reproductibilité : incident FIRE room-101 resté ouvert -> résolu par l'API ADMIN (comme un administrateur).
const adminToken = (await (await fetch('http://localhost:8081/iam/api/auth/login', { method: 'POST',
  headers: { 'Content-Type': 'application/json' },
  body: JSON.stringify({ username: env('SBE_E2E_ADMIN_USER'), password: env('SBE_E2E_ADMIN_PASSWORD') }) })).json()).token;
for (const i of (await (await fetch(`${API}/incidents`, { headers: { Authorization: `Bearer ${adminToken}` } })).json())
  .filter((x) => x.roomId === 'room-101' && x.type === 'FIRE' && x.status !== 'RESOLVED')) {
  await fetch(`${API}/incidents/${i.id}`, { method: 'PATCH',
    headers: { Authorization: `Bearer ${adminToken}`, 'Content-Type': 'application/json' }, body: JSON.stringify({ status: 'RESOLVED' }) });
  console.log(`  incident précédent ${i.id} résolu par l'API ADMIN`);
}

const browser = await chromium.launch({ channel: 'msedge', headless: true });
const problems = [];
async function openApp(name, url, user, password) {
  const ctx = await browser.newContext({ ignoreHTTPSErrors: true, viewport: { width: 1440, height: 1100 }, locale: 'fr-FR' });
  const page = await ctx.newPage();
  page.on('console', (m) => { if (m.type() === 'error') problems.push(`${name} console : ${m.text().slice(0, 200)}`); });
  page.on('response', (r) => { if (/\/(api|iam)\//.test(r.url()) && r.status() >= 400) problems.push(`${name} HTTP ${r.status()} ${r.url()}`); });
  await page.goto(url, { waitUntil: 'domcontentloaded' });
  await page.waitForURL(/\/login/, { timeout: 30000, waitUntil: 'commit' });
  await page.locator('button').first().click();
  await page.waitForURL(/\/iam\/api\/oauth2\/authorize/, { timeout: 30000, waitUntil: 'commit' });
  const authorizeUrl = new URL(page.url());
  await page.fill('input[name=username]', user);
  await page.fill('input[name=password]', password);
  await page.click('button[type=submit]');
  await page.waitForURL((u) => u.href.startsWith(url) && !/\/(callback|login)/.test(u.pathname), { timeout: 30000, waitUntil: 'commit' });
  check(`${name} : connexion OAuth2 PKCE (IAM local)`, authorizeUrl.searchParams.get('code_challenge_method') === 'S256',
    `client ${authorizeUrl.searchParams.get('client_id')}, PKCE ${authorizeUrl.searchParams.get('code_challenge_method')}, `
    + `retour ${authorizeUrl.searchParams.get('redirect_uri')}, page ${new URL(page.url()).pathname}`);
  return page;
}

const fo = await openApp('Front Office', FO, env('SBE_E2E_OCCUPANT_USER'), env('SBE_E2E_OCCUPANT_PASSWORD'));
const bo = await openApp('Back Office', BO, env('SBE_E2E_ADMIN_USER'), env('SBE_E2E_ADMIN_PASSWORD'));
// Pas de rechargement : les jetons sont gardés en mémoire (un rechargement renvoie à la connexion, voulu).

// Scénario incendie réel (simulateur du dépôt, inchangé) pendant que les deux pages sont ouvertes.
const sim = spawn('py', [join(ROOT, 'iot', 'simulator', 'simulator.py'), '--tls', '--scenario', 'fire', '--interval', '1',
  '--count', '40'], { cwd: ROOT, env: { ...process.env, PYTHONUTF8: '1' } });
const simDone = new Promise((r) => sim.on('close', r));

const room101 = async (page) => page.locator('.reading-card').filter({ hasText: '101' }).allInnerTexts().catch(() => []);
await sleep(12000);
const fo1 = await room101(fo);
await fo.screenshot({ path: join(OUT, 'front-office-1-debut-incendie.png'), fullPage: true });
await sleep(14000);
const fo2 = await room101(fo);
await fo.screenshot({ path: join(OUT, 'front-office-2-incendie.png'), fullPage: true });
check('Front Office : cartes de mesures de la salle 101 (valeurs réelles)', fo2.length >= 3,
  fo2.map((t) => t.replace(/\s+/g, ' ').slice(0, 90)).join(' | '));
check('Front Office : actualisation sans rechargement', JSON.stringify(fo1) !== JSON.stringify(fo2), 'valeurs différentes à 14 s d’intervalle');
await simDone;
await sleep(4000);

const foText = await fo.locator('body').innerText();
await fo.locator('a[href="/alerts"]').first().click().catch(() => {});
await sleep(3000);
const foAlerts = await fo.locator('body').innerText();
await fo.screenshot({ path: join(OUT, 'front-office-3-alertes.png'), fullPage: true });
check('Front Office : alerte incendie visible', /FIRE|incendie|Incendie/.test(foText + foAlerts) && /101/.test(foText + foAlerts),
  (foAlerts.match(/.*(FIRE|ncendie).*/g) || []).slice(0, 3).join(' | ').slice(0, 300));

await sleep(3000);
const boText = await bo.locator('body').innerText();
await bo.screenshot({ path: join(OUT, 'back-office-1-tableau-de-bord.png'), fullPage: true });
// Tableau « Latest Sensor Readings » : vraies mesures de la salle 101, signalées au-delà des seuils du backend.
const boRows = await bo.locator('section', { hasText: 'Latest Sensor Readings' }).locator('table tbody tr')
  .filter({ hasText: /Office 101|Room 101|room-101/ }).filter({ hasText: /^\s*(SMOKE|TEMPERATURE|GAS)\b/ }).allInnerTexts();
const boAlertRows = boRows.filter((r) => /High alert/i.test(r));
check('Back Office : mesures de la salle 101 dans le tableau (ADMIN)', boRows.length >= 3,
  boRows.slice(0, 4).map((r) => r.replace(/\s+/g, ' ').slice(0, 110)).join(' | '));
check('Back Office : mesures au-delà des seuils signalées (fumée, température)', boAlertRows.length >= 2,
  `${boAlertRows.length} ligne(s) « High alert » ; compteur : ${(boText.match(/\d+ active/) || ['?'])[0]}`);
check('Back Office : incident FIRE visible', /FIRE|ncendie/.test(boText), (boText.match(/.*(FIRE|ncendie).*/g) || []).slice(0, 3).join(' | ').slice(0, 300));
check('Aucune erreur HTTP API/IAM ni erreur console', problems.length === 0, problems.slice(0, 8).join(' ; ') || 'aucune');

await browser.close();
writeFileSync(join(OUT, 'navigateur-resultats.json'), JSON.stringify({ date: new Date().toISOString(), results, problems }, null, 2));
const failed = results.filter((r) => !r.ok).length;
console.log(`\n${results.length - failed} PASS / ${failed} FAIL`);
process.exit(failed ? 1 : 0);
