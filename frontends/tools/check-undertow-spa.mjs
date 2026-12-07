#!/usr/bin/env node
// Validation du fallback SPA Undertow et des types MIME des deux PWA (lecture seule, sans compte).
//
// Production (après application de deploy/wildfly-config/migrate-spa-fallback.cli) :
//   node frontends/tools/check-undertow-spa.mjs --out docs/evidence-<date>
//
// Banc local (WildFly 42.0.1.Final, hôtes de test et WAR de test /api et /iam) :
//   node frontends/tools/check-undertow-spa.mjs --www www.local.test --admin admin.local.test \
//        --connect 127.0.0.1 --insecure-local --fixtures --label "..." --out <dossier>
//
// --insecure-local : accepte le certificat autosigné du banc ; refusé si --connect n'est pas local.
// --fixtures       : des WAR de test sont déployés sous /api (td + WebSocket /ws/events) et /iam (ping)
//                    sur l'hôte www ; sans cette option, /api et /iam doivent répondre par un vrai 404
//                    sur les hôtes des PWA (en production, l'API est servie par api.sbe-team.me).
// Code de sortie 1 si un contrôle échoue.

import http from 'node:http';
import https from 'node:https';
import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';

const args = process.argv.slice(2);
const option = (name, fallback) => {
  const index = args.indexOf(`--${name}`);
  return index >= 0 ? args[index + 1] : fallback;
};
const flag = name => args.includes(`--${name}`);

const WWW = option('www', 'www.sbe-team.me');
const ADMIN = option('admin', 'admin.sbe-team.me');
const CONNECT = option('connect', null);
const HTTPS_PORT = Number(option('https-port', 443));
const HTTP_PORT = Number(option('http-port', 80));
const FIXTURES = flag('fixtures');
const INSECURE = flag('insecure-local');
const LABEL = option('label', 'production');
const OUT = option('out', null);

if (INSECURE && !['127.0.0.1', 'localhost', '::1'].includes(CONNECT ?? '')) {
  console.error('--insecure-local est réservé au banc local (--connect 127.0.0.1).');
  process.exit(2);
}

function request(host, urlPath, { secure = true, headers = {} } = {}) {
  const lib = secure ? https : http;
  return new Promise((resolve, reject) => {
    const req = lib.request({
      host: CONNECT ?? host,
      port: secure ? HTTPS_PORT : HTTP_PORT,
      path: urlPath,
      method: 'GET',
      servername: secure ? host : undefined,
      rejectUnauthorized: !INSECURE,
      headers: { Host: host, ...headers },
      timeout: 15000
    }, res => {
      let body = '';
      res.setEncoding('utf8');
      res.on('data', chunk => { body += chunk; });
      res.on('end', () => resolve({ status: res.statusCode, headers: res.headers, body }));
    });
    req.on('timeout', () => req.destroy(new Error('timeout')));
    req.on('error', reject);
    req.end();
  });
}

/** Poignée de main WebSocket brute (permet Host/SNI distincts de l'adresse de connexion). */
function websocket(host, urlPath) {
  return new Promise(resolve => {
    const req = https.request({
      host: CONNECT ?? host,
      port: HTTPS_PORT,
      path: urlPath,
      servername: host,
      rejectUnauthorized: !INSECURE,
      headers: {
        Host: host,
        Connection: 'Upgrade',
        Upgrade: 'websocket',
        'Sec-WebSocket-Version': '13',
        'Sec-WebSocket-Key': crypto.randomBytes(16).toString('base64'),
        Origin: `https://${host}`
      },
      timeout: 15000
    });
    req.on('upgrade', (res, socket) => {
      let firstFrame = '';
      const timer = setTimeout(() => { socket.destroy(); resolve({ status: res.statusCode, firstFrame }); }, 3000);
      socket.on('data', data => {
        // Trame serveur non masquée, texte court : octet 0 = 0x81, octet 1 = longueur.
        if (data[0] === 0x81 && data[1] < 126) firstFrame = data.subarray(2, 2 + data[1]).toString('utf8');
        clearTimeout(timer);
        socket.destroy();
        resolve({ status: res.statusCode, firstFrame });
      });
    });
    req.on('response', res => {
      let body = '';
      res.on('data', chunk => { body += chunk; });
      res.on('end', () => resolve({ status: res.statusCode, body }));
    });
    req.on('error', error => resolve({ status: 0, error: error.message }));
    req.end();
  });
}

