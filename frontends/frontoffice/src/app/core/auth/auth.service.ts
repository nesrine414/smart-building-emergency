
import {
  Injectable,
  PLATFORM_ID,
  computed,
  inject,
  signal
} from '@angular/core';
import { isPlatformBrowser } from '@angular/common';
import { HttpClient, HttpHeaders } from '@angular/common/http';
import { Router } from '@angular/router';
import { firstValueFrom } from 'rxjs';

import { User } from '../models';
import { environment } from '../../../environments/environment';
import {
  API_AUDIENCE,
  JwksResponse,
  JwtClaims,
  TokenResponse,
  createPkceTransaction,
  decodeJwt,
  refreshDelayMs,
  requireRole,
  validateTokenResponse,
  validateTransaction,
  verifyJwt
} from './oidc-utils';

interface OidcDiscovery {
  issuer: string;
  authorization_endpoint: string;
  token_endpoint: string;
  jwks_uri: string;
  revocation_endpoint?: string;
}

@Injectable({ providedIn: 'root' })
export class AuthService {
  private readonly http = inject(HttpClient);
  private readonly router = inject(Router);
  private readonly platformId = inject(PLATFORM_ID);

  private readonly currentUser = signal<User | null>(null);
  private readonly accessToken = signal<string | null>(null);
  private readonly deniedMessage = signal('');

  readonly user = this.currentUser.asReadonly();
  readonly accessDeniedMessage = this.deniedMessage.asReadonly();

  readonly isAuthenticated = computed(
    () => this.currentUser() !== null && this.accessToken() !== null
  );

  // Jetons conservés en mémoire uniquement (jamais dans localStorage/sessionStorage).
  private refreshToken: string | null = null;
  private refreshTimer: number | null = null;

  private readonly transactionKey = 'sbe_front_oidc_transaction';

  private get isBrowser(): boolean {
    return isPlatformBrowser(this.platformId);
  }

  // ==========================================================
  // AUTHORIZATION CODE + PKCE S256
  // ==========================================================

  async beginLogin(): Promise<void> {
    if (!this.isBrowser) {
      throw new Error('Authentification indisponible hors navigateur.');
    }

    if (!window.crypto?.subtle) {
      throw new Error('Web Crypto indisponible. Utilisez HTTPS.');
    }

    // Le callback doit revenir sur la même origine que celle
    // qui a créé la transaction PKCE (sessionStorage est lié à l'origine).
    const redirectUrl = new URL(environment.oidc.redirectUri);

    if (redirectUrl.origin !== window.location.origin) {
      throw new Error(
        `Origine redirect_uri incorrecte : ${redirectUrl.origin}. ` +
        `Origine actuelle : ${window.location.origin}`
      );
    }

    const discovery = await this.getDiscovery();
    const { transaction, codeChallenge } = await createPkceTransaction(window.crypto, Date.now());

    try {
      // Une nouvelle tentative remplace toute ancienne transaction.
      window.sessionStorage.removeItem(this.transactionKey);
      window.sessionStorage.setItem(this.transactionKey, JSON.stringify(transaction));

      // Vérification immédiate de la persistance (navigation privée, quota...).
      const saved = window.sessionStorage.getItem(this.transactionKey);
      const parsed = saved ? JSON.parse(saved) : null;

      if (parsed?.state !== transaction.state || parsed?.codeVerifier !== transaction.codeVerifier) {
        throw new Error('Transaction PKCE non enregistrée.');
      }
    } catch {
      // Aucun détail de la transaction n'est journalisé.
      throw new Error('Impossible de préparer la transaction de connexion OAuth.');
    }

    const authorizationUrl = new URL(discovery.authorization_endpoint);
    authorizationUrl.searchParams.set('response_type', 'code');
    authorizationUrl.searchParams.set('client_id', environment.oidc.clientId);
    authorizationUrl.searchParams.set('redirect_uri', environment.oidc.redirectUri);
    authorizationUrl.searchParams.set('scope', environment.oidc.scope);
    authorizationUrl.searchParams.set('state', transaction.state);
    authorizationUrl.searchParams.set('nonce', transaction.nonce);
    authorizationUrl.searchParams.set('code_challenge', codeChallenge);
    authorizationUrl.searchParams.set('code_challenge_method', 'S256');

    // Redirection dans le même onglet pour conserver sessionStorage.
    window.location.assign(authorizationUrl.toString());
  }

