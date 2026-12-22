// Fonctions pures du temps réel (sans dépendance Angular), identiques à celles du Front Office :
// testées par tests/realtime-utils.test.ts avec le lanceur de tests intégré à Node (node --test).
//
// Format réel des messages émis par le backend (EventBroadcaster.java) :
//   {"kind":"reading","data":SensorReading}
//   {"kind":"incident","change":"created|updated|...","data":Incident}
//   {"kind":"actuator","data":{buildingId, roomId, actuator, state, timestamp}}

export interface PageLocation {
  protocol: string;
  host: string;
}

export interface ReadingLike {
  buildingId?: string | null;
  roomId?: string | null;
  sensorId: string;
  timestamp: number;
  /** Edge émetteur (pi-etage-1...). Absent/null : mesure antérieure à edgeId, source inconnue. */
  edgeId?: string | null;
}

export type ParsedRealtimeMessage =
  | { kind: 'reading'; data: Record<string, unknown> }
  | { kind: 'incident'; change: string; data: Record<string, unknown> }
  | { kind: 'actuator'; data: Record<string, unknown> };

/**
 * Construit l'URL WebSocket absolue.
 * - URL absolue ws:// ou wss:// (production : wss://api.sbe-team.me/api/ws/events) : conservée ;
 * - URL http(s):// : convertie en ws(s):// ;
 * - chemin relatif (/api/ws/events, développement avec le proxy Angular) : résolu sur l'hôte courant.
 * Une page servie en HTTPS n'ouvre jamais de ws:// (contenu mixte bloqué par le navigateur) :
 * le schéma est alors relevé en wss://.
 */
export function resolveWebSocketUrl(wsUrl: string, page: PageLocation): string {
  const secure = page.protocol === 'https:';
  let url: URL;

  if (/^wss?:\/\//i.test(wsUrl) || /^https?:\/\//i.test(wsUrl)) {
    url = new URL(wsUrl);
  } else {
    const path = wsUrl.startsWith('/') ? wsUrl : `/${wsUrl}`;
    url = new URL(`${secure ? 'wss' : 'ws'}://${page.host}${path}`);
  }

  if (url.protocol === 'http:') url.protocol = 'ws:';
  if (url.protocol === 'https:') url.protocol = 'wss:';
  if (secure && url.protocol === 'ws:') url.protocol = 'wss:';

  return url.toString();
}

