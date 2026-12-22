// Tests de la logique OAuth 2.1 / OIDC côté client (identiques Front Office / Back Office).
// Lancement : npm run test:realtime
//
// DONNÉES DE TEST : une paire de clés RSA est générée à chaque exécution et des JWT sont signés
// localement pour ces tests. Aucun compte réel, aucun appel à l'IAM, aucune clé de production.
// Ces tests valident le code client ; ils ne remplacent pas une connexion réelle avec un compte de test.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';

import {
  PKCE_TRANSACTION_MAX_AGE_MS,
  bytesToBase64Url,
  computeCodeChallenge,
  createPkceTransaction,
  decodeJwt,
  refreshDelayMs,
  requireRole,
  validateTokenResponse,
  validateTransaction,
  verifyJwt,
  type JwksResponse
} from '../src/app/core/auth/oidc-utils.ts';

const subtle = globalThis.crypto.subtle;
const ISSUER = 'https://iam.sbe-team.me/iam/api/oauth2';
const NOW_S = 1_765_000_000;
const NOW_MS = NOW_S * 1000;

// ---------------------------------------------------------------- PKCE

test('PKCE S256 : vecteur officiel RFC 7636 (annexe B)', async () => {
  assert.equal(
    await computeCodeChallenge(subtle, 'dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk'),
    'E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM'
  );
});

test('transaction PKCE : verifier conforme RFC 7636, state/nonce aléatoires, challenge cohérent', async () => {
  const a = await createPkceTransaction(globalThis.crypto, NOW_MS);
  const b = await createPkceTransaction(globalThis.crypto, NOW_MS);

  assert.match(a.transaction.codeVerifier, /^[A-Za-z0-9\-._~]{43,128}$/);
  assert.equal(a.transaction.codeVerifier.length, 86);
  assert.equal(a.transaction.state.length, 43);
  assert.notEqual(a.transaction.state, b.transaction.state);
  assert.notEqual(a.transaction.nonce, b.transaction.nonce);
  assert.equal(a.codeChallenge, await computeCodeChallenge(subtle, a.transaction.codeVerifier));
  assert.equal(a.transaction.createdAt, NOW_MS);
});

// ---------------------------------------------------------------- transaction au callback

const stored = JSON.stringify({ state: 'S1', nonce: 'N1', codeVerifier: 'V'.repeat(43), createdAt: NOW_MS });

test('callback : transaction valide acceptée', () => {
  assert.equal(validateTransaction(stored, 'S1', NOW_MS + 1000).nonce, 'N1');
});

test('callback : transaction absente, illisible, incomplète refusée', () => {
  assert.throws(() => validateTransaction(null, 'S1', NOW_MS), /absente/);
  assert.throws(() => validateTransaction('{pas du json', 'S1', NOW_MS), /illisible/);
  assert.throws(() => validateTransaction(JSON.stringify({ state: 'S1' }), 'S1', NOW_MS), /incomplète/);
  assert.throws(() => validateTransaction('null', 'S1', NOW_MS), /incomplète/);
});

test('callback : state différent ou absent refusé (CSRF)', () => {
  assert.throws(() => validateTransaction(stored, 'S2', NOW_MS), /state/);
  assert.throws(() => validateTransaction(stored, null, NOW_MS), /state/);
});

test('callback : transaction expirée (> 5 min) ou datée du futur refusée', () => {
  assert.doesNotThrow(() => validateTransaction(stored, 'S1', NOW_MS + PKCE_TRANSACTION_MAX_AGE_MS));
  assert.throws(() => validateTransaction(stored, 'S1', NOW_MS + PKCE_TRANSACTION_MAX_AGE_MS + 1), /expirée/);
  assert.throws(() => validateTransaction(stored, 'S1', NOW_MS - 1), /expirée/);
});

// ---------------------------------------------------------------- réponse du endpoint token

const goodResponse = { access_token: 'a.b.c', id_token: 'd.e.f', refresh_token: 'r', token_type: 'Bearer', expires_in: 900 };

test('réponse token : complète acceptée, id_token exigé seulement à la connexion', () => {
  assert.doesNotThrow(() => validateTokenResponse(goodResponse, { requireIdToken: true }));
  const { id_token: _ignored, ...refresh } = goodResponse;
  assert.doesNotThrow(() => validateTokenResponse(refresh, { requireIdToken: false }));
  assert.throws(() => validateTokenResponse(refresh, { requireIdToken: true }));
});

test('réponse token : incomplète ou invalide refusée', () => {
  for (const bad of [
    null,
    { ...goodResponse, access_token: '' },
    { ...goodResponse, refresh_token: undefined },
    { ...goodResponse, token_type: 'mac' },
    { ...goodResponse, expires_in: 0 },
    { ...goodResponse, expires_in: Number.NaN }
  ]) {
    assert.throws(() => validateTokenResponse(bad as never, { requireIdToken: true }));
  }
});

