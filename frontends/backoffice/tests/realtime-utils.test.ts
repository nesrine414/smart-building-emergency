// Tests unitaires des fonctions temps réel / multi-Edge.
// Lancement : npm run test:realtime   (node --test, Node >= 22.18 : TypeScript exécuté nativement)
//
// DONNÉES DE TEST : les mesures ci-dessous sont des fixtures fabriquées pour ces tests.
// Elles imitent le format réel émis par EventBroadcaster.java mais ne proviennent
// d'aucun Edge réel ; elles ne valident pas l'infrastructure MQTT/HiveMQ.
import { test } from 'node:test';
import assert from 'node:assert/strict';

import {
  STALE_READING_MS,
  isStale,
  latestByKey,
  mergeById,
  mergeHistory,
  UNKNOWN_EDGE_FILTER,
  UNKNOWN_EDGE_LABEL,
  distinctEdges,
  edgeLabel,
  filterReadings,
  sensorKey,
  mergeReadings,
  parseRealtimeMessage,
  readingKey,
  resolveWebSocketUrl,
  sensorTypeHealth,
  withAccessToken,
  isAlertReading,
  READING_ALERT_THRESHOLDS,
} from '../src/app/core/realtime/realtime-utils.ts';
import { ReconnectingSocket, type SocketLike } from '../src/app/core/realtime/reconnecting-socket.ts';

const HTTPS_PAGE = { protocol: 'https:', host: 'www.sbe-team.me' };
const HTTP_DEV_PAGE = { protocol: 'http:', host: 'localhost:4200' };

interface FixtureReading {
  id: string;
  buildingId: string;
  roomId: string;
  sensorId: string;
  type: string;
  value: number;
  unit: string;
  timestamp: number;
}

function fixture(partial: Partial<FixtureReading> & Pick<FixtureReading, 'roomId' | 'sensorId' | 'timestamp'>): FixtureReading {
  return {
    id: `${partial.roomId}-${partial.sensorId}-${partial.timestamp}`,
    buildingId: 'building-1',
    type: 'GAS',
    value: 400,
    unit: 'ppm',
    ...partial
  };
}

// ---------------------------------------------------------------- URL WebSocket

test('production : URL wss absolue conservée', () => {
  assert.equal(
    resolveWebSocketUrl('wss://api.sbe-team.me/api/ws/events', HTTPS_PAGE),
    'wss://api.sbe-team.me/api/ws/events'
  );
});

test('développement : chemin relatif résolu sur l’hôte courant (ws en http)', () => {
  assert.equal(
    resolveWebSocketUrl('/api/ws/events', HTTP_DEV_PAGE),
    'ws://localhost:4200/api/ws/events'
  );
});

test('page HTTPS : chemin relatif résolu en wss', () => {
  assert.equal(
    resolveWebSocketUrl('/api/ws/events', HTTPS_PAGE),
    'wss://www.sbe-team.me/api/ws/events'
  );
});

test('page HTTPS : ws:// jamais utilisé (relevé en wss://)', () => {
  assert.equal(
    resolveWebSocketUrl('ws://api.sbe-team.me/api/ws/events', HTTPS_PAGE),
    'wss://api.sbe-team.me/api/ws/events'
  );
});

test('URL https convertie en wss', () => {
  assert.equal(
    resolveWebSocketUrl('https://api.sbe-team.me/api/ws/events', HTTPS_PAGE),
    'wss://api.sbe-team.me/api/ws/events'
  );
});

test('jeton ajouté en paramètre "token" et encodé', () => {
  const url = withAccessToken('wss://api.sbe-team.me/api/ws/events', 'a.b+c/d=');
  assert.equal(new URL(url).searchParams.get('token'), 'a.b+c/d=');
  assert.ok(url.startsWith('wss://api.sbe-team.me/api/ws/events?token='));
});

// ---------------------------------------------------------------- analyse des messages

test('message reading valide', () => {
  const raw = JSON.stringify({ kind: 'reading', data: fixture({ roomId: '101', sensorId: 'gas-101', timestamp: 1 }) });
  const parsed = parseRealtimeMessage(raw);
  assert.equal(parsed?.kind, 'reading');
});

test('message incident valide (change conservé)', () => {
  const raw = JSON.stringify({ kind: 'incident', change: 'created', data: { id: 'inc-1', type: 'GAS_LEAK' } });
  const parsed = parseRealtimeMessage(raw);
  assert.deepEqual(parsed && parsed.kind === 'incident' ? parsed.change : null, 'created');
});

