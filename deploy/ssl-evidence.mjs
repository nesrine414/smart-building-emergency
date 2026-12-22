// Dossier de preuves SSL/TLS (www et admin) : vérifications EN DIRECT, horodatées, puis dossier HTML + PDF.
//   1. Connexion TLS directe (Node) : protocole négocié, suite, chaîne et validité du certificat, refus de TLS 1.0/1.1 ;
//   2. En-têtes HTTPS : Strict-Transport-Security (max-age, includeSubDomains, preload) ;
//   3. Qualys SSL Labs (API v3) : note, protocoles, suites (dont WEAK/INSECURE), HSTS, listes de préchargement ;
//   4. hstspreload.org : statut d'inscription et éligibilité du domaine (aucune soumission n'est faite).
// Aucun résultat n'est inventé : une vérification impossible est notée comme telle. Les rapports SSL Labs plus anciens
// passés en argument (--historique dossier) sont présentés dans une section HISTORIQUE distincte, avec leur date.
//
// Usage : node deploy/ssl-evidence.mjs [--sortie docs/evidence-ssl] [--nouveau-scan] [--historique docs/ssl-labs-2026-12-06]
//   --nouveau-scan : demande à SSL Labs une nouvelle analyse (sinon résultat en cache s'il existe, ou analyse lancée).
//   PLAYWRIGHT_CORE (chemin de playwright-core) pour produire le PDF avec Microsoft Edge.
import tls from 'node:tls';
import { mkdirSync, readdirSync, readFileSync, writeFileSync, existsSync } from 'node:fs';
import { join, resolve } from 'node:path';
import { pathToFileURL } from 'node:url';

const args = process.argv.slice(2);
const opt = (name, def) => { const i = args.indexOf(name); return i >= 0 ? args[i + 1] : def; };
const OUT = resolve(opt('--sortie', 'docs/evidence-ssl'));
const HIST = opt('--historique', null);
const NEW_SCAN = args.includes('--nouveau-scan');
// www et admin : feuille de route v2 ; api et iam : plan de l'étape 6 (A+ exigé sur www et api).
const HOSTS = ['www.sbe-team.me', 'admin.sbe-team.me', 'api.sbe-team.me', 'iam.sbe-team.me'];
const APEX = 'sbe-team.me';
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const now = () => new Date().toISOString();
mkdirSync(OUT, { recursive: true });

function tlsProbe(host, options = {}) {
  return new Promise((done) => {
    const t0 = Date.now();
    const socket = tls.connect({ host, port: 443, servername: host, timeout: 15000, ...options }, () => {
      const cert = socket.getPeerCertificate(true);
      const chain = [];
      for (let c = cert, i = 0; c && i < 6; c = c.issuerCertificate === c ? null : c.issuerCertificate, i++) {
        chain.push({ sujet: c.subject?.CN, emetteur: c.issuer?.CN || c.issuer?.O, finValidite: c.valid_to });
      }
      done({ ok: true, at: now(), ms: Date.now() - t0, protocole: socket.getProtocol(), suite: socket.getCipher()?.name,
        autorise: socket.authorized, erreurValidation: socket.authorizationError || null,
        sanDns: cert.subjectaltname, finValidite: cert.valid_to,
        joursRestants: Math.floor((new Date(cert.valid_to) - Date.now()) / 86400000), chaine: chain });
      socket.end();
    });
    socket.on('timeout', () => { socket.destroy(); done({ ok: false, at: now(), erreur: 'délai dépassé (15 s)' }); });
    socket.on('error', (e) => done({ ok: false, at: now(), erreur: e.code || e.message }));
  });
}

async function headers(host) {
  try {
    const r = await fetch(`https://${host}/`, { method: 'GET', redirect: 'manual', signal: AbortSignal.timeout(15000) });
    return { ok: true, at: now(), statut: r.status, hsts: r.headers.get('strict-transport-security') };
  } catch (e) {
    return { ok: false, at: now(), erreur: e.cause?.code || e.name };
  }
}