  // ==========================================================
  // CALLBACK AND TOKEN EXCHANGE
  // ==========================================================

  async completeLogin(code: string, returnedState: string): Promise<void> {
    if (!this.isBrowser) {
      throw new Error('Callback OAuth indisponible hors navigateur.');
    }

    if (!code || !returnedState) {
      throw new Error('Code ou state OAuth manquant.');
    }

    // Transaction à usage unique : retirée avant toute validation (pas de rejeu).
    const stored = window.sessionStorage.getItem(this.transactionKey);
    window.sessionStorage.removeItem(this.transactionKey);

    const transaction = validateTransaction(stored, returnedState, Date.now());

    const discovery = await this.getDiscovery();

    const body = new URLSearchParams({
      grant_type: 'authorization_code',
      client_id: environment.oidc.clientId,
      code,
      redirect_uri: environment.oidc.redirectUri,
      code_verifier: transaction.codeVerifier
    });

    const response = await this.postToken(discovery, body);
    validateTokenResponse(response, { requireIdToken: true });

    const idClaims = await this.verifyToken(response.id_token as string, discovery, environment.oidc.clientId);

    if (idClaims.nonce !== transaction.nonce) {
      throw new Error('Validation nonce OpenID Connect échouée.');
    }

    // L'ID token de l'IAM ne porte pas le rôle : il est lu dans l'access token vérifié.
    const accessClaims = await this.verifyToken(response.access_token, discovery, API_AUDIENCE);
    const identity = requireRole(accessClaims, 'OCCUPANT', idClaims);

    this.openSession(identity, response.access_token, response.refresh_token, response.expires_in);
  }

  // ==========================================================
  // ACCESS TOKEN
  // ==========================================================

  getToken(): string | null {
    return this.accessToken();
  }

  // ==========================================================
  // REFRESH TOKEN ROTATION
  // ==========================================================

  private scheduleRefresh(expiresInSeconds: number): void {
    if (!this.isBrowser) {
      return;
    }

    if (this.refreshTimer !== null) {
      window.clearTimeout(this.refreshTimer);
    }

    // Renouveler 60 secondes avant l'expiration.
    this.refreshTimer = window.setTimeout(() => {
      void this.refreshSession();
    }, refreshDelayMs(expiresInSeconds));
  }

  private async refreshSession(): Promise<void> {
    if (!this.refreshToken || !this.isBrowser) {
      this.expireSession();
      return;
    }

    try {
      const discovery = await this.getDiscovery();

      const body = new URLSearchParams({
        grant_type: 'refresh_token',
        client_id: environment.oidc.clientId,
        refresh_token: this.refreshToken
      });

      const response = await this.postToken(discovery, body);
      validateTokenResponse(response, { requireIdToken: false });

      const claims = await this.verifyToken(response.access_token, discovery, API_AUDIENCE);
      const identity = requireRole(claims, 'OCCUPANT');

      // IAM effectue une rotation du refresh token : l'ancien est remplacé.
      this.openSession(identity, response.access_token, response.refresh_token, response.expires_in);
    } catch {
      this.expireSession();
    }
  }

  private openSession(
    identity: { sub: string; username: string; name: string },
    accessToken: string,
    refreshToken: string,
    expiresIn: number
  ): void {
    const user: User = {
      id: identity.sub,
      username: identity.username,
      email: identity.username,
      firstName: identity.name,
      lastName: '',
      role: 'OCCUPANT'
    };

    this.currentUser.set(user);
    this.accessToken.set(accessToken);
    this.refreshToken = refreshToken;

    this.scheduleRefresh(expiresIn);
  }

  // ==========================================================
  // LOGOUT AND SESSION
  // ==========================================================