test('message actuator valide', () => {
  const raw = JSON.stringify({ kind: 'actuator', data: { roomId: '101', actuator: 'fan', state: 'ON' } });
  assert.equal(parseRealtimeMessage(raw)?.kind, 'actuator');
});

test('mesures mal formées ignorées sans exception', () => {
  const invalid = [
    'pas du json',
    '',
    'null',
    '[]',
    JSON.stringify({ kind: 'reading' }),
    JSON.stringify({ kind: 'reading', data: { sensorId: 'gas-101', value: '412', timestamp: 1 } }),
    JSON.stringify({ kind: 'reading', data: { sensorId: '', value: 1, timestamp: 1 } }),
    JSON.stringify({ kind: 'reading', data: { sensorId: 'gas-101', value: 1 } }),
    JSON.stringify({ kind: 'incident', data: { type: 'FIRE' } }),
    JSON.stringify({ kind: 'inconnu', data: {} }),
    JSON.stringify({ kind: 'reading', data: [1, 2] })
  ];

  for (const raw of invalid) {
    assert.equal(parseRealtimeMessage(raw), null, raw);
  }

  assert.equal(parseRealtimeMessage(undefined), null);
  assert.equal(parseRealtimeMessage(new ArrayBuffer(4)), null);
});

// ---------------------------------------------------------------- multi-Edge

test('même sensorId dans deux bâtiments : deux capteurs distincts', () => {
  const a = fixture({ buildingId: 'bld-A', roomId: '101', sensorId: 'gas-101', timestamp: 1000, value: 410 });
  const b = fixture({ buildingId: 'bld-B', roomId: '101', sensorId: 'gas-101', timestamp: 1001, value: 1500 });

  assert.notEqual(readingKey(a), readingKey(b));

  const latest = latestByKey([a, b]);
  assert.equal(latest.length, 2);
  assert.equal(latest.find(r => r.buildingId === 'bld-A')?.value, 410);
  assert.equal(latest.find(r => r.buildingId === 'bld-B')?.value, 1500);
});

test('mesure plus ancienne reçue en retard : la plus récente est conservée', () => {
  const recent = fixture({ roomId: '201', sensorId: 'temp-201', timestamp: 2_000_000_000_000, value: 24 });
  const late = fixture({ roomId: '201', sensorId: 'temp-201', timestamp: 1_999_999_999_000, value: 19 });

  const merged = mergeReadings([recent], [late]);
  assert.equal(merged.length, 1);
  assert.equal(merged[0].value, 24);
});

test('réponse REST arrivée après le WebSocket : pas d’écrasement par une valeur plus ancienne', () => {
  const fromWebSocket = [fixture({ roomId: '101', sensorId: 'gas-101', timestamp: 5000, value: 900 })];
  const fromRest = [
    fixture({ roomId: '101', sensorId: 'gas-101', timestamp: 4000, value: 400 }),
    fixture({ roomId: '102', sensorId: 'gas-102', timestamp: 4000, value: 420 })
  ];

  const merged = mergeReadings(fromWebSocket, fromRest);
  assert.equal(merged.length, 2);
  assert.equal(merged.find(r => r.sensorId === 'gas-101')?.value, 900);
});

test('horodatages en secondes et en millisecondes comparés correctement', () => {
  const seconds = fixture({ roomId: '101', sensorId: 'gas-101', timestamp: 1_800_000_000, value: 1 });
  const millis = fixture({ roomId: '101', sensorId: 'gas-101', timestamp: 1_700_000_000_000, value: 2 });
  assert.equal(latestByKey([seconds, millis])[0].value, 1);
});

test('donnée ancienne : basée uniquement sur l’horodatage reçu', () => {
  // Horodatage réaliste (déc. 2025) : sous 1e12, toMilliseconds() interprète la valeur comme des secondes.
  const now = 1_765_000_000_000;
  const reading = fixture({ roomId: '101', sensorId: 'gas-101', timestamp: now - 3 * 60_000 });
  assert.equal(isStale(reading, now, 2 * 60_000), true);
  assert.equal(isStale(reading, now, 5 * 60_000), false);
});

