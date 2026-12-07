// Fonctions pures (sans Angular) : clé VAPID d'un abonnement Push et rotation de la clé du serveur.
// Identiques dans le Front Office et le Back Office ; testées par tests/push-key.test.ts (node --test).

/** Résultat de la comparaison entre la clé d'un abonnement existant et la clé publique du serveur. */
export type PushKeyCheck = 'same' | 'rotated' | 'unknown';

/** Décode une chaîne base64url (sans remplissage), format des clés VAPID. Lève une erreur si invalide. */
export function base64UrlToBytes(value: string): Uint8Array {
  const clean = value.trim();
  if (!/^[A-Za-z0-9_-]*$/.test(clean)) {
    throw new Error('Clé base64url invalide.');
  }
  const base64 = clean.replace(/-/g, '+').replace(/_/g, '/') + '='.repeat((4 - (clean.length % 4)) % 4);
  const binary = atob(base64);
  const bytes = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i++) {
    bytes[i] = binary.charCodeAt(i);
  }
  return bytes;
}

/** Octets d'une clé fournie par le navigateur (PushSubscription.options.applicationServerKey). */
export function keyBytes(key: ArrayBuffer | ArrayBufferView | null | undefined): Uint8Array | null {
  if (!key) {
    return null;
  }
  if (key instanceof ArrayBuffer) {
    return new Uint8Array(key);
  }
  return new Uint8Array(key.buffer, key.byteOffset, key.byteLength);
}

/**
 * Compare la clé avec laquelle l'abonnement a été créé à la clé publique actuelle du serveur.
 * 'unknown' : le navigateur ne fournit pas la clé de l'abonnement, ou la clé du serveur est vide/invalide ;
 * dans ce cas on ne réabonne pas (pas de boucle de réabonnement sur une donnée incertaine).
 */
export function checkSubscriptionKey(
  subscriptionKey: ArrayBuffer | ArrayBufferView | null | undefined,
  serverPublicKey: string | null | undefined
): PushKeyCheck {
  const current = keyBytes(subscriptionKey);
  if (!current || !serverPublicKey || !serverPublicKey.trim()) {
    return 'unknown';
  }
  let server: Uint8Array;
  try {
    server = base64UrlToBytes(serverPublicKey);
  } catch {
    return 'unknown';
  }
  if (server.length !== 65 || server[0] !== 4) {
    return 'unknown'; // clé P-256 non compressée attendue
  }
  if (current.length !== server.length) {
    return 'rotated';
  }
  for (let i = 0; i < current.length; i++) {
    if (current[i] !== server[i]) {
      return 'rotated';
    }
  }
  return 'same';
}
