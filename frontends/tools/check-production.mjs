#!/usr/bin/env node
// Vérifications publiques, en LECTURE SEULE, de la production SafeBuilding (Personne 3 — Rihem).
//
//   node frontends/tools/check-production.mjs [dossier-de-sortie]
//
// Aucun compte, aucun token, aucune écriture : requêtes GET/HEAD/OPTIONS, poignées de main TLS
// et WebSocket sans jeton. Aucun message MQTT n'est publié (seule la négociation TLS du port 8883
// est testée). Node >= 22 (fetch et WebSocket natifs).
//
// Sortie : <dossier>/production-check-<horodatage>.json et .md, code de sortie 1 si un contrôle échoue.

import tls from 'node:tls';
import fs from 'node:fs';
import path from 'node:path';

const DOMAIN = 'sbe-team.me';
const WWW = `https://www.${DOMAIN}`;
const ADMIN = `https://admin.${DOMAIN}`;
const API = `https://api.${DOMAIN}/api`;
const IAM_ISSUER = `https://iam.${DOMAIN}/iam/api/oauth2`;
const WSS = `wss://api.${DOMAIN}/api/ws/events`;

const results = [];
const startedAt = new Date();

function record(group, name, status, detail, evidence = {}) {
  results.push({ group, name, status, detail, evidence });
  const mark = { PASS: 'PASS', FAIL: 'FAIL', WARN: 'WARN', INFO: 'INFO' }[status];
  console.log(`[${mark}] ${group} — ${name} : ${detail}`);
}

async function http(url, init = {}) {
  const response = await fetch(url, { redirect: 'manual', signal: AbortSignal.timeout(15000), ...init });
  const body = init.method === 'HEAD' || init.method === 'OPTIONS' ? '' : await response.text();
  return { status: response.status, headers: Object.fromEntries(response.headers), body };
}

function title(body) {
  return /<title>([^<]*)<\/title>/i.exec(body)?.[1] ?? null;
}

async function check(group, name, fn) {
  try {
    await fn();
  } catch (error) {
    record(group, name, 'FAIL', `exception : ${error?.message ?? error}`);
  }
}

// ---------------------------------------------------------------- PWA et routes Angular

const routes = {
  [WWW]: { title: 'SafeBuilding', paths: ['/', '/login', '/callback', '/dashboard', '/alerts', '/incidents', '/building-map'] },
  [ADMIN]: { title: 'AdminPwa', paths: ['/', '/login', '/callback', '/dashboard'] }
};

for (const [origin, spec] of Object.entries(routes)) {
  for (const route of spec.paths) {
    await check('Routes Angular', `${origin}${route}`, async () => {
      const r = await http(`${origin}${route}`);
      const isApp = (title(r.body) ?? '').includes(spec.title) && r.body.includes('<app-root');
      const status = isApp && r.status === 200 ? 'PASS' : isApp ? 'WARN' : 'FAIL';
      record('Routes Angular', `${origin}${route}`, status,
        `HTTP ${r.status}, application ${isApp ? 'servie' : 'NON servie'}` +
        (isApp && r.status !== 200 ? ' (index.html servi avec un statut non 200 : fallback Undertow error-page)' : ''),
        { status: r.status, title: title(r.body) });
    });
  }

  await check('PWA', `${origin}/manifest.webmanifest`, async () => {
    const r = await http(`${origin}/manifest.webmanifest`);
    let manifest = null;
    try { manifest = JSON.parse(r.body); } catch { /* pas du JSON */ }
    const type = r.headers['content-type'] ?? '';
    const ok = r.status === 200 && manifest?.icons?.length > 0;
    const goodMime = /application\/(manifest\+)?json/.test(type);
    record('PWA', `${origin}/manifest.webmanifest`, ok ? (goodMime ? 'PASS' : 'WARN') : 'FAIL',
      ok ? `JSON valide « ${manifest.name} », ${manifest.icons.length} icônes, Content-Type « ${type} »` +
           (goodMime ? '' : ' (attendu : application/manifest+json)')
         : `HTTP ${r.status}, Content-Type « ${type} », manifeste absent ou invalide`,
      { status: r.status, contentType: type, name: manifest?.name });
  });

  for (const file of ['ngsw.json', 'ngsw-worker.js']) {
    await check('PWA', `${origin}/${file}`, async () => {
      const r = await http(`${origin}/${file}`);
      const ok = r.status === 200 && (file !== 'ngsw.json' || !!JSON.parse(r.body).hashTable);
      let built = '';
      if (file === 'ngsw.json' && ok) built = `, build du ${new Date(JSON.parse(r.body).timestamp).toISOString()}`;
      record('PWA', `${origin}/${file}`, ok ? 'PASS' : 'FAIL', `HTTP ${r.status}${built}`, { status: r.status });
    });
  }

  await check('Déploiement', `${origin} — URL API embarquées`, async () => {
    const index = await http(`${origin}/`);
    const scripts = [...index.body.matchAll(/src="([^"]+\.js)"/g)].map(m => m[1]);
    const ngsw = JSON.parse((await http(`${origin}/ngsw.json`)).body);
    const chunks = Object.keys(ngsw.hashTable).filter(f => f.endsWith('.js') && !f.includes('worker'));
    let absolute = false;
    let wss = false;
    for (const chunk of new Set([...scripts.map(s => `/${s}`), ...chunks])) {
      const js = (await http(`${origin}${chunk}`)).body;
      absolute ||= js.includes(API);
      wss ||= js.includes(WSS);
    }
    record('Déploiement', `${origin} — URL API embarquées`, absolute && wss ? 'PASS' : 'FAIL',
      absolute && wss
        ? `la version en ligne utilise ${API} et ${WSS}`
        : 'la version en ligne utilise encore les chemins relatifs /api (build correctif non déployé)',
      { absoluteApi: absolute, wss });
  });
}