test('simulation 3 Edge (pi-etage-1/2/3) en parallèle : aucun mélange, aucun doublon', () => {
  // FIXTURE : 3 étages x 2 salles x 3 types de capteurs, 50 rafales entrelacées.
  const edges = [
    { edge: 'pi-etage-1', floor: 1 },
    { edge: 'pi-etage-2', floor: 2 },
    { edge: 'pi-etage-3', floor: 3 }
  ];
  const types = [['GAS', 'gas'], ['TEMPERATURE', 'temp'], ['HUMIDITY', 'hum']] as const;

  const events: FixtureReading[] = [];
  const expected = new Map<string, number>();
  const base = 1_765_000_000_000;

  for (let burst = 0; burst < 50; burst++) {
    for (const { floor } of edges) {
      for (const room of [1, 2]) {
        const roomNumber = `${floor}0${room}`;
        for (const [type, prefix] of types) {
          // Instants proches (±0..2 ms entre Edge) pour imiter des publications quasi simultanées.
          const timestamp = base + burst * 1000 + floor;
          const value = floor * 1000 + room * 100 + burst;
          const reading = fixture({
            roomId: roomNumber,
            sensorId: `${prefix}-${roomNumber}`,
            type,
            timestamp,
            value
          });
          events.push(reading);
          expected.set(readingKey(reading), value);
        }
      }
    }
  }

  // Ordre d'arrivée mélangé (déterministe) : le réseau ne garantit pas l'ordre entre Edge.
  const shuffled = events
    .map((event, index) => ({ event, order: (index * 7919) % events.length }))
    .sort((a, b) => a.order - b.order)
    .map(item => item.event);

  let state: FixtureReading[] = [];
  const started = performance.now();
  for (const event of shuffled) {
    state = mergeReadings(state, [event]);
  }
  const elapsed = performance.now() - started;

  assert.equal(state.length, 18, '3 étages x 2 salles x 3 capteurs');
  assert.equal(new Set(state.map(readingKey)).size, 18, 'aucun doublon');

  for (const reading of state) {
    assert.equal(reading.value, expected.get(readingKey(reading)), `dernière valeur de ${readingKey(reading)}`);
    const floorFromRoom = Number(reading.roomId.charAt(0));
    assert.equal(Math.floor(reading.value / 1000), floorFromRoom, 'valeur non mélangée entre étages');
  }

  assert.ok(elapsed < 1000, `${shuffled.length} événements traités en ${elapsed.toFixed(1)} ms`);
});

// ---------------------------------------------------------------- plusieurs bâtiments / étages

test('plusieurs bâtiments et étages : salles de même numéro non fusionnées', () => {
  // FIXTURE : deux bâtiments possédant chacun 101 (étage 1) et 201 (étage 2).
  const readings = ['bld-A', 'bld-B'].flatMap((buildingId, b) =>
    ['101', '201'].map((roomId, r) =>
      fixture({ buildingId, roomId, sensorId: `gas-${roomId}`, timestamp: 1_765_000_000_000 + r, value: (b + 1) * 100 + r })
    )
  );

  const latest = latestByKey(readings);
  assert.equal(latest.length, 4);
  assert.deepEqual(
    latest.map(r => `${r.buildingId}/${r.roomId}=${r.value}`).sort(),
    ['bld-A/101=100', 'bld-A/201=101', 'bld-B/101=200', 'bld-B/201=201']
  );
});

// ---------------------------------------------------------------- incidents versionnés

test('incidents : une copie REST plus ancienne ne remplace pas la version WebSocket', () => {
  const fromWebSocket = [{ id: 'inc-1', status: 'ACKNOWLEDGED', updatedAt: 2000 }];
  const fromRest = [
    { id: 'inc-1', status: 'OPEN', updatedAt: 1000 },
    { id: 'inc-2', status: 'OPEN', updatedAt: 1500 }
  ];
  const merged = mergeById(fromWebSocket, fromRest, item => item.updatedAt);
  assert.equal(merged.length, 2);
  assert.equal(merged.find(i => i.id === 'inc-1')?.status, 'ACKNOWLEDGED');
});

test('incidents : un événement en double n’ajoute pas de doublon', () => {
  const event = { id: 'inc-1', status: 'OPEN', updatedAt: 1000 };
  assert.equal(mergeById([event], [event, { ...event }], item => item.updatedAt).length, 1);
});

// ---------------------------------------------------------------- état des familles de capteurs

