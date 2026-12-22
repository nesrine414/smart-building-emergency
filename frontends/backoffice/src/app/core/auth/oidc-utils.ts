// Logique OAuth 2.1 / OpenID Connect côté client, sans dépendance Angular : PKCE S256, transaction
// (state, nonce, expiration), réponse du endpoint token, vérification RS256 des JWT et contrôle du rôle.
// Utilisée par AuthService et testée par tests/oidc-utils.test.ts (Web Crypto de Node, clés RSA
// générées pour le test). Identique dans le Front Office et le Back Office.

export interface PkceTransaction {
  state: string;
  nonce: string;
  codeVerifier: string;
  createdAt: number;
}

export interface TokenResponse {
  access_token: string;
  id_token?: string;
  token_type: string;
  expires_in: number;
  refresh_token?: string;
}

export interface JwtHeader {
  alg?: string;
  kid?: string;
}

export interface JwtClaims {
  iss?: string;
  sub?: string;
  aud?: string | string[];
  exp?: number;
  nbf?: number;
  nonce?: string;
  username?: string;
  name?: string;
  role?: string;
}

export interface JwkWithMetadata extends JsonWebKey {
  kid?: string;
  use?: string;
  alg?: string;
}

export interface JwksResponse {
  keys: JwkWithMetadata[];
}

/** Durée de vie d'une transaction PKCE entre la redirection vers l'IAM et le callback. */
export const PKCE_TRANSACTION_MAX_AGE_MS = 5 * 60 * 1000;

/** Audience des access tokens émis par l'IAM pour l'API. */
export const API_AUDIENCE = 'sbe-api';

// ---------------------------------------------------------------- base64url

export function bytesToBase64Url(bytes: Uint8Array): string {
  let binary = '';
  for (const byte of bytes) {
    binary += String.fromCharCode(byte);
  }
  return btoa(binary).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/g, '');
}

export function base64UrlToBytes(value: string): Uint8Array {
  const base64 = value.replace(/-/g, '+').replace(/_/g, '/');
  const padded = base64.padEnd(base64.length + ((4 - (base64.length % 4)) % 4), '=');
  const binary = atob(padded);
  return Uint8Array.from(binary, character => character.charCodeAt(0));
}

function toArrayBuffer(bytes: Uint8Array): ArrayBuffer {
  const buffer = new ArrayBuffer(bytes.byteLength);
  new Uint8Array(buffer).set(bytes);
  return buffer;
}

// ---------------------------------------------------------------- PKCE

export function randomBase64Url(crypto: Crypto, byteLength: number): string {
  const bytes = new Uint8Array(byteLength);
  crypto.getRandomValues(bytes);
  return bytesToBase64Url(bytes);
}

/** code_challenge = BASE64URL(SHA-256(code_verifier)) — RFC 7636, méthode S256. */
export async function computeCodeChallenge(subtle: SubtleCrypto, codeVerifier: string): Promise<string> {
  const digest = await subtle.digest('SHA-256', new TextEncoder().encode(codeVerifier));
  return bytesToBase64Url(new Uint8Array(digest));
}

/** Nouvelle transaction : state et nonce de 256 bits, code_verifier de 512 bits (86 caractères). */
export async function createPkceTransaction(
  crypto: Crypto,
  now: number
): Promise<{ transaction: PkceTransaction; codeChallenge: string }> {
  const transaction: PkceTransaction = {
    state: randomBase64Url(crypto, 32),
    nonce: randomBase64Url(crypto, 32),
    codeVerifier: randomBase64Url(crypto, 64),
    createdAt: now
  };
  return { transaction, codeChallenge: await computeCodeChallenge(crypto.subtle, transaction.codeVerifier) };
}

/**
 * Valide la transaction enregistrée au démarrage du flux contre la réponse du callback :
 * présence, format, state identique, âge compris entre 0 et 5 minutes.
 */
export function validateTransaction(
  stored: string | null,
  returnedState: string | null,
  now: number,
  maxAgeMs: number = PKCE_TRANSACTION_MAX_AGE_MS
): PkceTransaction {
  if (!stored) {
    throw new Error('Transaction PKCE absente. La connexion doit être recommencée dans le même onglet.');
  }

  let transaction: PkceTransaction;
  try {
    transaction = JSON.parse(stored) as PkceTransaction;
  } catch {
    throw new Error('Transaction PKCE illisible.');
  }

  if (
    !transaction ||
    !transaction.state ||
    !transaction.nonce ||
    !transaction.codeVerifier ||
    !Number.isFinite(transaction.createdAt)
  ) {
    throw new Error('Transaction PKCE incomplète ou invalide.');
  }

  if (!returnedState || transaction.state !== returnedState) {
    throw new Error('Validation state OAuth échouée.');
  }

  const age = now - transaction.createdAt;
  if (age < 0 || age > maxAgeMs) {
    throw new Error('Transaction PKCE expirée.');
  }

  return transaction;
}

// ---------------------------------------------------------------- réponse token

export function validateTokenResponse(
  response: TokenResponse | null | undefined,
  options: { requireIdToken: boolean }
): asserts response is TokenResponse & { refresh_token: string } {
  if (
    !response ||
    !response.access_token ||
    (options.requireIdToken && !response.id_token) ||
    !response.refresh_token ||
    response.token_type?.toLowerCase() !== 'bearer' ||
    !Number.isFinite(response.expires_in) ||
    response.expires_in <= 0
  ) {
    throw new Error('Réponse OAuth incomplète ou invalide.');
  }
}

