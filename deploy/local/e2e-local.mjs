// Test de bout en bout LOCAL : simulateur / équipement -> HiveMQ local (TLS) -> WildFly local (api.war)
// -> MongoDB local -> REST et WebSocket. Aucune donnée fictive côté frontend : on lit ce que le backend a reçu.
//
// Prérequis : docker compose (docker-compose.yml + docker-compose.secure.yml) démarré, WildFly local démarré
// par deploy/local/start-wildfly-local.ps1, Python « py » avec paho-mqtt.
// Identifiants des comptes LOCAUX lus dans l'environnement (jamais affichés) :
//   SBE_E2E_OCCUPANT_USER / SBE_E2E_OCCUPANT_PASSWORD, SBE_E2E_ADMIN_USER / SBE_E2E_ADMIN_PASSWORD
// Usage : node deploy/local/e2e-local.mjs [dossier_de_preuves]
import { execFileSync, spawn } from 'node:child_process';
import { mkdirSync, writeFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..', '..');
const OUT = process.argv[2] ? resolve(process.argv[2]) : join(ROOT, 'docs', 'evidence-local-e2e');
mkdirSync(OUT, { recursive: true });
const API = 'http://localhost:8081/api';
const IAM = 'http://localhost:8081/iam/api';
const results = [];
const check = (step, ok, detail) => {
  results.push({ step, ok, detail });
  console.log(`[${ok ? 'PASS' : 'FAIL'}] ${step} : ${detail}`);
};
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

async function login(user, password) {
  const r = await fetch(`${IAM}/auth/login`, {
    method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ username: user, password }),
  });
  if (!r.ok) throw new Error(`connexion ${user} : HTTP ${r.status}`);
  const j = await r.json();
  return { token: j.token, role: j.role };
}
const get = async (path, token) => {
  const r = await fetch(`${API}${path}`, { headers: token ? { Authorization: `Bearer ${token}` } : {} });
  return { status: r.status, body: r.headers.get('content-type')?.includes('json') ? await r.json() : await r.text() };
};
// Même base que le backend : MONGODB_URI (défaut mongodb://127.0.0.1:27017, comme start-wildfly-local.ps1).
// Attention : sur ce poste, 127.0.0.1:27017 est le service Windows MongoDB, pas le conteneur Docker.
const MONGO_URI = process.env.MONGODB_URI || 'mongodb://127.0.0.1:27017';
const mongo = (js) => execFileSync('mongosh', ['--quiet', `${MONGO_URI.replace(/\/$/, '')}/smartbuilding`,
  '--eval', js], { encoding: 'utf8' }).trim();
const env = (name) => {
  if (!process.env[name]) throw new Error(`variable ${name} absente`);
  return process.env[name];
};

const occupant = await login(env('SBE_E2E_OCCUPANT_USER'), env('SBE_E2E_OCCUPANT_PASSWORD'));
const admin = await login(env('SBE_E2E_ADMIN_USER'), env('SBE_E2E_ADMIN_PASSWORD'));
check('IAM local', occupant.role === 'OCCUPANT' && admin.role === 'ADMIN',
  `rôles obtenus : ${occupant.role}, ${admin.role}`);

// ---------- WebSocket (client authentifié OCCUPANT) ----------
const events = [];
const ws = new WebSocket(`ws://localhost:8081/api/ws/events?token=${encodeURIComponent(occupant.token)}`);
await new Promise((ok, ko) => { ws.onopen = ok; ws.onerror = () => ko(new Error('WebSocket : échec')); });
ws.onmessage = (m) => { try { events.push({ at: Date.now(), msg: JSON.parse(m.data) }); } catch { /* ignoré */ } };
check('WebSocket connecté (jeton OCCUPANT)', ws.readyState === 1, 'ws://localhost:8081/api/ws/events');

// ---------- Test B/C/D/E : 3 mesures connues ----------
const base = Date.now();
const published = execFileSync('py', [join(ROOT, 'deploy', 'local', 'publish_fixtures.py'), String(base)],
  { encoding: 'utf8' }).trim().split('\n').map((l) => JSON.parse(l));
check('Publication MQTT (sbe-device, TLS 8883)', published.length === 3,
  published.map((p) => `${p.topic} = ${p.value}`).join(' ; '));
await sleep(3000);