// ---------------------------------------------------------------- API, IAM, CORS

await check('API', 'GET /api/td (public)', async () => {
  const r = await http(`${API}/td`);
  record('API', 'GET /api/td (public)', r.status === 200 ? 'PASS' : 'FAIL',
    `HTTP ${r.status}, ${r.headers['content-type']}`, { status: r.status });
});

await check('API', 'GET /api/buildings sans token', async () => {
  const r = await http(`${API}/buildings`);
  record('API', 'GET /api/buildings sans token', r.status === 401 ? 'PASS' : 'FAIL',
    `HTTP ${r.status} (attendu 401)`, { status: r.status });
});

await check('API', 'route API inexistante', async () => {
  const r = await http(`${API}/route-inexistante-controle`);
  const html = r.body.includes('<app-root');
  record('API', 'route API inexistante', r.status === 404 && !html ? 'PASS' : 'FAIL',
    `HTTP ${r.status}, ${html ? 'index.html renvoyé (incorrect)' : "pas d'index.html"}`, { status: r.status });
});

await check('IAM', 'découverte OpenID', async () => {
  const r = await http(`${IAM_ISSUER}/.well-known/openid-configuration`);
  const d = JSON.parse(r.body);
  const ok = d.issuer === IAM_ISSUER && d.code_challenge_methods_supported?.includes('S256') &&
    d.id_token_signing_alg_values_supported?.includes('RS256') && !!d.revocation_endpoint;
  record('IAM', 'découverte OpenID', ok ? 'PASS' : 'FAIL',
    `issuer ${d.issuer === IAM_ISSUER ? 'conforme' : 'DIFFÉRENT'}, S256, RS256, revocation_endpoint ${d.revocation_endpoint ? 'présent' : 'absent'}`,
    { issuer: d.issuer, revocation_endpoint: d.revocation_endpoint });
});

for (const origin of [WWW, ADMIN]) {
  for (const [label, url, method, headers] of [
    ['API GET', `${API}/buildings`, 'GET', 'authorization'],
    ['IAM token POST', `${IAM_ISSUER}/token`, 'POST', 'content-type'],
    ['IAM revoke POST', `${IAM_ISSUER}/revoke`, 'POST', 'content-type']
  ]) {
    await check('CORS', `${label} depuis ${origin}`, async () => {
      const r = await http(url, {
        method: 'OPTIONS',
        headers: { Origin: origin, 'Access-Control-Request-Method': method, 'Access-Control-Request-Headers': headers }
      });
      const allow = r.headers['access-control-allow-origin'];
      const ok = r.status < 300 && allow === origin;
      record('CORS', `${label} depuis ${origin}`, ok ? 'PASS' : 'FAIL',
        `HTTP ${r.status}, Access-Control-Allow-Origin « ${allow ?? 'absent'} »`, { status: r.status, allow });
    });
  }
}

// ---------------------------------------------------------------- WebSocket