test('état des capteurs : seuil de fraîcheur aligné sur la détection backend (2 × 30 s)', () => {
  assert.equal(STALE_READING_MS, 60_000);
  const now = 1_765_000_000_000;
  const readings = [
    fixture({ roomId: '101', sensorId: 'gas-101', timestamp: now - 5_000 }),
    fixture({ roomId: '201', sensorId: 'gas-201', timestamp: now - 90_000 }),
    fixture({ roomId: '301', sensorId: 'smoke-301', type: 'SMOKE', timestamp: now - 1_000 })
  ];
  assert.deepEqual(sensorTypeHealth(readings, 'GAS', now), { total: 2, fresh: 1 });
  assert.deepEqual(sensorTypeHealth(readings, 'SMOKE', now), { total: 1, fresh: 1 });
  assert.deepEqual(sensorTypeHealth(readings, 'MOTION', now), { total: 0, fresh: 0 });
});

// ---------------------------------------------------------------- perte et reconnexion WebSocket

class FakeSocket implements SocketLike {
  readyState = 0;
  onopen: SocketLike['onopen'] = null;
  onmessage: SocketLike['onmessage'] = null;
  onclose: SocketLike['onclose'] = null;
  onerror: SocketLike['onerror'] = null;
  closedByClient = false;
  url: string;
  constructor(url: string) { this.url = url; }
  open() { this.readyState = 1; this.onopen?.({}); }
  receive(data: unknown) { this.onmessage?.({ data }); }
  drop(code = 1006) { this.readyState = 3; this.onerror?.({}); this.onclose?.({ code }); }
  close() { this.closedByClient = true; this.readyState = 3; this.onclose?.({ code: 1000 }); }
}

function harness(options: { token?: () => string | null } = {}) {
  const sockets: FakeSocket[] = [];
  const timers: { callback: () => void; delay: number; cancelled: boolean }[] = [];
  const messages: unknown[] = [];
  const statuses: boolean[] = [];
  let invalid = 0;
  let token = 'jwt-1';

  const socket = new ReconnectingSocket({
    url: () => {
      const value = options.token ? options.token() : token;
      return value ? `wss://api.sbe-team.me/api/ws/events?token=${value}` : null;
    },
    onMessage: message => messages.push(message),
    onStatus: connected => statuses.push(connected),
    onInvalidMessage: () => invalid++,
    createSocket: url => { const s = new FakeSocket(url); sockets.push(s); return s; },
    setTimer: (callback, delay) => { const t = { callback, delay, cancelled: false }; timers.push(t); return t; },
    clearTimer: handle => { (handle as { cancelled: boolean }).cancelled = true; },
    initialDelayMs: 1000,
    maxDelayMs: 30000
  });

  const fire = () => {
    const pending = timers.filter(t => !t.cancelled);
    timers.length = 0;
    pending.forEach(t => t.callback());
  };

  return { socket, sockets, timers, messages, statuses, fire, invalid: () => invalid, setToken: (v: string) => { token = v; } };
}

const validReading = JSON.stringify({ kind: 'reading', data: { sensorId: 'gas-101', value: 410, timestamp: 1 } });

test('WebSocket SIMULÉ : connexion, message valide, message mal formé ignoré sans fermeture', () => {
  const h = harness();
  assert.equal(h.socket.connect(), true);
  h.sockets[0].open();
  h.sockets[0].receive('{json cassé');
  h.sockets[0].receive(validReading);
  assert.equal(h.invalid(), 1);
  assert.equal(h.messages.length, 1);
  assert.equal(h.sockets[0].readyState, 1, 'connexion toujours ouverte');
  assert.deepEqual(h.statuses, [true]);
});

test('WebSocket SIMULÉ : pas de connexion en double', () => {
  const h = harness();
  h.socket.connect();
  h.socket.connect();
  h.sockets[0].open();
  h.socket.connect();
  assert.equal(h.sockets.length, 1);
});

test('WebSocket SIMULÉ : perte de connexion → reconnexion exponentielle (1 s, 2 s, 4 s), remise à zéro après succès', () => {
  const h = harness();
  h.socket.connect();
  h.sockets[0].open();

  h.sockets[0].drop();
  assert.equal(h.socket.connected, false);
  assert.equal(h.timers[0].delay, 1000);
  h.fire();
  assert.equal(h.sockets.length, 2);

  h.sockets[1].drop();
  assert.equal(h.timers[0].delay, 2000);
  h.fire();
  h.sockets[2].drop();
  assert.equal(h.timers[0].delay, 4000);
  h.fire();

  h.sockets[3].open();
  assert.equal(h.socket.connected, true);
  h.sockets[3].drop();
  assert.equal(h.timers[0].delay, 1000, 'délai réinitialisé après une connexion réussie');
  assert.deepEqual(h.statuses, [true, false, true, false]);
});