async function ssllabs(host) {
  const base = 'https://api.ssllabs.com/api/v3/analyze';
  let url = `${base}?host=${host}&all=done&${NEW_SCAN ? 'startNew=on' : 'fromCache=on'}`;
  const t0 = Date.now();
  for (let i = 0; i < 90; i++) {
    const r = await fetch(url, { signal: AbortSignal.timeout(60000) }).catch((e) => ({ ok: false, status: e.name }));
    if (!r.ok) { if (Date.now() - t0 > 20 * 60000) return { ok: false, at: now(), erreur: `HTTP ${r.status}` }; await sleep(20000); continue; }
    const j = await r.json();
    url = `${base}?host=${host}&all=done`;
    if (j.status === 'READY' || j.status === 'ERROR') return { ok: j.status === 'READY', at: now(), brut: j };
    if (Date.now() - t0 > 20 * 60000) return { ok: false, at: now(), erreur: `analyse non terminée (${j.status})`, brut: j };
    await sleep(20000);
  }
  return { ok: false, at: now(), erreur: 'analyse non terminée' };
}

function summarizeLabs(j) {
  const e = j?.endpoints?.[0];
  // Sans note (« Unable to connect to the server »…), SSL Labs n'a rien mesuré : aucune valeur n'est déduite.
  if (!e || !e.grade) return null;
  const d = e.details || {};
  const suites = (d.suites || []).flatMap((s) => (s.list || []).map((x) => ({ ...x, protocole: s.protocol })));
  return {
    dateTest: new Date(j.testTime || j.startTime).toISOString(), ip: e.ipAddress, note: e.grade || e.statusMessage,
    noteSansConfiance: e.gradeTrustIgnored, avertissements: e.hasWarnings,
    protocoles: (d.protocols || []).map((p) => `${p.name} ${p.version}`),
    suites: suites.map((s) => s.name), suitesFaibles: suites.filter((s) => s.q === 1).map((s) => s.name),
    suitesNonSures: suites.filter((s) => s.q === 0).map((s) => s.name),
    hsts: d.hstsPolicy ? { statut: d.hstsPolicy.status, entete: d.hstsPolicy.header } : null,
    prechargement: (d.hstsPreloads || []).map((p) => `${p.source} : ${p.status}`)
  };
}

async function hstspreload() {
  const get = async (path) => {
    for (let i = 0; i < 3; i++) {
      const r = await fetch(`https://hstspreload.org/api/v2/${path}?domain=${APEX}`, { signal: AbortSignal.timeout(60000) })
        .catch((e) => ({ ok: false, status: e.name }));
      if (r.ok) return { ok: true, at: now(), corps: await r.json() };
      await sleep(30000);
    }
    return { ok: false, at: now(), erreur: 'hstspreload.org indisponible (3 essais)' };
  };
  return { statut: await get('status'), eligibilite: await get('preloadable') };
}

console.log(`Vérifications en direct (${now()})…`);
const live = {};
for (const host of HOSTS) {
  live[host] = {
    tls: await tlsProbe(host),
    tls12max: await tlsProbe(host, { maxVersion: 'TLSv1.2' }),
    tls11refuse: await tlsProbe(host, { minVersion: 'TLSv1', maxVersion: 'TLSv1.1' }),
    entetes: await headers(host)
  };
  console.log(`  ${host} : TLS ${live[host].tls.ok ? live[host].tls.protocole : 'ÉCHEC ' + live[host].tls.erreur}`);
}
live[APEX] = { tls: await tlsProbe(APEX), entetes: await headers(APEX) };
console.log('SSL Labs (peut prendre plusieurs minutes)…');
const labs = {};
for (const host of HOSTS) {
  labs[host] = await ssllabs(host);
  console.log(`  ${host} : ${labs[host].ok ? summarizeLabs(labs[host].brut)?.note : 'ÉCHEC ' + (labs[host].erreur || labs[host].brut?.statusMessage)}`);
}
const preload = await hstspreload();
console.log(`hstspreload.org : ${preload.statut.ok ? JSON.stringify(preload.statut.corps) : preload.statut.erreur}`);