for (const [label, url] of [['sans token', WSS], ['token invalide', `${WSS}?token=invalide.invalide.invalide`]]) {
  await check('WebSocket', label, () => new Promise(resolve => {
    const ws = new WebSocket(url, { headers: { Origin: WWW } });
    let opened = false;
    let messages = 0;
    const timer = setTimeout(() => {
      record('WebSocket', label, 'FAIL', 'connexion toujours ouverte après 8 s sans authentification');
      ws.close();
      resolve();
    }, 8000);
    ws.onopen = () => { opened = true; };
    ws.onmessage = () => { messages++; };
    ws.onerror = () => {};
    ws.onclose = event => {
      clearTimeout(timer);
      const ok = opened && event.code === 1003 && messages === 0;
      record('WebSocket', label, ok ? 'PASS' : 'FAIL',
        `poignée de main WSS ${opened ? 'acceptée' : 'refusée'}, fermeture ${event.code} « ${event.reason} », ${messages} message(s)`,
        { opened, code: event.code, reason: event.reason, messages });
      resolve();
    };
  }));
}

// ---------------------------------------------------------------- HTTPS, HSTS, TLS, certificats

for (const host of [`www.${DOMAIN}`, `admin.${DOMAIN}`, DOMAIN, `api.${DOMAIN}`, `iam.${DOMAIN}`]) {
  await check('HSTS', host, async () => {
    const r = await http(`https://${host}/`, { method: 'HEAD' });
    const hsts = r.headers['strict-transport-security'] ?? '';
    const maxAge = Number(/max-age=(\d+)/.exec(hsts)?.[1] ?? 0);
    const ok = maxAge >= 31536000 && /includeSubDomains/i.test(hsts) && /preload/i.test(hsts);
    record('HSTS', host, ok ? 'PASS' : 'FAIL', `« ${hsts || 'absent'} »`, { hsts });
  });
}

for (const host of [`www.${DOMAIN}`, `admin.${DOMAIN}`, DOMAIN]) {
  await check('Redirection HTTP', host, async () => {
    const r = await http(`http://${host}/dashboard`, { method: 'HEAD' });
    const location = r.headers.location ?? '';
    const ok = [301, 302, 307, 308].includes(r.status) && location.startsWith(`https://${host}/`);
    record('Redirection HTTP', host, ok ? (r.status === 301 || r.status === 308 ? 'PASS' : 'WARN') : 'FAIL',
      `HTTP ${r.status} → ${location || 'aucune'}${r.status === 302 ? ' (301 recommandé)' : ''}`, { status: r.status, location });
  });
}

function tlsProbe(host, port, version) {
  return new Promise(resolve => {
    const socket = tls.connect({
      host, port, servername: host,
      minVersion: version, maxVersion: version,
      ciphers: 'DEFAULT:@SECLEVEL=0',
      rejectUnauthorized: false, // sondage de protocole uniquement ; la chaîne est vérifiée à part
      timeout: 10000
    }, () => {
      const result = { accepted: true, protocol: socket.getProtocol(), cipher: socket.getCipher()?.name };
      socket.end();
      resolve(result);
    });
    socket.on('error', error => resolve({ accepted: false, error: error.code || error.message }));
    socket.on('timeout', () => { socket.destroy(); resolve({ accepted: false, error: 'timeout' }); });
  });
}

for (const host of [`www.${DOMAIN}`, `admin.${DOMAIN}`]) {
  for (const [version, expected] of [['TLSv1.3', true], ['TLSv1.2', true], ['TLSv1.1', false], ['TLSv1', false]]) {
    await check('TLS', `${host} ${version}`, async () => {
      const r = await tlsProbe(host, 443, version);
      const ok = r.accepted === expected;
      record('TLS', `${host} ${version}`, ok ? 'PASS' : (r.error === 'ERR_SSL_NO_PROTOCOLS_AVAILABLE' ? 'INFO' : 'FAIL'),
        r.accepted ? `accepté (${r.protocol}, ${r.cipher})` : `refusé (${r.error})` +
          (r.error === 'ERR_SSL_NO_PROTOCOLS_AVAILABLE' ? ' — refus du client local, non concluant' : ''),
        r);
    });
  }

  await check('Certificat', host, () => new Promise(resolve => {
    const socket = tls.connect({ host, port: 443, servername: host, timeout: 10000 }, () => {
      const cert = socket.getPeerCertificate(true);
      const chain = [];
      for (let c = cert; c && !chain.includes(c.subject?.CN + c.serialNumber); c = c.issuerCertificate === c ? null : c.issuerCertificate) {
        chain.push(c.subject?.CN + c.serialNumber);
        if (chain.length > 6) break;
      }
      const notAfter = new Date(cert.valid_to);
      const days = Math.floor((notAfter - Date.now()) / 86400000);
      const san = cert.subjectaltname ?? '';
      const ok = socket.authorized && san.includes(`DNS:${host}`) && days > 14;
      record('Certificat', host, ok ? 'PASS' : 'FAIL',
        `chaîne ${socket.authorized ? 'de confiance' : `NON valide (${socket.authorizationError})`}, émetteur ${cert.issuer?.O} ${cert.issuer?.CN}, ` +
        `SAN « ${san} », expire le ${notAfter.toISOString().slice(0, 10)} (${days} j)`,
        { authorized: socket.authorized, issuer: cert.issuer, san, validTo: cert.valid_to, daysLeft: days });
      socket.end();
      resolve();
    });
    socket.on('error', error => { record('Certificat', host, 'FAIL', error.message); resolve(); });
  }));
}