test('WebSocket SIMULÉ : délai plafonné à 30 s', () => {
  const h = harness();
  h.socket.connect();
  for (let i = 0; i < 10; i++) {
    h.sockets.at(-1)!.drop();
    h.fire();
  }
  h.sockets.at(-1)!.drop();
  assert.equal(h.timers[0].delay, 30000);
});

test('WebSocket SIMULÉ : le jeton renouvelé est utilisé à la reconnexion', () => {
  const h = harness();
  h.socket.connect();
  h.sockets[0].open();
  h.setToken('jwt-2');
  h.sockets[0].drop();
  h.fire();
  assert.ok(h.sockets[1].url.endsWith('token=jwt-2'));
});

test('WebSocket SIMULÉ : sans jeton (session fermée) aucune tentative', () => {
  const h = harness({ token: () => null });
  assert.equal(h.socket.connect(), false);
  assert.equal(h.sockets.length, 0);
  assert.equal(h.timers.length, 0);
});

test('WebSocket SIMULÉ : déconnexion volontaire → aucune reconnexion, aucun message après', () => {
  const h = harness();
  h.socket.connect();
  h.sockets[0].open();
  h.socket.disconnect();
  assert.equal(h.sockets[0].closedByClient, true);
  assert.equal(h.timers.filter(t => !t.cancelled).length, 0);
  h.sockets[0].receive(validReading);
  assert.equal(h.messages.length, 0);
  assert.equal(h.socket.connected, false);
});

test('WebSocket SIMULÉ : refus serveur 1003 (jeton invalide) → nouvelle tentative avec backoff', () => {
  const h = harness();
  h.socket.connect();
  h.sockets[0].open();
  h.sockets[0].drop(1003);
  assert.equal(h.timers.length, 1);
});

test('WebSocket SIMULÉ : fabrique en erreur → reconnexion programmée', () => {
  let attempts = 0;
  const timers: (() => void)[] = [];
  const socket = new ReconnectingSocket({
    url: () => 'wss://api.sbe-team.me/api/ws/events?token=t',
    onMessage: () => undefined,
    createSocket: () => { attempts++; throw new Error('réseau'); },
    setTimer: callback => { timers.push(callback); return callback; },
    clearTimer: () => undefined
  });
  socket.connect();
  assert.equal(attempts, 1);
  assert.equal(timers.length, 1);
});

// ------------------------------------------------- historique borné multi-Edge (mergeHistory)

test('mergeHistory : un Edge qui se tait garde sa dernière mesure (et son alerte) malgré la fenêtre', () => {
  // FIXTURE : pi-etage-3 (301) publie une alerte gaz puis se tait ; les étages 1 et 2 continuent.
  let history = mergeHistory([], [fixture({ roomId: '301', sensorId: 'gas-301', timestamp: 1_000, value: 1800 })], 50);
  for (let i = 1; i <= 200; i++) {
    history = mergeHistory(history, [
      fixture({ roomId: '101', sensorId: 'gas-101', timestamp: 1_000 + i * 10, value: 400 + i }),
      fixture({ roomId: '201', sensorId: 'gas-201', timestamp: 1_000 + i * 10 + 1, value: 500 + i })
    ], 50);
  }

  const latest = latestByKey(history);
  assert.equal(history.length, 51, '50 mesures récentes + la dernière du capteur muet');
  assert.deepEqual(latest.map(r => r.roomId).sort(), ['101', '201', '301']);
  assert.equal(latest.find(r => r.roomId === '301')?.value, 1800, 'alerte de l’Edge muet conservée');
  assert.equal(latest.find(r => r.roomId === '101')?.value, 600);
  assert.equal(latest.find(r => r.roomId === '201')?.value, 700);
});

test('mergeHistory : sans doublon, triée de la plus récente à la plus ancienne, bornée hors dernières mesures', () => {
  const a = fixture({ roomId: '101', sensorId: 'gas-101', timestamp: 3_000 });
  const b = fixture({ roomId: '201', sensorId: 'gas-201', timestamp: 2_000 });
  const c = fixture({ roomId: '101', sensorId: 'gas-101', timestamp: 1_000 });

  const merged = mergeHistory([a, b], [a, c, b], 2);
  assert.deepEqual(merged.map(r => r.timestamp), [3_000, 2_000], 'doublons retirés ; c sort de la fenêtre (gas-101 a plus récent)');
  assert.deepEqual(mergeHistory([], [c, a], 0).map(r => r.timestamp), [3_000], 'taille 0 : seulement la dernière par capteur');
});