const results = [];
function check(group, name, ok, detail) {
  results.push({ group, name, status: ok ? 'PASS' : 'FAIL', detail });
  console.log(`[${ok ? 'PASS' : 'FAIL'}] ${group} — ${name} : ${detail}`);
}

const isAngular = body => body.includes('<app-root');
const type = response => (response.headers['content-type'] ?? '').split(';')[0];

async function expectSpa(host, urlPath, title) {
  const r = await request(host, urlPath);
  check('Fallback SPA', `${host}${urlPath}`, r.status === 200 && isAngular(r.body) && r.body.includes(title) && type(r) === 'text/html',
    `HTTP ${r.status}, ${type(r)}, ${isAngular(r.body) ? 'index.html Angular' : 'pas index.html'}`);
}

async function expectStatic(host, urlPath, expectedType) {
  const r = await request(host, urlPath);
  check('Fichiers statiques', `${host}${urlPath}`, r.status === 200 && type(r) === expectedType && !isAngular(r.body),
    `HTTP ${r.status}, ${type(r)} (attendu ${expectedType})`);
}

async function expectRealNotFound(group, host, urlPath) {
  const r = await request(host, urlPath);
  check(group, `${host}${urlPath}`, r.status === 404 && !isAngular(r.body),
    `HTTP ${r.status}, ${isAngular(r.body) ? 'index.html Angular renvoyé (incorrect)' : 'vrai 404, pas de HTML Angular'}`);
}

const apps = [
  { host: WWW, title: 'SafeBuilding', routes: ['/', '/login', '/callback?code=test&state=test', '/dashboard', '/alerts', '/incidents', '/building-map', '/safety-status', '/route-angular-inconnue'] },
  { host: ADMIN, title: 'AdminPwa', routes: ['/', '/login', '/callback?code=test&state=test', '/dashboard', '/route-angular-inconnue'] }
];

for (const app of apps) {
  for (const route of app.routes) await expectSpa(app.host, route, app.title);

  const manifest = await request(app.host, '/manifest.webmanifest');
  const contentTypes = [manifest.headers['content-type']].flat();
  let parsed = null;
  try { parsed = JSON.parse(manifest.body); } catch { /* invalide */ }
  check('MIME', `${app.host}/manifest.webmanifest`,
    manifest.status === 200 && type(manifest) === 'application/manifest+json' && contentTypes.length === 1 && !!parsed?.icons?.length,
    `HTTP ${manifest.status}, Content-Type « ${contentTypes.join(' | ')} », JSON ${parsed ? 'valide' : 'invalide'}`);

  await expectStatic(app.host, '/ngsw.json', 'application/json');
  await expectStatic(app.host, '/ngsw-worker.js', 'application/javascript');
  await expectStatic(app.host, '/icons/icon-192x192.png', 'image/png');
  await expectStatic(app.host, '/favicon.ico', 'image/x-icon');

  for (const missing of ['/fichier-inexistant.js', '/image-inexistante.png', '/style-inexistant.css', '/icons/absente.png', '/chunk-ABCDEF12.js']) {
    await expectRealNotFound('Vrais 404 statiques', app.host, missing);
  }

  const index = await request(app.host, '/dashboard');
  check('En-têtes', `${app.host} HSTS / nosniff / cache`,
    /max-age=\d+; includeSubDomains; preload/.test(index.headers['strict-transport-security'] ?? '') &&
      index.headers['x-content-type-options'] === 'nosniff' && /no-cache/.test(index.headers['cache-control'] ?? ''),
    `HSTS « ${index.headers['strict-transport-security']} », nosniff « ${index.headers['x-content-type-options']} », Cache-Control « ${index.headers['cache-control']} »`);

  for (const route of ['/dashboard', '/callback?code=test&state=test']) {
    const r = await request(app.host, route, { secure: false });
    const expected = `https://${app.host}${route}`;
    check('HTTP → HTTPS', `http://${app.host}${route}`,
      [301, 302, 307, 308].includes(r.status) && r.headers.location === expected,
      `HTTP ${r.status} → ${r.headers.location ?? 'aucune'} (attendu ${expected}, chemin conservé)`);
  }
}