const key = (r) => `${r.sensorId}|${r.value}|${r.timestamp}`;
const wanted = new Set(published.map(key));
const wsReadings = events.filter((e) => e.msg.kind === 'reading').map((e) => e.msg.data);
const wsHits = wsReadings.filter((r) => wanted.has(key(r)));
check('WebSocket : événements « reading » reçus', wsHits.length === 3,
  wsHits.map((r) => `${r.buildingId}/${r.roomId} ${r.sensorId}=${r.value}`).join(' ; ') || 'aucun');

const stored = JSON.parse(mongo(`JSON.stringify(db.readings.find({timestamp:{$gte:${base},$lte:${base + 2}}},`
  + `{_id:0,buildingId:1,roomId:1,sensorId:1,type:1,value:1,unit:1,timestamp:1}).toArray()`
  + `.map(d=>({...d,timestamp:Number(d.timestamp)})))`));
const storedHits = stored.filter((r) => wanted.has(key(r)));
check(`MongoDB (${MONGO_URI}) : mesures enregistrées (bâtiment, salle, type, unité)`, storedHits.length === 3,
  storedHits.map((r) => `${r.buildingId}/${r.roomId} ${r.type} ${r.value} ${r.unit}`).join(' ; '));

const latest = await get('/readings/latest?maxAgeHours=1', occupant.token);
const latestHits = (latest.body || []).filter((r) => wanted.has(key(r)));
check('REST GET /api/readings/latest (OCCUPANT)', latest.status === 200 && latestHits.length === 3,
  `HTTP ${latest.status}, ${latestHits.length}/3 mesures connues, ${(latest.body || []).length} capteurs`);
const history = await get('/readings?limit=200', admin.token);
check('REST GET /api/readings?limit=200 (ADMIN, historique)', history.status === 200
  && history.body.some((r) => wanted.has(key(r))), `HTTP ${history.status}, ${history.body.length} mesures`);
const rooms = await get('/buildings/building-1/rooms', admin.token);
const roomIds = (rooms.body || []).map((r) => r.id).sort();
check('REST GET /api/buildings/building-1/rooms', ['101', '201', '301'].every((r) => roomIds.includes(r)),
  roomIds.join(', '));

// ---------- Périmètre de bâtiments (serveur réel) ----------
const occRooms2 = await get('/buildings/building-2/rooms', occupant.token);
const adminRooms2 = await get('/buildings/building-2/rooms', admin.token);
check('Périmètre : OCCUPANT (building-1) sur un autre bâtiment -> 404, ADMIN -> 200',
  occRooms2.status === 404 && adminRooms2.status === 200, `OCCUPANT ${occRooms2.status}, ADMIN ${adminRooms2.status}`);
const occBuildings = await get('/buildings', occupant.token);
check('Périmètre : liste des bâtiments OCCUPANT limitée à building-1',
  occBuildings.status === 200 && occBuildings.body.every((b) => b.id === 'building-1'),
  (occBuildings.body || []).map((b) => b.id).join(', '));
const occLatest = await get('/readings/latest?maxAgeHours=168', occupant.token);
check('Périmètre : /readings/latest OCCUPANT sans mesure d’un autre bâtiment',
  occLatest.status === 200 && occLatest.body.every((r) => r.buildingId === 'building-1'), `${occLatest.body.length} mesures, toutes building-1`);

// ---------- Test H : sécurité ----------
const noToken = await get('/readings/latest');
check('Sans jeton : /api/readings/latest refusé', noToken.status === 401, `HTTP ${noToken.status}`);
const forbidden = await fetch(`${API}/incidents/inexistant`, {
  method: 'PATCH', headers: { Authorization: `Bearer ${occupant.token}`, 'Content-Type': 'application/json' },
  body: JSON.stringify({ status: 'RESOLVED' }) });
check('OCCUPANT : action ADMIN (PATCH /api/incidents/{id}) refusée', forbidden.status === 403, `HTTP ${forbidden.status}`);
const forbiddenCmd = await fetch(`${API}/rooms/101/actuators`, {
  method: 'POST', headers: { Authorization: `Bearer ${occupant.token}`, 'Content-Type': 'application/json' },
  body: JSON.stringify({ actuator: 'SIREN', action: 'OFF' }) });
check('OCCUPANT : commande d’actionneur (ADMIN) refusée', forbiddenCmd.status === 403, `HTTP ${forbiddenCmd.status}`);

