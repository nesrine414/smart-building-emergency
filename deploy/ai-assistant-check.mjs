// Contrôle de l'assistant IA (POST /api/ai/ask et /api/ai/explain-incident) contre un backend réel,
// local ou production. Lecture seule côté données : ne crée aucun incident et n'envoie aucune commande.
// Chaque question est envoyée telle quelle au backend ; le script relève le statut HTTP, la durée, le modèle
// (« java-verified-* » = valeurs MongoDB mises en forme par Java, sinon le LLM Ollama) et les outils appelés.
//
// Variables d'environnement (mots de passe jamais affichés ni écrits) :
//   SBE_AI_API   (défaut https://api.sbe-team.me/api)        SBE_AI_IAM (défaut https://iam.sbe-team.me/iam/api)
//   SBE_AI_USER / SBE_AI_PASSWORD : compte (ADMIN conseillé : il voit tous les incidents)
//   SBE_AI_TIMEOUT_MS (défaut 190000, délai des PWA)
// Usage : node deploy/ai-assistant-check.mjs [dossier_de_preuves]
import { mkdirSync, writeFileSync } from 'node:fs';
import { resolve } from 'node:path';

const API = process.env.SBE_AI_API || 'https://api.sbe-team.me/api';
const IAM = process.env.SBE_AI_IAM || 'https://iam.sbe-team.me/iam/api';
const TIMEOUT = Number(process.env.SBE_AI_TIMEOUT_MS || 190000);
const OUT = resolve(process.argv[2] || 'docs/rihem-finalization/evidence/ai');
const need = (n) => { if (!process.env[n]) { console.error(`variable ${n} absente`); process.exit(2); } return process.env[n]; };
const user = need('SBE_AI_USER');
const password = need('SBE_AI_PASSWORD');
mkdirSync(OUT, { recursive: true });

const results = [];
const record = (r) => { results.push(r); console.log(`[${r.ok ? 'PASS' : 'FAIL'}] ${r.step} : HTTP ${r.status} en ${r.ms} ms${r.model ? ` · ${r.model}` : ''}${r.tools?.length ? ` · outils ${r.tools.join(',')}` : ''}${r.detail ? ` · ${r.detail}` : ''}`); };

async function call(path, body, token, timeout = TIMEOUT) {
  const t0 = Date.now();
  try {
    const res = await fetch(`${API}${path}`, {
      method: body === undefined ? 'GET' : 'POST',
      headers: { 'Content-Type': 'application/json', ...(token ? { Authorization: `Bearer ${token}` } : {}) },
      body: body === undefined ? undefined : JSON.stringify(body),
      signal: AbortSignal.timeout(timeout)
    });
    const text = await res.text();
    let json = null;
    try { json = JSON.parse(text); } catch { /* corps non JSON */ }
    return { status: res.status, ms: Date.now() - t0, json };
  } catch (e) {
    return { status: e.name === 'TimeoutError' ? 'TIMEOUT' : 'RESEAU', ms: Date.now() - t0, json: null, error: e.name };
  }
}

const login = await fetch(`${IAM}/auth/login`, {
  method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ username: user, password })
});
const token = login.ok ? (await login.json()).token : null;
if (!token) { console.error(`Connexion refusée (HTTP ${login.status})`); process.exit(1); }
console.log(`Connecté (${user}) sur ${IAM}`);

// Contrôles d'erreur (rapides, sans LLM).
const anon = await call('/ai/ask', { question: 'test' }, null, 15000);
record({ step: 'Sans jeton : /ai/ask refusé', ok: anon.status === 401, status: anon.status, ms: anon.ms });
const missing = await call('/ai/ask', {}, token, 15000);
record({ step: 'Question manquante : 400', ok: missing.status === 400, status: missing.status, ms: missing.ms, detail: missing.json?.error });
const unknown = await call('/ai/explain-incident', { incidentId: 'incident-inexistant-e2e' }, token, 15000);
record({ step: 'Incident inexistant : 404', ok: unknown.status === 404, status: unknown.status, ms: unknown.ms, detail: unknown.json?.error });

// Incident réel le plus récent (aucun n'est créé par ce script).
const incidents = await call('/incidents', undefined, token, 15000);
const incident = Array.isArray(incidents.json)
  ? [...incidents.json].sort((a, b) => (b.detectedAt ?? b.timestamp ?? 0) - (a.detectedAt ?? a.timestamp ?? 0))[0] : null;

const questions = [
  ...(incident ? [{ step: `« Pourquoi cet incident ? » (${incident.type}, salle ${incident.roomId}, ${incident.status})`,
    path: '/ai/explain-incident', body: { incidentId: incident.id } }] : []),
  { step: '« Quel est l’état de l’étage 2 ? »', path: '/ai/ask', body: { question: 'Quel est l’état de l’étage 2 ?' } },
  { step: '« What are the latest temperature, gas and smoke readings for room 101? »', path: '/ai/ask',
    body: { question: 'What are the latest temperature, gas and smoke readings for room 101?' } },
  { step: '« Quel est le score de risque de la salle 201 ? »', path: '/ai/ask',
    body: { question: 'Quel est le score de risque de la salle 201 ?' } },
  { step: '« Quels capteurs présentent un niveau de risque élevé ? »', path: '/ai/ask',
    body: { question: 'Quels capteurs présentent un niveau de risque élevé ?' } }
];
if (!incident) console.log('[NOT TESTED] « Pourquoi cet incident ? » : aucun incident visible pour ce compte');

for (const q of questions) {
  const r = await call(q.path, q.body, token);
  const answer = typeof r.json?.answer === 'string' ? r.json.answer.trim() : '';
  record({
    step: q.step, ok: r.status === 200 && answer.length > 0, status: r.status, ms: r.ms,
    model: r.json?.model, tools: r.json?.toolsUsed ?? [], latencyMs: r.json?.latencyMs,
    detail: r.status === 200 ? (answer ? `réponse ${answer.length} car.` : 'RÉPONSE VIDE') : (r.json?.error ?? r.error ?? ''),
    answer: answer.slice(0, 1200)
  });
}

writeFileSync(`${OUT}/ai-resultats.json`, JSON.stringify({ date: new Date().toISOString(), api: API, user, timeoutMs: TIMEOUT, results }, null, 2));
const failed = results.filter((r) => !r.ok).length;
console.log(`\n${results.length - failed} PASS / ${failed} FAIL — détail : ${OUT}/ai-resultats.json`);
process.exit(failed ? 1 : 0);
