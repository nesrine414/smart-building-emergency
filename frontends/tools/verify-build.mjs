#!/usr/bin/env node
// Vérification des builds de production des deux PWA (Personne 3 — Rihem), sans réseau.
//
//   cd frontends/frontoffice && npm run build
//   cd frontends/backoffice  && npm run build
//   node frontends/tools/verify-build.mjs [dossier-de-sortie]
//
// Contrôle : fichiers JSON de configuration, contenu de dist/<projet>/browser (statique, servi par
// Undertow), manifeste et icônes, Service Worker, URL de production, absence de chemins /api
// relatifs, callbacks OAuth, absence de secrets dans les fichiers livrés.

import fs from 'node:fs';
import path from 'node:path';

const ROOT = path.resolve(import.meta.dirname, '..');

const apps = [
  {
    name: 'Front Office',
    dir: 'frontoffice',
    project: 'client-pwa',
    clientId: 'sbe-front',
    callback: 'https://www.sbe-team.me/callback',
    title: 'SafeBuilding'
  },
  {
    name: 'Back Office',
    dir: 'backoffice',
    project: 'admin-pwa',
    clientId: 'sbe-admin',
    callback: 'https://admin.sbe-team.me/callback',
    title: 'AdminPwa' // vérifié par deploy/server/deploy-app.sh après déploiement
  }
];

const EXPECTED_URLS = [
  'https://api.sbe-team.me/api',
  'https://iam.sbe-team.me/iam/api',
  'wss://api.sbe-team.me/api/ws/events',
  'https://iam.sbe-team.me/iam/api/oauth2',
  'https://iam.sbe-team.me/iam/api/oauth2/.well-known/openid-configuration'
];