/** Ajoute le JWT attendu par EventsWebSocket.java (paramètre de requête "token"). */
export function withAccessToken(url: string, token: string): string {
  const target = new URL(url);
  target.searchParams.set('token', token);
  return target.toString();
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function isValidReading(data: Record<string, unknown>): boolean {
  return (
    typeof data['sensorId'] === 'string' &&
    data['sensorId'].length > 0 &&
    typeof data['value'] === 'number' &&
    Number.isFinite(data['value']) &&
    typeof data['timestamp'] === 'number' &&
    Number.isFinite(data['timestamp'])
  );
}

/**
 * Analyse défensive d'un message WebSocket. Renvoie null pour un message illisible ou mal formé :
 * il est ignoré sans interrompre la connexion (auparavant, une exception dans le désérialiseur
 * fermait le flux et déclenchait une reconnexion).
 */
export function parseRealtimeMessage(raw: unknown): ParsedRealtimeMessage | null {
  if (typeof raw !== 'string') return null;

  let message: unknown;
  try {
    message = JSON.parse(raw);
  } catch {
    return null;
  }

  if (!isRecord(message) || !isRecord(message['data'])) return null;

  const data = message['data'];

  switch (message['kind']) {
    case 'reading':
      return isValidReading(data) ? { kind: 'reading', data } : null;
    case 'incident':
      return typeof data['id'] === 'string'
        ? { kind: 'incident', change: String(message['change'] ?? ''), data }
        : null;
    case 'actuator':
      return { kind: 'actuator', data };
    default:
      return null;
  }
}

/**
 * Clé d'un capteur. Les sensorId ne sont uniques qu'à l'intérieur d'un bâtiment
 * (simulateur : "<type>-<numéro de salle>") : avec plusieurs Edge / bâtiments, la clé
 * sensorId seule mélangeait des mesures de sources différentes.
 */
export function readingKey(reading: Pick<ReadingLike, 'buildingId' | 'roomId' | 'sensorId' | 'edgeId'>): string {
  return `${sensorKey(reading)}|${reading.edgeId ?? ''}`;
}

/** Capteur physique (bâtiment|salle|sensorId), sans la source : sert à remplacer une ancienne mesure sans edgeId. */
export function sensorKey(reading: Pick<ReadingLike, 'buildingId' | 'roomId' | 'sensorId'>): string {
  return `${reading.buildingId ?? ''}|${reading.roomId ?? ''}|${reading.sensorId}`;
}

/** Libellé de la source : l'edgeId, ou « source inconnue » pour une mesure antérieure à edgeId (jamais deviné). */
// Mesure sans edgeId : la source n'a pas été déclarée (ancienne mesure ou équipement sans identité) ; aucune
// identité n'est déduite.
export const UNKNOWN_EDGE_LABEL = 'Source not declared';
export function edgeLabel(reading: Pick<ReadingLike, 'edgeId'>): string {
  return reading.edgeId || UNKNOWN_EDGE_LABEL;
}

/** Valeur de filtre « mesures sans edgeId ». */
export const UNKNOWN_EDGE_FILTER = '__unknown__';

export interface ReadingFilter {
  edgeId?: string;      // '' ou absent : tous ; UNKNOWN_EDGE_FILTER : sans edgeId
  buildingId?: string;
  roomId?: string;
  sensorId?: string;
}

/** Filtre par Edge, bâtiment, salle et capteur (critère vide = pas de filtre). */
export function filterReadings<T extends ReadingLike>(readings: readonly T[], filter: ReadingFilter): T[] {
  return readings.filter(reading =>
    (!filter.edgeId || (filter.edgeId === UNKNOWN_EDGE_FILTER ? !reading.edgeId : reading.edgeId === filter.edgeId)) &&
    (!filter.buildingId || reading.buildingId === filter.buildingId) &&
    (!filter.roomId || reading.roomId === filter.roomId) &&
    (!filter.sensorId || reading.sensorId === filter.sensorId)
  );
}

/** Edge présents dans une liste (triés), pour les listes de filtres. */
export function distinctEdges(readings: readonly ReadingLike[]): string[] {
  return [...new Set(readings.map(reading => reading.edgeId).filter((edge): edge is string => !!edge))].sort();
}

/** Normalise un horodatage en millisecondes (certains producteurs envoient des secondes). */
export function toMilliseconds(timestamp: number): number {
  return timestamp < 1_000_000_000_000 ? timestamp * 1000 : timestamp;
}

/** Dernière mesure de chaque capteur, sans mélanger deux capteurs de même sensorId. */
export function latestByKey<T extends ReadingLike>(readings: readonly T[]): T[] {
  const latest = new Map<string, T>();

  for (const reading of readings) {
    if (!reading?.sensorId) continue;
    const key = readingKey(reading);
    const previous = latest.get(key);

    if (!previous || toMilliseconds(reading.timestamp) >= toMilliseconds(previous.timestamp)) {
      latest.set(key, reading);
    }
  }

  // Une ancienne mesure sans edgeId est remplacée par une mesure plus récente du même capteur venant
  // d'un Edge identifié (après la mise à jour des Edge) : pas de capteur fantôme « source inconnue ».
  const newestIdentified = new Map<string, number>();
  for (const reading of latest.values()) {
    if (!reading.edgeId) continue;
    const base = sensorKey(reading);
    newestIdentified.set(base, Math.max(newestIdentified.get(base) ?? 0, toMilliseconds(reading.timestamp)));
  }

  return Array.from(latest.values()).filter(reading =>
    reading.edgeId ||
    !newestIdentified.has(sensorKey(reading)) ||
    toMilliseconds(reading.timestamp) > (newestIdentified.get(sensorKey(reading)) ?? 0)
  );
}

/**
 * Historique borné et multi-Edge : les `size` mesures les plus récentes (sans doublon, par id ou par
 * capteur + horodatage), PLUS la dernière mesure connue de chaque capteur (bâtiment|salle|sensorId).
 * Une simple fenêtre glissante ferait disparaître en quelques secondes les capteurs d'un Edge qui se
 * tait (coupure réseau, appareil détruit) au profit des Edge actifs, y compris leurs alertes en cours.
 * Résultat trié de la plus récente à la plus ancienne.
 */
export function mergeHistory<T extends ReadingLike & { id?: string | null }>(
  current: readonly T[],
  incoming: readonly T[],
  size: number
): T[] {
  const unique = new Map<string, T>();

  for (const reading of [...current, ...incoming]) {
    if (!reading?.sensorId) continue;
    unique.set(reading.id || `${readingKey(reading)}|${reading.timestamp}`, reading);
  }

  const newestFirst = (a: T, b: T) => toMilliseconds(b.timestamp) - toMilliseconds(a.timestamp);
  const sorted = Array.from(unique.values()).sort(newestFirst);
  const kept = new Set(sorted.slice(0, Math.max(0, size)));

  for (const latest of latestByKey(sorted)) {
    kept.add(latest);
  }

  return Array.from(kept).sort(newestFirst);
}

/**
 * Fusionne une liste chargée par REST avec les mesures déjà reçues en temps réel :
 * une réponse REST arrivée après un événement WebSocket ne doit pas écraser une valeur plus récente.
 */
export function mergeReadings<T extends ReadingLike>(current: readonly T[], incoming: readonly T[]): T[] {
  return latestByKey([...current, ...incoming]);
}

/**
 * Seuil de fraîcheur d'une mesure, aligné sur le système :
 * - le backend n'exploite une mesure pour la détection d'incendie que pendant 30 s
 *   (DetectionEngine.FIRE_WINDOW_MS = 30_000) ;
 * - les Edge publient toutes les 2 s (simulator.py --interval 2.0, demo/multi-edge.ps1).
 * Au-delà de 2 × 30 s = 60 s (soit 30 publications manquées), la donnée n'est plus utilisable
 * par la détection : elle est signalée comme ancienne.
 */
export const STALE_READING_MS = 60_000;

/**
 * Fusion d'entités versionnées (incidents : champ updatedAt). Une copie REST plus ancienne
 * ne remplace pas une version reçue par WebSocket ; les entités connues d'un seul côté sont
 * conservées (le backend ne supprime pas d'incident, il les passe en RESOLVED).
 */
export function mergeById<T extends { id: string }>(
  current: readonly T[],
  incoming: readonly T[],
  version: (item: T) => number
): T[] {
  const byId = new Map<string, T>();

  for (const item of [...current, ...incoming]) {
    if (!item?.id) continue;
    const previous = byId.get(item.id);
    if (!previous || version(item) >= version(previous)) {
      byId.set(item.id, item);
    }
  }

  return Array.from(byId.values());
}

/** Âge de la dernière mesure, et indicateur "donnée ancienne" basé uniquement sur l'horodatage reçu. */
export function readingAgeMs(reading: Pick<ReadingLike, 'timestamp'>, now: number): number {
  return Math.max(0, now - toMilliseconds(reading.timestamp));
}

export function isStale(reading: Pick<ReadingLike, 'timestamp'>, now: number, thresholdMs: number): boolean {
  return readingAgeMs(reading, now) > thresholdMs;
}

export interface SensorTypeHealth {
  /** Capteurs distincts (bâtiment + salle + sensorId) ayant déjà envoyé une mesure de ce type. */
  total: number;
  /** Parmi eux, ceux dont la dernière mesure est plus récente que le seuil. */
  fresh: number;
}

/** État réel d'une famille de capteurs, calculé uniquement à partir des mesures reçues. */
export function sensorTypeHealth<T extends ReadingLike & { type?: string }>(
  readings: readonly T[],
  type: string,
  now: number,
  thresholdMs: number = STALE_READING_MS
): SensorTypeHealth {
  const latest = latestByKey(readings).filter(reading => reading.type === type);
  return {
    total: latest.length,
    fresh: latest.filter(reading => !isStale(reading, now, thresholdMs)).length
  };
}

// Seuils d'alerte par mesure : ceux du moteur de détection du backend (DetectionEngine, contrat 2).
// Une mesure au-delà de son seuil est anormale ; l'incident (incendie = fumée ET température) reste décidé
// par le backend. Les autres types (humidité, présence) n'ont pas de seuil d'alerte.
export const READING_ALERT_THRESHOLDS: Readonly<Record<string, number>> = {
  GAS: 1000,
  SMOKE: 300,
  TEMPERATURE: 45,
};

/** true si la valeur dépasse le seuil d'alerte de son type (strictement, comme le backend). */
export function isAlertReading(reading: { type?: string | null; value?: number | null }): boolean {
  const threshold = reading.type ? READING_ALERT_THRESHOLDS[reading.type.toUpperCase()] : undefined;
  return threshold !== undefined && typeof reading.value === 'number' && reading.value > threshold;
}

/**
 * Bâtiment affiché par défaut dans le Back Office (avant tout choix de l'administrateur) : celui qui a reçu
 * la mesure la plus récente, sinon le premier bâtiment possédant des salles, sinon le premier.
 * Une base initialisée avant l'harmonisation des identifiants garde d'anciens bâtiments (bld-01…) : ils restent
 * dans la liste, mais ne masquent plus le bâtiment dont les Edge publient réellement.
 */
export function pickDefaultBuildingId(
  buildings: ReadonlyArray<{ id: string; roomCount: number }>,
  readings: ReadonlyArray<Pick<ReadingLike, 'buildingId' | 'timestamp'>>
): string | null {
  const known = new Set(buildings.map(b => b.id));
  let latest: { id: string; at: number } | null = null;
  for (const r of readings) {
    if (r.buildingId && known.has(r.buildingId) && Number.isFinite(r.timestamp) && (!latest || r.timestamp > latest.at)) {
      latest = { id: r.buildingId, at: r.timestamp };
    }
  }
  if (latest) return latest.id;
  return (buildings.find(b => b.roomCount > 0) ?? buildings[0])?.id ?? null;
}

/**
 * Score de risque ML (type RISK, publié par sbe-ml entre 0 et 1) en pourcentage entier de 0 à 100, ou null
 * pour une autre mesure ou une valeur invalide. Le score est une aide à la décision : il s'affiche comme un
 * indicateur à côté de la salle, jamais comme une alerte (les alertes restent fondées sur les seuils).
 */
export function riskPercent(reading: { type?: string | null; value?: number | null }): number | null {
  if ((reading.type ?? '').toUpperCase() !== 'RISK') return null;
  const v = reading.value;
  if (typeof v !== 'number' || !Number.isFinite(v)) return null;
  return Math.round(Math.min(1, Math.max(0, v)) * 100);
}