// ------------------------------------------------------------------ edgeId (source de la mesure)

type EdgeFixture = FixtureReading & { edgeId?: string | null };
const withEdge = (edgeId: string | null, r: FixtureReading): EdgeFixture => ({ ...r, edgeId, id: `${edgeId}-${r.id}` });

test('edgeId : deux Edge, même salle et même sensorId -> deux sources distinctes, aucune ne remplace l’autre', () => {
  const a = withEdge('pi-etage-1', fixture({ roomId: '101', sensorId: 'gas-101', timestamp: 1000, value: 410 }));
  const b = withEdge('pi-etage-9', fixture({ roomId: '101', sensorId: 'gas-101', timestamp: 2000, value: 990 }));
  assert.equal(sensorKey(a), sensorKey(b));
  assert.notEqual(readingKey(a), readingKey(b));
  const latest = latestByKey([a, b]);
  assert.equal(latest.length, 2);
  assert.deepEqual(latest.map(r => r.edgeId).sort(), ['pi-etage-1', 'pi-etage-9']);
});

test('edgeId : ancienne mesure sans edgeId remplacée par une mesure plus récente identifiée (pas de capteur fantôme)', () => {
  const legacy = withEdge(null, fixture({ roomId: '301', sensorId: 'gas-301', timestamp: 1000, value: 300 }));
  const fresh = withEdge('pi-etage-3', fixture({ roomId: '301', sensorId: 'gas-301', timestamp: 5000, value: 420 }));
  assert.deepEqual(latestByKey([legacy, fresh]).map(r => r.edgeId), ['pi-etage-3']);
  // Seule : une mesure ancienne reste visible, attribuée à aucune source (jamais devinée).
  const alone = latestByKey([legacy]);
  assert.equal(alone.length, 1);
  assert.equal(alone[0].edgeId, null);
  assert.equal(edgeLabel(alone[0]), UNKNOWN_EDGE_LABEL);
  assert.equal(edgeLabel(fresh), 'pi-etage-3');
  // Une mesure sans edgeId plus récente que la mesure identifiée n'est pas masquée.
  const newerLegacy = withEdge(null, fixture({ roomId: '301', sensorId: 'gas-301', timestamp: 9000, value: 310 }));
  assert.equal(latestByKey([fresh, newerLegacy]).length, 2);
});

test('edgeId : mesures désordonnées par Edge -> la plus récente de chaque Edge est gardée', () => {
  const recent = withEdge('pi-etage-2', fixture({ roomId: '201', sensorId: 'temp-201', timestamp: 2000, value: 24.5 }));
  const late = withEdge('pi-etage-2', fixture({ roomId: '201', sensorId: 'temp-201', timestamp: 1000, value: 19 }));
  assert.equal(latestByKey([recent, late])[0].value, 24.5);
  assert.equal(mergeReadings([recent], [late])[0].value, 24.5);
});

test('edgeId : filtres par Edge (dont source inconnue), bâtiment, salle et capteur', () => {
  const r1 = withEdge('pi-etage-1', fixture({ roomId: '101', sensorId: 'gas-101', timestamp: 1 }));
  const r2 = withEdge('pi-etage-2', fixture({ roomId: '201', sensorId: 'gas-201', timestamp: 2 }));
  const r3 = withEdge(null, fixture({ roomId: '301', sensorId: 'gas-301', timestamp: 3 }));
  const r4 = withEdge('pi-etage-2', fixture({ roomId: '201', sensorId: 'temp-201', timestamp: 4, buildingId: 'bld-02' }));
  const all = [r1, r2, r3, r4];
  assert.deepEqual(distinctEdges(all), ['pi-etage-1', 'pi-etage-2']);
  assert.deepEqual(filterReadings(all, { edgeId: 'pi-etage-2' }).map(r => r.sensorId), ['gas-201', 'temp-201']);
  assert.deepEqual(filterReadings(all, { edgeId: UNKNOWN_EDGE_FILTER }).map(r => r.sensorId), ['gas-301']);
  assert.deepEqual(filterReadings(all, { buildingId: 'bld-02' }).map(r => r.sensorId), ['temp-201']);
  assert.deepEqual(filterReadings(all, { roomId: '201', sensorId: 'gas-201' }).map(r => r.edgeId), ['pi-etage-2']);
  assert.equal(filterReadings(all, {}).length, 4);
});