test('renouvellement programmé 60 s avant expiration, jamais avant 5 s', () => {
  assert.equal(refreshDelayMs(900), 840_000);
  assert.equal(refreshDelayMs(30), 5000);
});

// ---------------------------------------------------------------- JWT RS256

const keyPair = await subtle.generateKey(
  { name: 'RSASSA-PKCS1-v1_5', modulusLength: 2048, publicExponent: new Uint8Array([1, 0, 1]), hash: 'SHA-256' },
  true,
  ['sign', 'verify']
);
const otherKeyPair = await subtle.generateKey(
  { name: 'RSASSA-PKCS1-v1_5', modulusLength: 2048, publicExponent: new Uint8Array([1, 0, 1]), hash: 'SHA-256' },
  true,
  ['sign', 'verify']
);
const publicJwk = { ...(await subtle.exportKey('jwk', keyPair.publicKey)), kid: 'test-kid', use: 'sig', alg: 'RS256' };
const JWKS: JwksResponse = { keys: [publicJwk] };

const encode = (value: unknown) => bytesToBase64Url(new TextEncoder().encode(JSON.stringify(value)));

async function sign(claims: Record<string, unknown>, header: Record<string, unknown> = { alg: 'RS256', kid: 'test-kid' }, key = keyPair.privateKey) {
  const input = `${encode(header)}.${encode(claims)}`;
  const signature = await subtle.sign('RSASSA-PKCS1-v1_5', key, new TextEncoder().encode(input));
  return `${input}.${bytesToBase64Url(new Uint8Array(signature))}`;
}

const accessClaims = { iss: ISSUER, aud: 'sbe-api', sub: 'u-1', exp: NOW_S + 600, role: 'OCCUPANT', username: 'occupant@test', name: 'Test' };
const expect = (audience = 'sbe-api') => ({ issuer: ISSUER, audience, nowSeconds: NOW_S });

test('JWT RS256 valide accepté (signature, iss, aud, exp)', async () => {
  const claims = await verifyJwt(subtle, await sign(accessClaims), JWKS, expect());
  assert.equal(claims.role, 'OCCUPANT');
});

test('JWT : audience en tableau acceptée', async () => {
  await verifyJwt(subtle, await sign({ ...accessClaims, aud: ['autre', 'sbe-api'] }), JWKS, expect());
});

test('JWT : charge utile modifiée après signature refusée', async () => {
  const token = await sign(accessClaims);
  const [h, , s] = token.split('.');
  const forged = `${h}.${encode({ ...accessClaims, role: 'ADMIN' })}.${s}`;
  await assert.rejects(verifyJwt(subtle, forged, JWKS, expect()), /Signature/);
});

test('JWT : signé par une autre clé avec le même kid refusé', async () => {
  await assert.rejects(verifyJwt(subtle, await sign(accessClaims, undefined, otherKeyPair.privateKey), JWKS, expect()), /Signature/);
});

test('JWT : issuer, audience, expiration, nbf invalides refusés', async () => {
  for (const claims of [
    { ...accessClaims, iss: 'https://attaquant.example/oauth2' },
    { ...accessClaims, aud: 'sbe-front' },
    { ...accessClaims, exp: NOW_S },
    { ...accessClaims, exp: undefined },
    { ...accessClaims, nbf: NOW_S + 60 }
  ]) {
    await assert.rejects(verifyJwt(subtle, await sign(claims), JWKS, expect()), /invalide/);
  }
});

test('JWT : algorithme "none" / HS256 / kid absent refusés avant toute vérification', async () => {
  const unsigned = `${encode({ alg: 'none' })}.${encode(accessClaims)}.`;
  assert.throws(() => decodeJwt(unsigned), /Algorithme/);
  assert.throws(() => decodeJwt(`${encode({ alg: 'HS256', kid: 'test-kid' })}.${encode(accessClaims)}.x`), /Algorithme/);
  assert.throws(() => decodeJwt(`${encode({ alg: 'RS256' })}.${encode(accessClaims)}.x`), /Algorithme/);
  assert.throws(() => decodeJwt('abc'), /Format/);
  assert.throws(() => decodeJwt('a.b.c'), /Format/);
});

test('JWT : kid inconnu ou clé de chiffrement refusés', async () => {
  await assert.rejects(verifyJwt(subtle, await sign(accessClaims, { alg: 'RS256', kid: 'inconnu' }), JWKS, expect()), /introuvable/);
  await assert.rejects(
    verifyJwt(subtle, await sign(accessClaims), { keys: [{ ...publicJwk, use: 'enc' }] }, expect()),
    /introuvable/
  );
});