  logout(): void {
    const refreshToken = this.refreshToken;

    this.clearSession();

    if (this.isBrowser) {
      if (refreshToken) {
        void this.revokeRefreshToken(refreshToken);
      }

      void this.router.navigateByUrl('/login');
    }
  }

  /**
   * Révocation RFC 7009 du refresh token auprès de l'IAM (revocation_endpoint de la
   * découverte OIDC). Best effort : la session locale est déjà effacée, un échec réseau
   * ne bloque pas la déconnexion. Le token n'est jamais journalisé.
   */
  private async revokeRefreshToken(token: string): Promise<void> {
    try {
      const discovery = await this.getDiscovery();

      if (!discovery.revocation_endpoint) {
        return;
      }

      const body = new URLSearchParams({
        token,
        token_type_hint: 'refresh_token',
        client_id: environment.oidc.clientId
      });

      await firstValueFrom(
        this.http.post(discovery.revocation_endpoint, body.toString(), {
          headers: new HttpHeaders({
            'Content-Type': 'application/x-www-form-urlencoded'
          }),
          responseType: 'text'
        })
      );
    } catch {
      console.warn('[OIDC] Révocation du refresh token impossible (session locale déjà fermée).');
    }
  }

  expireSession(): void {
    this.clearSession();

    if (this.isBrowser) {
      void this.router.navigate(['/login'], {
        queryParams: { reason: 'expired' }
      });
    }
  }

  notifyAccessDenied(): void {
    this.deniedMessage.set('Access restricted to authorized occupants.');
  }

  clearAccessDenied(): void {
    this.deniedMessage.set('');
  }

  private clearSession(): void {
    this.currentUser.set(null);
    this.accessToken.set(null);
    this.refreshToken = null;

    if (this.isBrowser) {
      if (this.refreshTimer !== null) {
        window.clearTimeout(this.refreshTimer);
        this.refreshTimer = null;
      }

      sessionStorage.removeItem(this.transactionKey);
    }
  }

  // ==========================================================
  // OIDC DISCOVERY, TOKEN ENDPOINT, JWKS
  // ==========================================================

  private async getDiscovery(): Promise<OidcDiscovery> {
    const discovery = await firstValueFrom(
      this.http.get<OidcDiscovery>(environment.oidc.discoveryUrl)
    );

    if (
      !discovery.issuer ||
      !discovery.authorization_endpoint ||
      !discovery.token_endpoint ||
      !discovery.jwks_uri
    ) {
      throw new Error('Configuration OpenID Connect incomplète.');
    }

    if (discovery.issuer !== environment.oidc.issuer) {
      throw new Error('Issuer IAM inattendu.');
    }

    // Les endpoints IAM doivent utiliser HTTPS.
    for (const endpoint of [
      discovery.authorization_endpoint,
      discovery.token_endpoint,
      discovery.jwks_uri
    ]) {
      if (new URL(endpoint).protocol !== 'https:') {
        throw new Error('Un endpoint IAM ne possède pas HTTPS.');
      }
    }

    return discovery;
  }

  private postToken(discovery: OidcDiscovery, body: URLSearchParams): Promise<TokenResponse> {
    return firstValueFrom(
      this.http.post<TokenResponse>(discovery.token_endpoint, body.toString(), {
        headers: new HttpHeaders({
          'Content-Type': 'application/x-www-form-urlencoded'
        })
      })
    );
  }

  /** En-tête contrôlé avant tout appel réseau, puis signature RS256 et claims via le JWKS. */
  private async verifyToken(
    token: string,
    discovery: OidcDiscovery,
    audience: string
  ): Promise<JwtClaims> {
    if (!this.isBrowser || !window.crypto?.subtle) {
      throw new Error('Web Crypto indisponible.');
    }

    decodeJwt(token);

    const jwks = await firstValueFrom(this.http.get<JwksResponse>(discovery.jwks_uri));

    return verifyJwt(window.crypto.subtle, token, jwks, {
      issuer: discovery.issuer,
      audience,
      nowSeconds: Math.floor(Date.now() / 1000)
    });
  }
}