test('edgeId : historique borné multi-Edge, l’Edge muet garde sa dernière mesure identifiée', () => {
  let history = mergeHistory([], [withEdge('pi-etage-3', fixture({ roomId: '301', sensorId: 'gas-301', timestamp: 1, value: 1800 }))], 10);
  for (let i = 1; i <= 50; i++) {
    history = mergeHistory(history, [withEdge('pi-etage-1', fixture({ roomId: '101', sensorId: 'gas-101', timestamp: 10 + i }))], 10);
  }
  const silent = latestByKey(history).find(r => r.edgeId === 'pi-etage-3');
  assert.equal(silent?.value, 1800);
});

test('seuils d’alerte par mesure = moteur de détection (GAS > 1000, SMOKE > 300, TEMPERATURE > 45)', () => {
  assert.equal(isAlertReading({ type: 'GAS', value: 1000 }), false, 'seuil strict comme le backend');
  assert.equal(isAlertReading({ type: 'GAS', value: 1000.1 }), true);
  assert.equal(isAlertReading({ type: 'SMOKE', value: 726 }), true, 'scénario incendie');
  assert.equal(isAlertReading({ type: 'TEMPERATURE', value: 67 }), true);
  assert.equal(isAlertReading({ type: 'TEMPERATURE', value: 45 }), false);
  assert.equal(isAlertReading({ type: 'smoke', value: 301 }), true, 'type en minuscules');
  assert.equal(isAlertReading({ type: 'HUMIDITY', value: 99 }), false, 'pas de seuil');
  assert.equal(isAlertReading({ type: 'GAS', value: null }), false);
  assert.deepEqual(READING_ALERT_THRESHOLDS, { GAS: 1000, SMOKE: 300, TEMPERATURE: 45 });
});

// ---- Bâtiment par défaut du Back Office (base contenant encore les anciens identifiants bld-0x) ----
import { pickDefaultBuildingId } from '../src/app/core/realtime/realtime-utils.ts';

test('bâtiment par défaut : celui de la mesure la plus récente, pas le premier de la liste', () => {
  const buildings = [{ id: 'bld-01', roomCount: 4 }, { id: 'building-1', roomCount: 3 }];
  const readings = [
    { buildingId: 'bld-01', timestamp: 1_000 },
    { buildingId: 'building-1', timestamp: 5_000 },
    { buildingId: 'inconnu', timestamp: 9_000 }
  ];
  assert.equal(pickDefaultBuildingId(buildings, readings), 'building-1');
});

test('bâtiment par défaut sans mesure : premier bâtiment avec des salles, sinon le premier', () => {
  assert.equal(pickDefaultBuildingId([{ id: 'vide', roomCount: 0 }, { id: 'building-1', roomCount: 3 }], []), 'building-1');
  assert.equal(pickDefaultBuildingId([{ id: 'a', roomCount: 0 }, { id: 'b', roomCount: 0 }], []), 'a');
  assert.equal(pickDefaultBuildingId([], []), null);
});

// ---- Score de risque ML affiché de 0 à 100 % (plan de l'étape 4), jamais comme une alerte ----
import { riskPercent, isAlertReading as isAlertForRisk } from '../src/app/core/realtime/realtime-utils.ts';

test('score RISK : pourcentage arrondi, borné à 0-100, null pour les autres mesures', () => {
  assert.equal(riskPercent({ type: 'RISK', value: 0.216 }), 22);
  assert.equal(riskPercent({ type: 'risk', value: 0.7 }), 70);
  assert.equal(riskPercent({ type: 'RISK', value: 1.4 }), 100);
  assert.equal(riskPercent({ type: 'RISK', value: -0.2 }), 0);
  assert.equal(riskPercent({ type: 'RISK', value: 0 }), 0, 'score nul : 0 %, affiché comme score (et non null)');
  assert.equal(riskPercent({ type: 'RISK', value: Number.NaN }), null);
  assert.equal(riskPercent({ type: 'GAS', value: 0.5 }), null);
});

test('score RISK élevé : jamais une alerte de seuil', () => {
  assert.equal(isAlertForRisk({ type: 'RISK', value: 0.95 }), false);
});