// ---------------------------------------------------------------- rôles

test('rôle OCCUPANT exigé par le Front Office', () => {
  assert.equal(requireRole(accessClaims, 'OCCUPANT').username, 'occupant@test');
  assert.throws(() => requireRole({ ...accessClaims, role: 'ADMIN' }, 'OCCUPANT'), /occupants/);
});

test('rôle ADMIN exigé par le Back Office : un occupant est refusé', () => {
  assert.throws(() => requireRole(accessClaims, 'ADMIN'), /ADMIN/);
  assert.equal(requireRole({ ...accessClaims, role: 'ADMIN' }, 'ADMIN').sub, 'u-1');
  assert.throws(() => requireRole({ ...accessClaims, role: undefined }, 'ADMIN'), /ADMIN/);
});

test('connexion : ID token et access token de sujets différents refusés', () => {
  assert.throws(() => requireRole(accessClaims, 'OCCUPANT', { sub: 'u-2' }), /sujets/);
  assert.doesNotThrow(() => requireRole(accessClaims, 'OCCUPANT', { sub: 'u-1' }));
});

test('identité incomplète refusée', () => {
  assert.throws(() => requireRole({ ...accessClaims, username: undefined }, 'OCCUPANT'), /absentes/);
  assert.throws(() => requireRole({ ...accessClaims, sub: undefined }, 'OCCUPANT'), /absentes/);
});

// ---------------------------------------------------------------- jetons jamais journalisés

test('contrôle statique : aucun console.* ne journalise token, code, verifier ou URL de callback', () => {
  const root = path.resolve(import.meta.dirname, '../src');
  const files: string[] = [];
  const walk = (dir: string) => {
    for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
      const full = path.join(dir, entry.name);
      if (entry.isDirectory()) walk(full);
      else if (entry.name.endsWith('.ts')) files.push(full);
    }
  };
  walk(root);

  const offenders: string[] = [];
  const sensitive = /\b(token|accessToken|refreshToken|access_token|refresh_token|id_token|code|codeVerifier|code_verifier|verifier|claims|transaction|authenticatedUrl|href|search)\b/i;

  for (const file of files) {
    const source = fs.readFileSync(file, 'utf8');
    for (const match of source.matchAll(/console\.(log|info|warn|error|debug)\(([\s\S]*?)\);/g)) {
      // Seuls les arguments hors chaînes littérales sont examinés.
      const args = match[2].replace(/'(?:[^'\\]|\\.)*'|"(?:[^"\\]|\\.)*"|`(?:[^`\\]|\\.)*`/g, "''");
      if (sensitive.test(args)) {
        offenders.push(`${path.relative(root, file)} : console.${match[1]}(${match[2].trim().slice(0, 80)})`);
      }
    }
  }

  assert.deepEqual(offenders, [], offenders.join('\n'));
});

// ---- Message du retour de connexion : cause corrigeable par l'utilisateur, sans détail technique ----
import { describeLoginError, requireRole as requireRoleForMessage } from '../src/app/core/auth/oidc-utils.ts';

function thrown(fn: () => unknown): unknown {
  try { fn(); } catch (e) { return e; }
  return null;
}

test('retour de connexion : un mauvais rôle indique le bon site', () => {
  const claims = { sub: 'u1', username: 'u', name: 'U', role: 'ADMIN' } as never;
  const onFront = thrown(() => requireRoleForMessage(claims, 'OCCUPANT'));
  assert.match(describeLoginError(onFront, 'front'), /admin\.sbe-team\.me/);
  const occ = { sub: 'u2', username: 'o', name: 'O', role: 'OCCUPANT' } as never;
  const onAdmin = thrown(() => requireRoleForMessage(occ, 'ADMIN'));
  assert.match(describeLoginError(onAdmin, 'admin'), /www\.sbe-team\.me/);
});

test('retour de connexion : transaction perdue ou expirée -> recommencer depuis le bouton', () => {
  for (const m of ['Transaction PKCE absente. La connexion doit être recommencée dans le même onglet.',
    'Transaction PKCE expirée.', 'Validation state OAuth échouée.']) {
    assert.match(describeLoginError(new Error(m), 'front'), /Recommencez depuis le bouton de connexion/);
  }
});

test('retour de connexion : autre erreur -> message générique, sans détail technique', () => {
  const msg = describeLoginError(new Error('Signature JWT RS256 invalide.'), 'front');
  assert.equal(msg, 'La validation de votre connexion a échoué. Veuillez réessayer.');
  assert.doesNotMatch(msg, /JWT|RS256/);
  assert.equal(describeLoginError(undefined, 'admin'), 'Administrator authentication could not be validated. Please try again.');
});