await check('HSTS Preload', DOMAIN, async () => {
  const status = JSON.parse((await http(`https://hstspreload.org/api/v2/status?domain=${DOMAIN}`)).body);
  const preloadable = JSON.parse((await http(`https://hstspreload.org/api/v2/preloadable?domain=${DOMAIN}`)).body);
  const eligible = (preloadable.errors ?? []).length === 0;
  record('HSTS Preload', DOMAIN, status.status === 'preloaded' ? 'PASS' : 'INFO',
    `statut liste : « ${status.status} » ; éligible : ${eligible ? 'oui' : 'non'} ` +
    `(${(preloadable.errors ?? []).length} erreur(s), ${(preloadable.warnings ?? []).length} avertissement(s))`,
    { status, preloadable });
});

// ---------------------------------------------------------------- MQTT (TLS seulement, aucun CONNECT)

await check('MQTT', `mqtt.${DOMAIN}:8883`, () => new Promise(resolve => {
  const socket = tls.connect({ host: `mqtt.${DOMAIN}`, port: 8883, servername: `mqtt.${DOMAIN}`, rejectUnauthorized: false, timeout: 10000 }, () => {
    const cert = socket.getPeerCertificate();
    record('MQTT', `mqtt.${DOMAIN}:8883`, 'PASS',
      `négociation ${socket.getProtocol()} réussie (certificat ${cert.subject?.CN ?? '?'} émis par ${cert.issuer?.CN ?? '?'}) — aucun message MQTT envoyé`,
      { protocol: socket.getProtocol(), subject: cert.subject?.CN, issuer: cert.issuer?.CN });
    socket.end();
    resolve();
  });
  socket.on('error', error => { record('MQTT', `mqtt.${DOMAIN}:8883`, 'FAIL', error.code || error.message); resolve(); });
  socket.on('timeout', () => { socket.destroy(); record('MQTT', `mqtt.${DOMAIN}:8883`, 'FAIL', 'timeout'); resolve(); });
}));

// ---------------------------------------------------------------- rapport

const finishedAt = new Date();
const counts = results.reduce((acc, r) => ({ ...acc, [r.status]: (acc[r.status] ?? 0) + 1 }), {});
const outDir = process.argv[2] ?? '.';
fs.mkdirSync(outDir, { recursive: true });
const stamp = startedAt.toISOString().replace(/[:.]/g, '-');
const base = path.join(outDir, `production-check-${stamp}`);

fs.writeFileSync(`${base}.json`, JSON.stringify({ startedAt, finishedAt, counts, results }, null, 2));
fs.writeFileSync(`${base}.md`, [
  `# Vérification publique de production — ${startedAt.toISOString()}`,
  '',
  'Généré par `frontends/tools/check-production.mjs` (lecture seule, sans compte).',
  '',
  `Résultat : ${Object.entries(counts).map(([k, v]) => `${k} ${v}`).join(' · ')}`,
  '',
  '| Groupe | Contrôle | Statut | Détail |',
  '|---|---|---|---|',
  ...results.map(r => `| ${r.group} | ${r.name} | ${r.status} | ${String(r.detail).replace(/\|/g, '\\|')} |`),
  ''
].join('\n'));

console.log(`\nRésultat : ${JSON.stringify(counts)}\nRapport : ${base}.md`);
process.exitCode = counts.FAIL ? 1 : 0;
