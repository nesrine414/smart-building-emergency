// Inspection EN LECTURE SEULE des deux tableaux de bord de production (Edge piloté par playwright-core).
// Connexion OAuth2 PKCE réelle (OCCUPANT sur www, ADMIN sur admin), puis parcours de chaque écran par les liens de
// l'application (les jetons sont en mémoire : un rechargement déconnecterait). Pour chaque écran : capture complète,
// texte affiché, erreurs de console, appels d'API en erreur. Les réponses JSON des GET /api/... sont enregistrées
// (bâtiments, salles, mesures, incidents) pour comparer l'écran aux données.
//
// Le script ne clique sur AUCUN bouton d'action (incident, actionneur, Push, IA, profil) : seulement des liens de
// navigation. Aucun POST/PATCH/DELETE n'est émis par le script.
// Identifiants lus dans l'environnement, jamais affichés ni écrits ; en-têtes Authorization jamais enregistrés :
//   SBE_PROD_OCCUPANT_USER / SBE_PROD_OCCUPANT_PASSWORD, SBE_PROD_ADMIN_USER / SBE_PROD_ADMIN_PASSWORD
// Prérequis : PLAYWRIGHT_CORE (chemin de playwright-core/index.mjs), Microsoft Edge.
// Usage : node deploy/inspect-dashboards.mjs [dossier_de_sortie]
import { mkdirSync, writeFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const OUT = process.argv[2] ? resolve(process.argv[2])
  : join(ROOT, 'docs', 'rihem-finalization', 'evidence', `inspection-${new Date().toISOString().slice(0, 10)}`);
const env = (n) => { if (!process.env[n]) { console.error(`variable ${n} absente`); process.exit(2); } return process.env[n]; };
const creds = {
  occ: [env('SBE_PROD_OCCUPANT_USER'), env('SBE_PROD_OCCUPANT_PASSWORD')],
  adm: [env('SBE_PROD_ADMIN_USER'), env('SBE_PROD_ADMIN_PASSWORD')],
};
const secrets = [creds.occ[1], creds.adm[1]];
const clean = (s) => secrets.reduce((t, p) => t.split(p).join('***'), String(s))
  .replace(/Bearer [A-Za-z0-9._-]+/g, 'Bearer ***').replace(/token=[^&\s"]+/g, 'token=***')
  .replace(/eyJ[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]+/g, '<jwt>');
mkdirSync(OUT, { recursive: true });
const pw = process.env.PLAYWRIGHT_CORE ? pathToFileURL(process.env.PLAYWRIGHT_CORE).href : 'playwright-core';
const { chromium } = await import(pw);
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const report = { date: new Date().toISOString(), apps: {} };

async function login(page, url, [user, password]) {
  await page.goto(url, { waitUntil: 'domcontentloaded' });
  await page.waitForURL(/\/login/, { timeout: 30000, waitUntil: 'commit' });
  await page.locator('button').first().click();
  await page.waitForURL(/\/oauth2\/authorize/, { timeout: 30000, waitUntil: 'commit' });
  await page.fill('input[name=username]', user);
  await page.fill('input[name=password]', password);
  await page.click('button[type=submit]');
  return page.waitForURL((u) => u.href.startsWith(url) && !/\/(callback|login)/.test(u.pathname),
    { timeout: 30000, waitUntil: 'commit' }).then(() => true, () => false);
}

async function inspectApp(name, url, account, screens) {
  const browser = await chromium.launch({ channel: 'msedge', headless: true });
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 1000 }, locale: 'fr-FR' });
  const page = await ctx.newPage();
  const app = { url, screens: [], apiErrors: [], console: [], api: {}, wsMessages: 0 };
  let current = 'connexion';
  page.on('console', (m) => { if (['error', 'warning'].includes(m.type())) app.console.push(`[${current}] ${m.type()}: ${clean(m.text()).slice(0, 240)}`); });
  page.on('pageerror', (e) => app.console.push(`[${current}] exception: ${clean(e.message).slice(0, 240)}`));
  page.on('response', async (r) => {
    const u = new URL(r.url());
    if (!/\/(api|iam)\//.test(u.pathname)) return;
    if (r.status() >= 400) app.apiErrors.push(`[${current}] ${r.request().method()} ${r.status()} ${u.pathname}`);
    if (r.request().method() === 'GET' && /\/api\//.test(u.pathname) && r.status() === 200
        && (r.headers()['content-type'] || '').includes('json')) {
      try { app.api[u.pathname + (u.search ? clean(u.search) : '')] = await r.json(); } catch { /* corps vide */ }
    }
  });
  page.on('websocket', (ws) => ws.on('framereceived', () => { app.wsMessages++; }));

  const ok = await login(page, url, account);
  app.login = ok ? 'réussie' : `échec (page ${new URL(page.url()).pathname})`;
  if (!ok) {
    const text = await page.locator('body').innerText().catch(() => '');
    app.loginText = clean(text).replace(/\s+/g, ' ').slice(0, 400);
    await page.screenshot({ path: join(OUT, `${name}-00-connexion-echec.png`), fullPage: true });
  } else {
    await sleep(6000); // chargements REST et premiers messages WebSocket
    for (const [i, s] of screens.entries()) {
      current = s.label;
      try {
        if (s.link) {
          const link = page.locator(`a[href="${s.link}"]`).first();
          if (await link.count()) { await link.click(); } else { app.screens.push({ ecran: s.label, absent: `lien ${s.link} introuvable` }); continue; }
          await sleep(s.wait ?? 3000);
        }
        const target = s.section ? page.locator(s.section).first() : page.locator('body');
        const text = await target.innerText({ timeout: 5000 }).catch(() => '(section introuvable)');
        const file = `${name}-${String(i + 1).padStart(2, '0')}-${s.label.replace(/[^a-z0-9]+/gi, '-').toLowerCase()}.png`;
        await (s.section && await target.count() ? target.screenshot({ path: join(OUT, file) }) : page.screenshot({ path: join(OUT, file), fullPage: true }));
        app.screens.push({ ecran: s.label, chemin: new URL(page.url()).pathname, capture: file,
          texte: clean(text).replace(/[ \t]+/g, ' ').replace(/\n{2,}/g, '\n').slice(0, 4000) });
      } catch (e) {
        app.screens.push({ ecran: s.label, erreur: clean(e.message).slice(0, 200) });
      }
    }
  }
  await browser.close();
  report.apps[name] = app;
  console.log(`${name} : connexion ${app.login}, ${app.screens.length} écrans, ${app.apiErrors.length} erreurs d'API, `
    + `${app.console.length} messages de console, ${app.wsMessages} messages WebSocket`);
}

await inspectApp('frontoffice', 'https://www.sbe-team.me', creds.occ, [
  { label: 'tableau de bord' },
  { label: 'alertes', link: '/alerts' },
  { label: 'plan du bâtiment', link: '/building-map' },
  { label: 'assistant IA', link: '/ai-assistant' },
  { label: 'notifications', link: '/notifications' },
  { label: 'profil', link: '/profile' },
  { label: 'retour tableau de bord', link: '/dashboard' },
]);
await inspectApp('backoffice', 'https://admin.sbe-team.me', creds.adm, [
  { label: 'page complète' },
  { label: 'vue d’ensemble', section: '#overview' },
  { label: 'plan du bâtiment', section: '#building-map' },
  { label: 'alertes', section: '#alerts' },
  { label: 'incidents', section: '#incidents' },
  { label: 'capteurs', section: '#sensors' },
  { label: 'assistant IA', section: '#ai-assistant' },
  { label: 'profil occupant et Push', section: '#occupant-profile' },
]);

writeFileSync(join(OUT, 'inspection.json'), JSON.stringify(report, null, 2));
console.log(`Résultats : ${OUT}`);