// ---------- Test G : scénario incendie (simulateur du dépôt, inchangé) ----------
// Reproductibilité : un incident FIRE 101 resté ouvert (essai précédent) est résolu par l'API ADMIN,
// comme le ferait un administrateur ; le scénario doit alors ouvrir un NOUVEL incident et déclencher les
// actionneurs une seule fois.
const before = await get('/incidents', admin.token);
for (const i of (before.body || []).filter((x) => x.roomId === '101' && x.type === 'FIRE' && x.status !== 'RESOLVED')) {
  const r = await fetch(`${API}/incidents/${i.id}`, { method: 'PATCH',
    headers: { Authorization: `Bearer ${admin.token}`, 'Content-Type': 'application/json' },
    body: JSON.stringify({ status: 'RESOLVED' }) });
  console.log(`  incident précédent ${i.id} (${i.status}) résolu par l'API ADMIN : HTTP ${r.status}`);
}
const openBefore = [];
const fireStart = Date.now();
const sim = spawn('py', [join(ROOT, 'iot', 'simulator', 'simulator.py'), '--tls', '--scenario', 'fire',
  '--interval', '1', '--count', '35'], { cwd: ROOT, env: { ...process.env, PYTHONUTF8: '1', PYTHONIOENCODING: 'utf-8' } });
let simLog = '';
sim.stdout.on('data', (d) => { simLog += d; });
sim.stderr.on('data', (d) => { simLog += d; });
const simCode = await new Promise((r) => sim.on('close', r));
writeFileSync(join(OUT, 'simulateur-fire.log'), simLog.replace(/(password|passwd)\S*/gi, '<masqué>'));
await sleep(3000);
check('Simulateur --scenario fire (35 cycles, 1 s)', simCode === 0 && /Cycle 35 envoy/.test(simLog), `code ${simCode}`);

const fireReadings = JSON.parse(mongo(`JSON.stringify(db.readings.aggregate([{$match:{roomId:"101",`
  + `timestamp:{$gte:${fireStart}}}},{$group:{_id:"$type",n:{$sum:1},max:{$max:"$value"}}}]).toArray())`));
check('MongoDB : mesures du scénario (101)', fireReadings.length >= 3,
  fireReadings.map((g) => `${g._id} n=${g.n} max=${g.max}`).join(' ; '));

const incidents = await get('/incidents', admin.token);
const fires = (incidents.body || []).filter((i) => i.roomId === '101' && i.type === 'FIRE' && i.status !== 'RESOLVED');
check('Incident FIRE 101 ouvert, sans doublon', fires.length === 1,
  fires.map((i) => `${i.id} ${i.severity} ${i.status} détecté=${i.detectedAt ? new Date(i.detectedAt).toISOString() : '-'}`
    + ` ${openBefore.includes(i.id) ? '(déjà ouvert avant le test)' : '(créé par le test)'}`).join(' ; ') || 'aucun');
const wsIncidents = events.filter((e) => e.at >= fireStart && e.msg.kind === 'incident')
  .map((e) => e.msg.data).filter((i) => i.roomId === '101');
check('WebSocket : événements « incident » 101', wsIncidents.length >= 1,
  `${wsIncidents.length} événement(s), types ${[...new Set(wsIncidents.map((i) => i.type))].join(',')}`);
// Deux formats du simulateur : ancien (« Salle 101 : sirène ON ») ; multi-Edge (ligne d'état de building-1/101 :
// relais K1 = sirène ON et servo S2 = issue de secours OPEN).
const actuated101 = (/Salle 101 : sirène ON/.test(simLog) && /Salle 101 : issue de secours OPEN/.test(simLog))
  || /building-1\/101 .*K1=ON .*S2=OPEN/.test(simLog);
check('Actionneurs : commandes reçues par l’équipement simulé', actuated101, 'sirène ON (K1), issue de secours OPEN (S2)');
const wsFireReadings = events.filter((e) => e.at >= fireStart && e.msg.kind === 'reading'
  && e.msg.data.roomId === '101').length;
check('WebSocket : mesures temps réel du scénario', wsFireReadings >= 35, `${wsFireReadings} événements 101`);

ws.close();
writeFileSync(join(OUT, 'e2e-resultats.json'), JSON.stringify({ date: new Date().toISOString(), results }, null, 2));
const failed = results.filter((r) => !r.ok).length;
console.log(`\n${results.length - failed} PASS / ${failed} FAIL`);
process.exit(failed ? 1 : 0);