const SECRET_PATTERNS = [
  ['clé privée PEM', /-----BEGIN [A-Z ]*PRIVATE KEY-----/],
  ['JWT', /eyJ[A-Za-z0-9_-]{10,}\.eyJ[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}/],
  ['clé AWS', /\bAKIA[0-9A-Z]{16}\b/],
  ['client_secret', /client_secret["']?\s*[:=]\s*["'][^"']+["']/i],
  ['mot de passe', /\b(password|passwd|pwd)["']?\s*[:=]\s*["'][^"']{4,}["']/i],
  ['clé privée VAPID', /vapid[_-]?private/i],
  ['MQTT', /MQTT_[A-Z_]*PASSWORD/]
];

const results = [];
const record = (app, name, ok, detail) => {
  results.push({ app, name, status: ok ? 'PASS' : 'FAIL', detail });
  console.log(`[${ok ? 'PASS' : 'FAIL'}] ${app} — ${name} : ${detail}`);
};

for (const app of apps) {
  const base = path.join(ROOT, app.dir);

  for (const file of ['package.json', 'angular.json', 'ngsw-config.json', 'tsconfig.json', 'tsconfig.app.json', 'public/manifest.webmanifest']) {
    try {
      // tsconfig peut contenir des commentaires : ils sont retirés avant l'analyse.
      let text = fs.readFileSync(path.join(base, file), 'utf8').replace(/^﻿/, '');
      if (file.startsWith('tsconfig')) text = text.replace(/\/\*[\s\S]*?\*\//g, '').replace(/^\s*\/\/.*$/gm, '');
      JSON.parse(text);
      record(app.name, `JSON ${file}`, true, 'valide');
    } catch (error) {
      record(app.name, `JSON ${file}`, false, error.message);
    }
  }

  const angular = JSON.parse(fs.readFileSync(path.join(base, 'angular.json'), 'utf8').replace(/^﻿/, ''));
  const build = angular.projects[app.project].architect.build;
  const production = build.configurations.production;
  record(app.name, 'remplacement environment.prod.ts', !!production.fileReplacements?.some(r => r.with.endsWith('environment.prod.ts')),
    JSON.stringify(production.fileReplacements ?? null));
  record(app.name, 'build statique (aucune cible serveur)', !build.options.server && !build.options.ssr && !build.options.prerender,
    `server=${build.options.server ?? 'absent'}, ssr=${build.options.ssr ?? 'absent'}, outputMode=${build.options.outputMode ?? 'défaut (browser)'}`);

  const pkg = JSON.parse(fs.readFileSync(path.join(base, 'package.json'), 'utf8'));
  const serverScripts = Object.entries(pkg.scripts).filter(([name, cmd]) => name !== 'start' && /node .*server|ng serve|serve:ssr/.test(`${name} ${cmd}`));
  record(app.name, 'aucun script de serveur Node en production', serverScripts.length === 0,
    serverScripts.length ? JSON.stringify(serverScripts) : '« start » = ng serve réservé au développement');

  const env = fs.readFileSync(path.join(base, 'src/environments/environment.prod.ts'), 'utf8');
  record(app.name, 'environment.prod.ts : production true, sans mock', /production:\s*true/.test(env) && /useMock:\s*false/.test(env),
    'production: true, useMock: false');

  const browser = path.join(base, 'dist', app.project, 'browser');
  if (!fs.existsSync(browser)) {
    record(app.name, 'dist', false, `${browser} absent : lancer npm run build`);
    continue;
  }

  const distEntries = fs.readdirSync(path.join(base, 'dist', app.project));
  record(app.name, 'dist sans bundle serveur', !distEntries.includes('server'), distEntries.join(', '));

  const files = fs.readdirSync(browser);
  for (const required of ['index.html', 'manifest.webmanifest', 'ngsw.json', 'ngsw-worker.js', 'safety-worker.js', 'favicon.ico']) {
    record(app.name, `fichier ${required}`, files.includes(required), files.includes(required) ? 'présent' : 'ABSENT');
  }
  const js = files.filter(f => f.endsWith('.js') && !f.includes('worker'));
  const css = files.filter(f => f.endsWith('.css'));
  record(app.name, 'bundles JS/CSS', js.length > 0 && css.length > 0, `${js.length} JS, ${css.length} CSS`);

  const index = fs.readFileSync(path.join(browser, 'index.html'), 'utf8');
  record(app.name, 'index.html', index.includes('<base href="/">') && index.includes('rel="manifest"') && index.includes(app.title),
    `<base href="/">, lien manifeste, titre « ${/<title>([^<]*)/.exec(index)?.[1]} »`);

  const manifest = JSON.parse(fs.readFileSync(path.join(browser, 'manifest.webmanifest'), 'utf8'));
  const missingIcons = (manifest.icons ?? []).filter(icon => !fs.existsSync(path.join(browser, icon.src)));
  const has192 = manifest.icons?.some(i => i.sizes === '192x192');
  const has512 = manifest.icons?.some(i => i.sizes === '512x512');
  record(app.name, 'manifeste installable',
    !!manifest.name && !!manifest.short_name && manifest.display === 'standalone' && !!manifest.start_url && has192 && has512 && missingIcons.length === 0,
    `« ${manifest.name} », ${manifest.icons?.length} icônes (192 : ${has192}, 512 : ${has512}), manquantes : ${missingIcons.length}`);

  const ngsw = JSON.parse(fs.readFileSync(path.join(browser, 'ngsw.json'), 'utf8'));
  const hashed = Object.keys(ngsw.hashTable);
  const missingHashed = hashed.filter(f => !fs.existsSync(path.join(browser, f)));
  const cachesApi = JSON.stringify(ngsw.dataGroups ?? []).includes('api');
  record(app.name, 'Service Worker', hashed.includes('/index.html') && hashed.includes('/manifest.webmanifest') && missingHashed.length === 0 && !cachesApi,
    `${hashed.length} fichiers précachés, manifeste inclus, ${missingHashed.length} manquant(s), aucune donnée API en cache`);

  const bundle = js.map(f => fs.readFileSync(path.join(browser, f), 'utf8')).join('\n');
  for (const url of EXPECTED_URLS) {
    record(app.name, `URL ${url}`, bundle.includes(url), bundle.includes(url) ? 'présente' : 'ABSENTE');
  }
  record(app.name, `client_id ${app.clientId}`, bundle.includes(`"${app.clientId}"`), 'présent');
  record(app.name, `callback ${app.callback}`, bundle.includes(app.callback), 'présent');

  const otherCallback = apps.find(a => a !== app).callback;
  record(app.name, 'pas le callback de l’autre application', !bundle.includes(otherCallback), otherCallback);

  const relative = [...bundle.matchAll(/["'`](\/api(?:\/[^"'`]*)?|\/iam\/api[^"'`]*)["'`]/g)].map(m => m[1]);
  record(app.name, 'aucun chemin API relatif', relative.length === 0, relative.length ? relative.slice(0, 5).join(', ') : 'aucun');
  record(app.name, 'aucune URL ws:// ou http:// vers l’API', !/(ws|http):\/\/(api|iam)\.sbe-team\.me/.test(bundle), 'uniquement wss:// et https://');
  record(app.name, 'aucune URL de développement', !/localhost:808\d|smartbuilding\.local/.test(bundle), 'localhost:8081 / *.smartbuilding.local absents');

  // PKCE S256 et state embarqués (logique de core/auth/oidc-utils.ts).
  const pkce = ['code_challenge_method', 'S256', 'SHA-256', 'code_verifier', 'state'].filter(k => !bundle.includes(k));
  record(app.name, 'PKCE S256 / state dans le bundle', pkce.length === 0, pkce.length ? `absent : ${pkce.join(', ')}` : 'code_challenge_method=S256, SHA-256, code_verifier, state');

  // ---- Compatibilité avec la configuration Undertow (deploy/wildfly-config) ----
  // spa-fallback : HTTPS, hors /api,/iam,/ws,/.well-known, dernier segment sans extension -> /index.html.
  const allFiles = [];
  const walkAll = dir => {
    for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
      const full = path.join(dir, entry.name);
      if (entry.isDirectory()) walkAll(full);
      else allFiles.push('/' + path.relative(browser, full).split(path.sep).join('/'));
    }
  };
  walkAll(browser);
  const noExtension = allFiles.filter(f => !/[.][A-Za-z0-9]+$/.test(f));
  record(app.name, 'Undertow : tous les fichiers ont une extension', noExtension.length === 0,
    noExtension.length ? `réécrits en index.html par spa-fallback : ${noExtension.join(', ')}` : `${allFiles.length} fichiers`);
  const reserved = allFiles.filter(f => /^\/(api|iam|ws|\.well-known)(\/|$)/.test(f));
  record(app.name, 'Undertow : aucun fichier sous /api, /iam, /ws, /.well-known', reserved.length === 0,
    reserved.length ? reserved.join(', ') : 'aucun');
  const refs = [...index.matchAll(/(?:src|href)="([^"]+)"/g)].map(m => m[1]).filter(r => !/^(https?:|data:|#|\/$)/.test(r) && r !== '/');
  const missingRefs = refs.filter(r => !fs.existsSync(path.join(browser, r.replace(/^\//, ''))));
  record(app.name, 'index.html : ressources référencées présentes', missingRefs.length === 0,
    missingRefs.length ? `absentes : ${missingRefs.join(', ')}` : `${refs.length} référence(s) : ${refs.join(', ')}`);
  const routesSource = fs.readFileSync(path.join(base, 'src/app/app.routes.ts'), 'utf8');
  const routePaths = [...routesSource.matchAll(/path:\s*'([^']*)'/g)].map(m => m[1]);
  const dotted = routePaths.filter(p => p.includes('.'));
  record(app.name, 'Undertow : routes Angular sans extension', dotted.length === 0,
    dotted.length ? `routes avec un point (non réécrites) : ${dotted.join(', ')}` : routePaths.filter(Boolean).map(p => `/${p}`).join(' '));
  const mockFiles = allFiles.filter(f => /^\/mock(\/|$)/.test(f));
  record(app.name, 'aucune donnée simulée livrée (public/mock exclu du build de production)', mockFiles.length === 0,
    mockFiles.length ? mockFiles.join(', ') : 'aucun fichier /mock');

  const shipped = [];
  const walk = dir => {
    for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
      const full = path.join(dir, entry.name);
      if (entry.isDirectory()) walk(full);
      else if (/\.(js|html|json|webmanifest|css|txt)$/.test(entry.name)) shipped.push(full);
    }
  };
  walk(browser);
  const leaks = [];
  for (const file of shipped) {
    const text = fs.readFileSync(file, 'utf8');
    for (const [label, pattern] of SECRET_PATTERNS) {
      if (pattern.test(text)) leaks.push(`${label} dans ${path.relative(browser, file)}`);
    }
  }
  record(app.name, 'aucun secret dans les fichiers livrés', leaks.length === 0,
    leaks.length ? leaks.join(' ; ') : `${shipped.length} fichiers analysés`);
}

const failed = results.filter(r => r.status === 'FAIL').length;
const outDir = process.argv[2];
if (outDir) {
  fs.mkdirSync(outDir, { recursive: true });
  const stamp = new Date().toISOString().replace(/[:.]/g, '-');
  const file = path.join(outDir, `build-check-${stamp}.md`);
  fs.writeFileSync(file, [
    `# Vérification des builds de production — ${new Date().toISOString()}`,
    '',
    `Généré par \`frontends/tools/verify-build.mjs\`. Résultat : ${results.length - failed} PASS, ${failed} FAIL.`,
    '',
    '| Application | Contrôle | Statut | Détail |',
    '|---|---|---|---|',
    ...results.map(r => `| ${r.app} | ${r.name} | ${r.status} | ${String(r.detail).replace(/\|/g, '\\|')} |`),
    ''
  ].join('\n'));
  console.log(`Rapport : ${file}`);
}
console.log(`\n${results.length - failed} PASS, ${failed} FAIL`);
process.exitCode = failed ? 1 : 0;