const historique = [];
if (HIST && existsSync(HIST)) {
  for (const f of readdirSync(HIST).filter((x) => x.endsWith('.json'))) {
    const s = summarizeLabs(JSON.parse(readFileSync(join(HIST, f), 'utf8')));
    if (s) historique.push({ fichier: join(HIST, f), hote: f.replace(/\.json$/, ''), ...s });
  }
}

const generated = now();
const data = { genereLe: generated, live, sslLabs: Object.fromEntries(HOSTS.map((h) => [h, { at: labs[h].at, ok: labs[h].ok,
  erreur: labs[h].erreur || (labs[h].ok ? null : labs[h].brut?.statusMessage), resume: summarizeLabs(labs[h].brut) }])),
  hstspreload: preload, historique };
writeFileSync(join(OUT, 'ssl-evidence.json'), JSON.stringify(data, null, 2));
for (const h of HOSTS) if (labs[h].brut) writeFileSync(join(OUT, `ssllabs-${h}-${generated.slice(0, 10)}.json`), JSON.stringify(labs[h].brut, null, 2));

// ---------- Conclusion (strictement à partir des données ci-dessus) ----------
const esc = (s) => String(s ?? '').replace(/[&<>]/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;' }[c]));
const verdict = (ok, txt) => `<span class="${ok === true ? 'ok' : ok === false ? 'ko' : 'na'}">${esc(txt)}</span>`;
// Un refus de TLS 1.0/1.1 n'est établi que si le serveur répond (TLS normal réussi) et rejette la négociation ;
// un délai dépassé ou un serveur injoignable ne prouve rien.
const refusalProven = (l) => l.tls.ok && l.tls11refuse.ok === false && !/délai|ETIMEDOUT|ECONNREFUSED|ENOTFOUND|ECONNRESET/.test(l.tls11refuse.erreur);
const rows = HOSTS.map((h) => {
  const l = live[h], s = data.sslLabs[h].resume;
  const hsts = l.entetes.hsts || '';
  return { h, tls13: l.tls.ok ? l.tls.protocole === 'TLSv1.3' : null, tls11: refusalProven(l),
    note: s?.note ?? null, faibles: s ? s.suitesFaibles.length + s.suitesNonSures.length : null,
    hsts: l.entetes.ok ? /max-age=(\d+)/.test(hsts) && Number(hsts.match(/max-age=(\d+)/)[1]) >= 31536000
      && /includeSubDomains/i.test(hsts) && /preload/i.test(hsts) : null, hstsTxt: hsts };
});
const listed = preload.statut.ok ? preload.statut.corps?.status : null;
const html = `<!DOCTYPE html><html lang="fr"><head><meta charset="utf-8"><title>Dossier de preuves SSL — sbe-team.me</title>
<style>body{font-family:Segoe UI,Arial,sans-serif;margin:32px;color:#0f172a;font-size:12.5px}h1{font-size:22px;margin:0}
h2{font-size:16px;border-bottom:2px solid #1e3a8a;padding-bottom:4px;margin-top:26px}table{border-collapse:collapse;width:100%;margin:8px 0}
td,th{border:1px solid #cbd5e1;padding:5px 7px;text-align:left;vertical-align:top}th{background:#eef2ff}.ok{color:#166534;font-weight:700}
.ko{color:#b91c1c;font-weight:700}.na{color:#92400e;font-weight:700}.box{padding:10px 12px;border-radius:8px;background:#f8fafc;border:1px solid #e2e8f0}
.hist{background:#fff7ed;border-color:#fdba74}code{font-size:11.5px}</style></head><body>
<h1>Dossier de preuves SSL/TLS — www, admin, api et iam.sbe-team.me</h1>
<p>Généré le <b>${esc(generated)}</b> (UTC) par <code>deploy/ssl-evidence.mjs</code>. Chaque résultat porte l'heure de sa vérification.
Aucune valeur n'est saisie à la main.</p>
<h2>1. Synthèse des vérifications du ${esc(generated.slice(0, 10))}</h2>
<table><tr><th>Exigence (feuille de route)</th>${HOSTS.map((h) => `<th>${h}</th>`).join('')}</tr>
<tr><td>Note SSL Labs A+</td>${rows.map((r) => `<td>${r.note ? verdict(r.note === 'A+', r.note) : verdict(null, 'non vérifiable : ' + (data.sslLabs[r.h].erreur || 'pas de résultat'))}</td>`).join('')}</tr>
<tr><td>TLS 1.3 négocié</td>${rows.map((r) => `<td>${r.tls13 === null ? verdict(null, 'serveur injoignable : ' + live[r.h].tls.erreur) : verdict(r.tls13, live[r.h].tls.protocole + ' / ' + live[r.h].tls.suite)}</td>`).join('')}</tr>
<tr><td>TLS 1.0/1.1 refusés</td>${rows.map((r) => `<td>${live[r.h].tls.ok ? verdict(r.tls11, r.tls11 ? 'refusés' : 'ACCEPTÉS') : verdict(null, 'non vérifiable')}</td>`).join('')}</tr>
<tr><td>Zéro suite WEAK / INSECURE (SSL Labs)</td>${rows.map((r) => `<td>${r.faibles === null ? verdict(null, 'non vérifiable') : verdict(r.faibles === 0, r.faibles + ' suite(s)')}</td>`).join('')}</tr>
<tr><td>HSTS ≥ 1 an, includeSubDomains, preload</td>${rows.map((r) => `<td>${r.hsts === null ? verdict(null, 'non vérifiable : ' + (live[r.h].entetes.erreur || '')) : verdict(r.hsts, r.hstsTxt || 'en-tête absent')}</td>`).join('')}</tr>
<tr><td>Domaine ${APEX} inscrit dans la liste HSTS Preload (hstspreload.org)</td><td colspan="${HOSTS.length}">${listed ? verdict(listed === 'preloaded', listed) : verdict(null, 'non vérifiable : ' + (preload.statut.erreur || ''))}
${preload.statut.ok ? '' : ''}</td></tr></table>
<h2>2. Détail des connexions TLS directes</h2>
${[...HOSTS, APEX].map((h) => { const t = live[h].tls; return `<div class="box"><b>${h}</b> — ${esc(t.at)} :
${t.ok ? `${esc(t.protocole)}, ${esc(t.suite)}, certificat ${t.autorise ? 'valide' : 'NON VALIDE (' + esc(t.erreurValidation) + ')'}, expire le ${esc(t.finValidite)} (${t.joursRestants} j)<br>
Chaîne : ${t.chaine.map((c) => esc(c.sujet) + ' ← ' + esc(c.emetteur)).join(' ; ')}<br>SAN : ${esc(t.sanDns)}` : `<span class="ko">échec : ${esc(t.erreur)}</span>`}
${live[h].tls12max ? `<br>Client limité à TLS 1.2 : ${live[h].tls12max.ok ? esc(live[h].tls12max.protocole + ' ' + live[h].tls12max.suite) : esc(live[h].tls12max.erreur)}` : ''}
${live[h].tls11refuse ? `<br>Client TLS 1.0/1.1 : ${live[h].tls11refuse.ok ? '<span class="ko">accepté</span>' : refusalProven(live[h]) ? 'refusé par le serveur (' + esc(live[h].tls11refuse.erreur) + ')' : 'non vérifiable (' + esc(live[h].tls11refuse.erreur) + ')'}` : ''}
<br>En-tête HSTS (${esc(live[h].entetes.at)}) : ${live[h].entetes.ok ? esc(live[h].entetes.hsts || 'absent') + ' (HTTP ' + live[h].entetes.statut + ')' : esc(live[h].entetes.erreur)}</div>`; }).join('<br>')}
<h2>3. Qualys SSL Labs</h2>
${HOSTS.map((h) => { const s = data.sslLabs[h]; const r = s.resume; return `<div class="box"><b>${h}</b> — interrogé le ${esc(s.at)} :
${r ? `note <b>${esc(r.note)}</b> (test du ${esc(r.dateTest)}, IP ${esc(r.ip)}) ; protocoles ${esc(r.protocoles.join(', '))} ;
${r.suites.length} suites, WEAK : ${r.suitesFaibles.length}, INSECURE : ${r.suitesNonSures.length} ; HSTS ${esc(r.hsts?.statut)} « ${esc(r.hsts?.entete)} » ;
préchargement : ${esc(r.prechargement.join(', '))}` : `<span class="na">aucun résultat : ${esc(s.erreur)}</span>`}</div>`; }).join('<br>')}
<h2>4. hstspreload.org</h2>
<div class="box">Statut (${esc(preload.statut.at)}) : ${preload.statut.ok ? esc(JSON.stringify(preload.statut.corps)) : esc(preload.statut.erreur)}<br>
Éligibilité (${esc(preload.eligibilite.at)}) : ${preload.eligibilite.ok ? esc(JSON.stringify(preload.eligibilite.corps)) : esc(preload.eligibilite.erreur)}</div>
<p>L'en-tête <code>preload</code> seul n'inscrit pas le domaine : l'inscription se fait par soumission sur hstspreload.org et s'applique
à <b>${APEX} et à tous ses sous-domaines</b> (www, admin, api, iam, mqtt…), qui doivent tous rester en HTTPS valide ; le retrait de la liste prend
plusieurs mois. Aucune soumission n'est faite par ce script.</p>
${historique.length ? `<h2>5. HISTORIQUE (antérieur à cette génération — non utilisé dans la synthèse)</h2>
<table><tr><th>Hôte</th><th>Date du test SSL Labs</th><th>Note</th><th>Protocoles</th><th>WEAK / INSECURE</th><th>HSTS</th><th>Préchargement</th></tr>
${historique.map((x) => `<tr class="hist"><td>${esc(x.hote)}</td><td>${esc(x.dateTest)}</td><td>${esc(x.note)}</td><td>${esc(x.protocoles.join(', '))}</td>
<td>${x.suitesFaibles.length} / ${x.suitesNonSures.length}</td><td>${esc(x.hsts?.entete)}</td><td>${esc(x.prechargement.join(', '))}</td></tr>`).join('')}</table>
<p>Source : ${historique.map((x) => `<code>${esc(x.fichier)}</code>`).join(', ')}.</p>` : ''}
<h2>${historique.length ? 6 : 5}. Conclusion technique</h2>
<div class="box">${rows.every((r) => r.note === 'A+' && r.tls13 && r.faibles === 0 && r.hsts)
    ? `Le ${esc(generated.slice(0, 10))}, www et admin obtiennent A+ chez SSL Labs, négocient TLS 1.3, n'offrent aucune suite WEAK/INSECURE et envoient
       un en-tête HSTS conforme au préchargement. Inscription dans la liste HSTS Preload : ${esc(listed ?? 'non vérifiée')}.`
    : `Les exigences ne peuvent pas toutes être prouvées le ${esc(generated.slice(0, 10))} : voir les cases orange/rouges de la synthèse.
       Les résultats historiques (section 5) ne remplacent pas une vérification du jour.`}</div>
</body></html>`;
writeFileSync(join(OUT, 'dossier-ssl.html'), html);
try {
  const pw = process.env.PLAYWRIGHT_CORE ? pathToFileURL(process.env.PLAYWRIGHT_CORE).href : 'playwright-core';
  const { chromium } = await import(pw);
  const browser = await chromium.launch({ channel: 'msedge', headless: true });
  const page = await browser.newPage();
  await page.goto(pathToFileURL(join(OUT, 'dossier-ssl.html')).href);
  await page.pdf({ path: join(OUT, 'dossier-ssl.pdf'), format: 'A4', printBackground: true,
    margin: { top: '12mm', bottom: '12mm', left: '10mm', right: '10mm' } });
  await browser.close();
  console.log(`PDF : ${join(OUT, 'dossier-ssl.pdf')}`);
} catch (e) {
  console.log(`PDF non produit (${e.message}) : ouvrir dossier-ssl.html et l'imprimer en PDF.`);
}
console.log(`Dossier : ${OUT}`);