// API, IAM, WebSocket : jamais interceptés par le fallback.
if (FIXTURES) {
  const td = await request(WWW, '/api/td');
  check('API', `${WWW}/api/td (WAR de test)`, td.status === 200 && td.body.includes('api.war de test'),
    `HTTP ${td.status}, ${td.body.includes('api.war de test') ? 'réponse du WAR /api' : 'PAS la réponse du WAR'}`);
  const ping = await request(WWW, '/iam/ping');
  check('IAM', `${WWW}/iam/ping (WAR de test)`, ping.status === 200 && ping.body.includes('iam.war de test'),
    `HTTP ${ping.status}, ${ping.body.includes('iam.war de test') ? 'réponse du WAR /iam' : 'PAS la réponse du WAR'}`);
}
for (const host of [WWW, ADMIN]) {
  await expectRealNotFound('API 404', host, '/api/route-inexistante');
  await expectRealNotFound('API 404', host, '/api/buildings/inexistant/rooms');
  await expectRealNotFound('IAM 404', host, '/iam/route-inexistante');
  await expectRealNotFound('IAM 404', host, '/iam/api/oauth2/inexistant');
  await expectRealNotFound('WebSocket', host, '/ws/route-inexistante');
}

const ws = await websocket(WWW, '/api/ws/events');
if (FIXTURES) {
  check('WebSocket', `wss://${WWW}/api/ws/events (WAR de test)`, ws.status === 101 && ws.firstFrame.includes('fixture'),
    `HTTP ${ws.status}${ws.firstFrame ? `, 1re trame « ${ws.firstFrame} »` : ''}${ws.error ? `, ${ws.error}` : ''}`);
} else {
  check('WebSocket', `wss://${WWW}/api/ws/events (hôte PWA)`, ws.status !== 200 && !isAngular(ws.body ?? ''),
    `HTTP ${ws.status} (pas de HTML Angular ; le WebSocket de production est sur api.sbe-team.me)`);
}
const wsAdmin = await websocket(ADMIN, '/api/ws/events');
check('WebSocket', `wss://${ADMIN}/api/ws/events`, wsAdmin.status !== 200 && !isAngular(wsAdmin.body ?? ''),
  `HTTP ${wsAdmin.status}, ${isAngular(wsAdmin.body ?? '') ? 'HTML Angular (incorrect)' : 'non intercepté par le fallback'}`);

const failed = results.filter(r => r.status === 'FAIL').length;
console.log(`\n${LABEL} : ${results.length - failed} PASS, ${failed} FAIL`);

if (OUT) {
  fs.mkdirSync(OUT, { recursive: true });
  const stamp = new Date().toISOString().replace(/[:.]/g, '-');
  const slug = LABEL.toLowerCase().replace(/[^a-z0-9]+/g, '-').replace(/^-|-$/g, '');
  const file = path.join(OUT, `undertow-spa-${slug}-${stamp}.md`);
  fs.writeFileSync(file, [
    `# Undertow SPA / MIME — ${LABEL} — ${new Date().toISOString()}`,
    '',
    `Généré par \`frontends/tools/check-undertow-spa.mjs\` (hôtes ${WWW}, ${ADMIN}${CONNECT ? `, connexion ${CONNECT}` : ''}${FIXTURES ? ', WAR de test /api et /iam' : ''}).`,
    '',
    `Résultat : ${results.length - failed} PASS, ${failed} FAIL`,
    '',
    '| Groupe | Contrôle | Statut | Détail |',
    '|---|---|---|---|',
    ...results.map(r => `| ${r.group} | ${r.name} | ${r.status} | ${String(r.detail).replace(/\|/g, '\\|')} |`),
    ''
  ].join('\n'));
  console.log(`Rapport : ${file}`);
}
process.exitCode = failed ? 1 : 0;