/** Renouvellement 60 s avant l'expiration de l'access token, jamais avant 5 s. */
export function refreshDelayMs(expiresInSeconds: number): number {
  return Math.max(5000, (expiresInSeconds - 60) * 1000);
}

// ---------------------------------------------------------------- JWT RS256

/** Décode un JWT et vérifie son format et son en-tête (RS256, kid présent), sans vérifier la signature. */
export function decodeJwt(token: string): { header: JwtHeader; claims: JwtClaims; parts: string[] } {
  const parts = typeof token === 'string' ? token.split('.') : [];

  if (parts.length !== 3) {
    throw new Error('Format JWT invalide.');
  }

  let header: JwtHeader;
  let claims: JwtClaims;
  try {
    header = JSON.parse(new TextDecoder().decode(base64UrlToBytes(parts[0])));
    claims = JSON.parse(new TextDecoder().decode(base64UrlToBytes(parts[1])));
  } catch {
    throw new Error('Format JWT invalide.');
  }

  if (header?.alg !== 'RS256' || !header.kid) {
    throw new Error('Algorithme ou identifiant de clé JWT invalide.');
  }

  return { header, claims, parts };
}

/**
 * Vérifie la signature RS256 avec la clé JWKS correspondant au kid, puis iss, aud, exp et nbf.
 * `nowSeconds` : horloge en secondes (claims JWT).
 */
export async function verifyJwt(
  subtle: SubtleCrypto,
  token: string,
  jwks: JwksResponse,
  expected: { issuer: string; audience: string; nowSeconds: number }
): Promise<JwtClaims> {
  const { header, claims, parts } = decodeJwt(token);

  const jwk = jwks?.keys?.find(
    key => key.kid === header.kid && key.use !== 'enc' && (!key.alg || key.alg === 'RS256')
  );

  if (!jwk) {
    throw new Error('Clé publique JWT introuvable dans JWKS.');
  }

  const publicKey = await subtle.importKey(
    'jwk',
    jwk,
    { name: 'RSASSA-PKCS1-v1_5', hash: 'SHA-256' },
    false,
    ['verify']
  );

  const signatureValid = await subtle.verify(
    'RSASSA-PKCS1-v1_5',
    publicKey,
    toArrayBuffer(base64UrlToBytes(parts[2])),
    toArrayBuffer(new TextEncoder().encode(`${parts[0]}.${parts[1]}`))
  );

  if (!signatureValid) {
    throw new Error('Signature JWT RS256 invalide.');
  }

  const audienceValid = Array.isArray(claims.aud)
    ? claims.aud.includes(expected.audience)
    : claims.aud === expected.audience;

  if (
    claims.iss !== expected.issuer ||
    !audienceValid ||
    !Number.isFinite(claims.exp) ||
    (claims.exp as number) <= expected.nowSeconds ||
    (claims.nbf !== undefined && claims.nbf > expected.nowSeconds)
  ) {
    throw new Error('Issuer, audience, expiration ou nbf du JWT invalide.');
  }

  return claims;
}

// ---------------------------------------------------------------- rôle

export interface AuthorizedIdentity {
  sub: string;
  username: string;
  name: string;
}

/**
 * Exige le rôle attendu dans l'access token (l'ID token de l'IAM ne porte pas le rôle) et,
 * lors de la connexion, que l'ID token et l'access token désignent le même sujet.
 */
export function requireRole(
  accessClaims: JwtClaims,
  role: 'OCCUPANT' | 'ADMIN',
  idClaims?: JwtClaims
): AuthorizedIdentity {
  if (idClaims && idClaims.sub !== accessClaims.sub) {
    throw new Error('Les sujets des tokens OIDC ne correspondent pas.');
  }

  if (accessClaims.role !== role) {
    throw new Error(
      role === 'ADMIN'
        ? 'Accès refusé : ce compte ne possède pas le rôle ADMIN.'
        : 'Accès refusé : cette interface est réservée aux occupants.'
    );
  }

  if (!accessClaims.sub || !accessClaims.username || !accessClaims.name) {
    throw new Error('Informations utilisateur absentes du token.');
  }

  return { sub: accessClaims.sub, username: accessClaims.username, name: accessClaims.name };
}

/**
 * Message affiché à l'utilisateur quand le retour de connexion (/callback) échoue. Les causes que l'utilisateur
 * peut corriger lui-même reçoivent une consigne précise ; les autres gardent un message générique (aucun détail
 * technique, jeton ou identifiant n'est affiché). La cause exacte reste journalisée dans la console.
 */
export function describeLoginError(error: unknown, app: 'front' | 'admin'): string {
  const message = error instanceof Error ? error.message : '';
  if (/réservée aux occupants/.test(message)) {
    return 'Ce compte n’est pas un compte occupant. Les administrateurs se connectent sur https://admin.sbe-team.me.';
  }
  if (/rôle ADMIN/.test(message)) {
    return 'Ce compte n’a pas le rôle administrateur. Les occupants se connectent sur https://www.sbe-team.me.';
  }
  if (/Transaction PKCE (absente|expirée)|Validation state OAuth/.test(message)) {
    return 'La connexion a expiré, a été ouverte dans un autre onglet ou la page a été rechargée. '
      + 'Recommencez depuis le bouton de connexion.';
  }
  return app === 'front'
    ? 'La validation de votre connexion a échoué. Veuillez réessayer.'
    : 'Administrator authentication could not be validated. Please try again.';
}
