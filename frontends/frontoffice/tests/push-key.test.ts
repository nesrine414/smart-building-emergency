// Tests de la détection de rotation de la clé VAPID (fonctions pures de core/pwa/push-key.ts).
// Clés de TEST générées pour ces tests (jamais utilisées ailleurs), aucune clé réelle.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { generateKeyPairSync } from 'node:crypto';

import { base64UrlToBytes, checkSubscriptionKey, keyBytes } from '../src/app/core/pwa/push-key.ts';

function rawPublicKey(): Uint8Array {
  const { publicKey } = generateKeyPairSync('ec', { namedCurve: 'prime256v1' });
  const spki = publicKey.export({ format: 'der', type: 'spki' });
  return new Uint8Array(spki.subarray(spki.length - 65));
}
const b64url = (bytes: Uint8Array) => Buffer.from(bytes).toString('base64url');

test('base64url : décodage exact d’une clé de 65 octets', () => {
  const key = rawPublicKey();
  assert.deepEqual(base64UrlToBytes(b64url(key)), key);
  assert.throws(() => base64UrlToBytes('clé invalide!'));
});

test('même clé : pas de réabonnement', () => {
  const key = rawPublicKey();
  assert.equal(checkSubscriptionKey(key.buffer.slice(0) as ArrayBuffer, b64url(key)), 'same');
  assert.equal(checkSubscriptionKey(key, b64url(key)), 'same', 'vue Uint8Array acceptée');
});

test('clé du serveur renouvelée : rotation détectée', () => {
  assert.equal(checkSubscriptionKey(rawPublicKey(), b64url(rawPublicKey())), 'rotated');
});

test('incertain : jamais de réabonnement automatique', () => {
  const key = rawPublicKey();
  assert.equal(checkSubscriptionKey(null, b64url(key)), 'unknown', 'navigateur sans options.applicationServerKey');
  assert.equal(checkSubscriptionKey(key, ''), 'unknown', 'clé serveur vide');
  assert.equal(checkSubscriptionKey(key, 'pas-une-cle'), 'unknown', 'clé serveur trop courte');
  assert.equal(checkSubscriptionKey(key, '!!!'), 'unknown', 'clé serveur illisible');
});

test('keyBytes : ArrayBuffer, vue partielle, absent', () => {
  const big = new Uint8Array([9, 9, 1, 2, 3, 9]);
  assert.deepEqual(keyBytes(new Uint8Array(big.buffer, 2, 3)), new Uint8Array([1, 2, 3]));
  assert.deepEqual(keyBytes(new Uint8Array([4, 5]).buffer), new Uint8Array([4, 5]));
  assert.equal(keyBytes(undefined), null);
});
