package com.smartbuilding.iam.controllers;

import com.smartbuilding.entities.User;
import com.smartbuilding.repositories.UserRepository;
import com.smartbuilding.security.PasswordUtil;
import com.smartbuilding.security.OidcIssuerConfig;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

/**
 * Business logic for OAuth 2.0 / OpenID Connect operations.
 * Extracted from OAuth2Resource to follow BCE package structure.
 */
@ApplicationScoped
public class OAuth2Service {

    private static final Logger LOG = Logger.getLogger(OAuth2Service.class.getName());

    private static final Set<String> ALLOWED_CLIENTS = Set.of("sbe-front", "sbe-admin");
    private static final int MAX_LOGIN_ATTEMPTS = 5;
    private static final long LOGIN_ATTEMPT_WINDOW_MS = 60_000L;
    private static final long AUTH_CODE_TTL_MS = 60_000L;
    private static final long REFRESH_TOKEN_TTL_MS = 8 * 60 * 60 * 1000L;

    @Inject
    private UserRepository userRepository;

    @Inject
    private OidcKeyService keyService;

    private final SecureRandom secureRandom = new SecureRandom();

    /*
     * Authorization codes:
     * - lifetime: 60 seconds
     * - single-use
     * - atomic removal on exchange
     */
    private final Map<String, AuthCodeData> authCodes = new ConcurrentHashMap<>();

    /*
     * Refresh tokens:
     * - lifetime: 8 hours
     * - rotation on each use
     * - single-use on renewal
     */
    private final Map<String, RefreshTokenData> refreshTokens = new ConcurrentHashMap<>();

    /*
     * Login attempt rate limiting:
     * 5 attempts max per 60-second window per identifier.
     */
    private final Map<String, LoginAttemptData> loginAttempts = new ConcurrentHashMap<>();

    private record LoginAttemptData(long windowStartedAt, int attempts) {}

    /**
     * Result of OpenID Connect Discovery.
     */
    public record OpenIdConfig(String json) {}

    /**
     * Result of JWKS endpoint.
     */
    public record JwksResult(String json) {}

    /**
     * Result of authorization endpoint (GET).
     */
    public sealed interface AuthorizeGetResult
            permits AuthorizeGetResult.LoginPage, AuthorizeGetResult.ErrorRedirect,
            AuthorizeGetResult.InvalidClient, AuthorizeGetResult.InvalidRedirectUri,
            AuthorizeGetResult.UnsupportedResponseType, AuthorizeGetResult.InvalidPkceChallenge {

        record LoginPage(String html) implements AuthorizeGetResult {}

        record ErrorRedirect(String targetUri) implements AuthorizeGetResult {}

        record InvalidClient(String message) implements AuthorizeGetResult {}

        record InvalidRedirectUri(String message) implements AuthorizeGetResult {}

        record UnsupportedResponseType(String redirectUri, String state) implements AuthorizeGetResult {}

        record InvalidPkceChallenge(String redirectUri, String state) implements AuthorizeGetResult {}
    }

    /**
     * Result of authorization endpoint (POST - process login).
     */
    public sealed interface ProcessLoginResult
            permits ProcessLoginResult.RedirectWithCode, ProcessLoginResult.ErrorHtml,
            ProcessLoginResult.InvalidClient, ProcessLoginResult.InvalidRedirectUri,
            ProcessLoginResult.InvalidPkceChallenge, ProcessLoginResult.MissingStateOrNonce,
            ProcessLoginResult.InvalidCredentials, ProcessLoginResult.RateLimited,
            ProcessLoginResult.AccessDenied {

        record RedirectWithCode(String targetUri) implements ProcessLoginResult {}

        record ErrorHtml(String html) implements ProcessLoginResult {}

        record InvalidClient(String message) implements ProcessLoginResult {}

        record InvalidRedirectUri(String message) implements ProcessLoginResult {}

        record InvalidPkceChallenge(String message) implements ProcessLoginResult {}

        record MissingStateOrNonce(String message) implements ProcessLoginResult {}

        record InvalidCredentials(String html) implements ProcessLoginResult {}

        record RateLimited(long retryAfterSeconds) implements ProcessLoginResult {}

        record AccessDenied(String redirectUri, String state) implements ProcessLoginResult {}
    }

    /**
     * Result of token endpoint.
     */
    public sealed interface TokenResult
            permits TokenResult.TokenResponse, TokenResult.InvalidClient,
            TokenResult.InvalidGrant, TokenResult.UnsupportedGrantType,
            TokenResult.ServerError {

        record TokenResponse(String json) implements TokenResult {}

        record InvalidClient(String description) implements TokenResult {}

        record InvalidGrant(String description) implements TokenResult {}

        record UnsupportedGrantType(String description) implements TokenResult {}

        record ServerError(String description) implements TokenResult {}
    }

    /**
     * Result of revoke endpoint.
     */
    public record RevokeResult(boolean success) {}

    // ---------------------------------------------------------------------
    // 1. OPENID CONNECT DISCOVERY
    // ---------------------------------------------------------------------

    public OpenIdConfig getOpenIdConfig() {
        String issuer = OidcIssuerConfig.getIssuer();

        String json = "{"
                + "\"issuer\":" + jsonString(issuer) + ","
                + "\"authorization_endpoint\":"
                + jsonString(issuer + "/authorize") + ","
                + "\"token_endpoint\":"
                + jsonString(issuer + "/token") + ","
                + "\"jwks_uri\":"
                + jsonString(issuer + "/jwks") + ","
                + "\"revocation_endpoint\":"
                + jsonString(issuer + "/revoke") + ","
                + "\"response_types_supported\":[\"code\"],"
                + "\"subject_types_supported\":[\"public\"],"
                + "\"id_token_signing_alg_values_supported\":[\"RS256\"],"
                + "\"code_challenge_methods_supported\":[\"S256\"],"
                + "\"grant_types_supported\":["
                + "\"authorization_code\",\"refresh_token\"]"
                + "}";

        return new OpenIdConfig(json);
    }

    // ---------------------------------------------------------------------
    // 2. JSON WEB KEY SET
    // ---------------------------------------------------------------------

    public JwksResult getJwks() {
        return new JwksResult(keyService.getJwksJson());
    }

    // ---------------------------------------------------------------------
    // 3. AUTHORIZE : AFFICHAGE DU FORMULAIRE DE CONNEXION (GET)
    // ---------------------------------------------------------------------

    public AuthorizeGetResult authorizeGet(
            String responseType,
            String clientId,
            String redirectUri,
            String scope,
            String state,
            String nonce,
            String codeChallenge,
            String codeChallengeMethod) {

        // Un client inconnu ne doit jamais recevoir de redirection.
        if (clientId == null || !ALLOWED_CLIENTS.contains(clientId)) {
            return new AuthorizeGetResult.InvalidClient("client_id inconnu ou invalide.");
        }

        // Vérification stricte de l'URI de redirection.
        if (!isAllowedRedirectUri(clientId, redirectUri)) {
            return new AuthorizeGetResult.InvalidRedirectUri("redirect_uri non autorisée pour ce client.");
        }

        // Le serveur ne prend en charge que le flux Authorization Code.
        if (!"code".equals(responseType)) {
            String target = buildErrorRedirect(redirectUri, "unsupported_response_type", state);
            return new AuthorizeGetResult.UnsupportedResponseType(target, state);
        }

        // PKCE S256 est obligatoire.
        if (!isValidPkceChallenge(codeChallenge, codeChallengeMethod)) {
            String target = buildErrorRedirect(redirectUri, "invalid_request", state);
            return new AuthorizeGetResult.InvalidPkceChallenge(target, state);
        }

        String html = renderLoginPage(
                clientId, redirectUri, state, nonce, codeChallenge, codeChallengeMethod, null);

        return new AuthorizeGetResult.LoginPage(html);
    }

    // ---------------------------------------------------------------------
    // 4. AUTHORIZE : TRAITEMENT DU FORMULAIRE DE CONNEXION (POST)
    // ---------------------------------------------------------------------

    public ProcessLoginResult processLogin(
            String username,
            String password,
            String clientId,
            String redirectUri,
            String state,
            String nonce,
            String codeChallenge,
            String codeChallengeMethod) {

        // Vérification du client.
        if (clientId == null || !ALLOWED_CLIENTS.contains(clientId)) {
            return new ProcessLoginResult.InvalidClient("Requête OAuth2 invalide : client inconnu.");
        }

        // Vérification de l'URI de redirection.
        if (!isAllowedRedirectUri(clientId, redirectUri)) {
            return new ProcessLoginResult.InvalidRedirectUri("Requête OAuth2 invalide : redirection interdite.");
        }

        // Vérification PKCE.
        if (!isValidPkceChallenge(codeChallenge, codeChallengeMethod)) {
            return new ProcessLoginResult.InvalidPkceChallenge("Requête OAuth2 invalide : challenge PKCE incorrect.");
        }
        if (state == null || state.isBlank() || nonce == null || nonce.isBlank()) {
            return new ProcessLoginResult.MissingStateOrNonce("Requête OAuth2 invalide : state ou nonce manquant.");
        }

        // Vérification des identifiants.
        if (username == null || username.isBlank() || password == null || password.isEmpty()) {
            return new ProcessLoginResult.ErrorHtml("<h2>Username and password are required.</h2>");
        }

        String normalizedUsername = username.trim();
        String attemptKey = normalizedUsername.toLowerCase(Locale.ROOT);
        long now = System.currentTimeMillis();

        // Compteur atomique des tentatives.
        LoginAttemptData attemptData = loginAttempts.compute(
                attemptKey,
                (key, current) -> {
                    if (current == null || now - current.windowStartedAt() >= LOGIN_ATTEMPT_WINDOW_MS) {
                        return new LoginAttemptData(now, 1);
                    }
                    return new LoginAttemptData(current.windowStartedAt(), current.attempts() + 1);
                }
        );

        if (attemptData.attempts() > MAX_LOGIN_ATTEMPTS) {
            long remainingMs = LOGIN_ATTEMPT_WINDOW_MS - (now - attemptData.windowStartedAt());
            long retryAfterSeconds = Math.max(1, (remainingMs + 999) / 1000);
            return new ProcessLoginResult.RateLimited(retryAfterSeconds);
        }

        Optional<User> optUser = userRepository.findByUsername(normalizedUsername);

        if (optUser.isEmpty()
                || !PasswordUtil.verifyPassword(
                        password,
                        optUser.isPresent() ? optUser.get().getPasswordHash() : null)) {

            String errorHtml = renderLoginPage(
                    clientId, redirectUri, state, nonce, codeChallenge, codeChallengeMethod,
                    "Invalid username or password.");

            return new ProcessLoginResult.InvalidCredentials(errorHtml);
        }

        User user = optUser.get();

        // Le client administrateur est réservé aux comptes ADMIN.
        if ("sbe-admin".equals(clientId) && !"ADMIN".equalsIgnoreCase(user.getRole())) {
            String target = buildErrorRedirect(redirectUri, "access_denied", state);
            return new ProcessLoginResult.AccessDenied(target, state);
        }

        // Connexion réussie : réinitialisation du compteur.
        loginAttempts.remove(attemptKey);

        // Génération d'un code d'autorisation aléatoire de 256 bits.
        byte[] randomBytes = new byte[32];
        secureRandom.nextBytes(randomBytes);

        String code = Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(randomBytes);

        long expiresAt = System.currentTimeMillis() + AUTH_CODE_TTL_MS;

        AuthCodeData codeData = new AuthCodeData(
                code, clientId, redirectUri, codeChallenge,
                user.getId(), user.getUsername(), user.getName(),
                user.getRole(), nonce, expiresAt);

        authCodes.put(code, codeData);

        // Construction de la redirection avec encodage des paramètres.
        String target = buildCodeRedirect(redirectUri, code, state);

        return new ProcessLoginResult.RedirectWithCode(target);
    }

    // ---------------------------------------------------------------------
    // 5. TOKEN : AUTHORIZATION CODE ET REFRESH TOKEN
    // ---------------------------------------------------------------------

    public TokenResult exchangeToken(
            String grantType,
            String code,
            String redirectUri,
            String clientId,
            String codeVerifier,
            String refreshToken,
            String baseUri) {

        String issuer = OidcIssuerConfig.getIssuer();

        if (clientId == null || !ALLOWED_CLIENTS.contains(clientId)) {
            return new TokenResult.InvalidClient("client_id inconnu ou invalide.");
        }

        // -------------------------------------------------------------
        // A. ÉCHANGE AUTHORIZATION CODE
        // -------------------------------------------------------------

        if ("authorization_code".equalsIgnoreCase(grantType)) {

            if (code == null || code.isBlank()) {
                return new TokenResult.InvalidGrant("Code d'autorisation manquant.");
            }

            /*
             * On consulte d'abord le code sans le supprimer.
             * Cela évite qu'un client non propriétaire puisse invalider
             * un code en tentant de l'échanger.
             */
            AuthCodeData codeData = authCodes.get(code);

            if (codeData == null) {
                return new TokenResult.InvalidGrant("Code inconnu ou déjà utilisé.");
            }

            if (System.currentTimeMillis() >= codeData.expiresAt) {
                authCodes.remove(code, codeData);
                return new TokenResult.InvalidGrant("Code d'autorisation expiré.");
            }

            if (!codeData.clientId.equals(clientId)
                    || !codeData.redirectUri.equals(redirectUri)) {
                return new TokenResult.InvalidGrant("client_id ou redirect_uri ne correspond pas.");
            }

            // Vérification cryptographique PKCE.
            if (!verifyPkce(codeVerifier, codeData.codeChallenge)) {
                return new TokenResult.InvalidGrant("code_verifier invalide (échec PKCE).");
            }

            /*
             * Suppression atomique :
             * une seule requête concurrente peut consommer le code.
             */
            if (!authCodes.remove(code, codeData)) {
                return new TokenResult.InvalidGrant("Code déjà utilisé.");
            }

            try {
                String accessToken = keyService.generateAccessToken(
                        issuer,
                        codeData.userId,
                        codeData.username,
                        codeData.name,
                        codeData.role
                );

                String idToken = keyService.generateIdToken(
                        issuer,
                        codeData.userId,
                        codeData.username,
                        codeData.name,
                        clientId,
                        codeData.nonce
                );

                String newRefreshToken = generateOpaqueToken();

                refreshTokens.put(
                        newRefreshToken,
                        new RefreshTokenData(
                                newRefreshToken,
                                codeData.userId,
                                codeData.username,
                                codeData.name,
                                codeData.role,
                                clientId,
                                System.currentTimeMillis() + REFRESH_TOKEN_TTL_MS
                        )
                );

                String json = "{"
                        + "\"access_token\":" + jsonString(accessToken) + ","
                        + "\"id_token\":" + jsonString(idToken) + ","
                        + "\"token_type\":\"Bearer\","
                        + "\"expires_in\":900,"
                        + "\"refresh_token\":" + jsonString(newRefreshToken)
                        + "}";

                return new TokenResult.TokenResponse(json);

            } catch (Exception e) {
                LOG.severe("Erreur lors de la génération des jetons OIDC : " + e.getClass().getSimpleName());
                return new TokenResult.ServerError("Impossible de générer les jetons.");
            }
        }

        // -------------------------------------------------------------
        // B. RENOUVELLEMENT AVEC REFRESH TOKEN
        // -------------------------------------------------------------

        if ("refresh_token".equalsIgnoreCase(grantType)) {

            if (refreshToken == null || refreshToken.isBlank()) {
                return new TokenResult.InvalidGrant("Refresh token manquant.");
            }

            /*
             * Lecture avant suppression :
             * un autre client ne peut pas invalider le token.
             */
            RefreshTokenData rtData = refreshTokens.get(refreshToken);

            if (rtData == null) {
                return new TokenResult.InvalidGrant("Refresh token invalide ou déjà utilisé.");
            }

            if (!rtData.clientId.equals(clientId)) {
                return new TokenResult.InvalidGrant("Refresh token invalide pour ce client.");
            }

            if (System.currentTimeMillis() >= rtData.expiresAt) {
                refreshTokens.remove(refreshToken, rtData);
                return new TokenResult.InvalidGrant("Refresh token expiré.");
            }

            /*
             * Rotation atomique :
             * une seule requête peut consommer l'ancien refresh token.
             */
            if (!refreshTokens.remove(refreshToken, rtData)) {
                return new TokenResult.InvalidGrant("Refresh token déjà utilisé.");
            }

            try {
                String newAccessToken = keyService.generateAccessToken(
                        issuer,
                        rtData.userId,
                        rtData.username,
                        rtData.name,
                        rtData.role
                );

                String rotatedRefreshToken = generateOpaqueToken();

                refreshTokens.put(
                        rotatedRefreshToken,
                        new RefreshTokenData(
                                rotatedRefreshToken,
                                rtData.userId,
                                rtData.username,
                                rtData.name,
                                rtData.role,
                                clientId,
                                System.currentTimeMillis() + REFRESH_TOKEN_TTL_MS
                        )
                );

                String json = "{"
                        + "\"access_token\":" + jsonString(newAccessToken) + ","
                        + "\"token_type\":\"Bearer\","
                        + "\"expires_in\":900,"
                        + "\"refresh_token\":" + jsonString(rotatedRefreshToken)
                        + "}";

                return new TokenResult.TokenResponse(json);

            } catch (Exception e) {
                LOG.severe("Erreur lors du renouvellement du jeton OIDC : " + e.getClass().getSimpleName());
                return new TokenResult.ServerError("Impossible de renouveler les jetons.");
            }
        }

        return new TokenResult.UnsupportedGrantType("grant_type non supporté.");
    }

    // ---------------------------------------------------------------------
    // 6. REVOKE : RÉVOCATION DU REFRESH TOKEN
    // ---------------------------------------------------------------------

    public RevokeResult revokeToken(String token, String clientId) {
        /*
         * RFC 7009 : réponse 200 même si le token est inconnu.
         * Un client ne peut révoquer que ses propres refresh tokens.
         * On retourne toujours true (succès HTTP 200) par conformité RFC 7009.
         */
        if (token != null && !token.isBlank()
                && clientId != null && ALLOWED_CLIENTS.contains(clientId)) {

            RefreshTokenData tokenData = refreshTokens.get(token);

            if (tokenData != null && tokenData.clientId.equals(clientId)) {
                refreshTokens.remove(token, tokenData);
            }
        }
        return new RevokeResult(true);
    }

    // ---------------------------------------------------------------------
    // 7. UTILITAIRES : GÉNÉRATION ET VALIDATION DES TOKENS
    // ---------------------------------------------------------------------

    private String generateOpaqueToken() {
        byte[] bytes = new byte[32];
        secureRandom.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /*
     * RFC 7636 :
     * code_verifier doit contenir entre 43 et 128 caractères
     * parmi ALPHA / DIGIT / "-" / "." / "_" / "~".
     */
    private boolean isValidCodeVerifier(String codeVerifier) {
        if (codeVerifier == null) {
            return false;
        }
        return codeVerifier.matches("^[A-Za-z0-9._~-]{43,128}$");
    }

    /*
     * Vérification PKCE S256 :
     * BASE64URL(SHA256(code_verifier)) == code_challenge.
     */
    private boolean verifyPkce(String codeVerifier, String codeChallenge) {
        if (!isValidCodeVerifier(codeVerifier) || !isValidPkceChallenge(codeChallenge, "S256")) {
            return false;
        }
        try {
            MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
            byte[] hash = sha256.digest(codeVerifier.getBytes(StandardCharsets.US_ASCII));
            String calculated = Base64.getUrlEncoder().withoutPadding().encodeToString(hash);
            return MessageDigest.isEqual(
                    calculated.getBytes(StandardCharsets.US_ASCII),
                    codeChallenge.getBytes(StandardCharsets.US_ASCII));
        } catch (Exception e) {
            LOG.warning("Erreur pendant la vérification PKCE.");
            return false;
        }
    }

    // ---------------------------------------------------------------------
    // 8. VALIDATION DES REDIRECT URI
    // ---------------------------------------------------------------------

    private boolean isAllowedRedirectUri(String clientId, String redirectUri) {
        if (clientId == null || redirectUri == null) {
            return false;
        }

        // Front Office : www.sbe-team.me
        if ("sbe-front".equals(clientId)) {
            return "https://www.sbe-team.me/callback".equals(redirectUri)
                    || devRedirectUris(System.getenv(DEV_REDIRECT_URIS_ENV))
                            .contains(clientId + "=" + redirectUri);
        }

        // Back Office : admin.sbe-team.me
        if ("sbe-admin".equals(clientId)) {
            return "https://admin.sbe-team.me/callback".equals(redirectUri)
                    || devRedirectUris(System.getenv(DEV_REDIRECT_URIS_ENV))
                            .contains(clientId + "=" + redirectUri);
        }

        return false;
    }

    /**
     * Environnement de développement local uniquement : URI de retour supplémentaires, exactes, déclarées
     * par client dans OIDC_DEV_REDIRECT_URIS (ex. « sbe-front=http://127.0.0.1:4200/callback,
     * sbe-admin=http://127.0.0.1:4201/callback »). Non définie en production : seules les deux URI de
     * production sont acceptées. Aucun joker, aucun préfixe : comparaison exacte « client=URI ».
     */
    static final String DEV_REDIRECT_URIS_ENV = "OIDC_DEV_REDIRECT_URIS";

    public static Set<String> devRedirectUris(String value) {
        if (value == null || value.isBlank()) {
            return Set.of();
        }
        Set<String> entries = new java.util.HashSet<>();
        for (String item : value.split(",")) {
            String entry = item.trim();
            int eq = entry.indexOf('=');
            if (eq <= 0 || eq == entry.length() - 1) {
                continue;
            }
            String client = entry.substring(0, eq);
            String uri = entry.substring(eq + 1);
            // Seulement des URI de retour locales (boucle locale, http ou https du serveur Angular), exactes.
            if (ALLOWED_CLIENTS.contains(client)
                    && uri.matches("https?://(127\\.0\\.0\\.1|localhost):[0-9]{1,5}/callback")) {
                entries.add(client + "=" + uri);
            }
        }
        return Set.copyOf(entries);
    }

    // ---------------------------------------------------------------------
    // 9. VALIDATION DU CHALLENGE PKCE
    // ---------------------------------------------------------------------

    private boolean isValidPkceChallenge(String codeChallenge, String method) {
        if (!"S256".equals(method) || codeChallenge == null) {
            return false;
        }
        // SHA-256 encodé en Base64URL sans padding = 43 caractères.
        return codeChallenge.matches("^[A-Za-z0-9_-]{43}$");
    }

    // ---------------------------------------------------------------------
    // 10. REDIRECTION AVEC ERREUR OAUTH2
    // ---------------------------------------------------------------------

    private String buildErrorRedirect(String redirectUri, String error, String state) {
        String target = redirectUri + (redirectUri.contains("?") ? "&" : "?")
                + "error=" + java.net.URLEncoder.encode(error, StandardCharsets.UTF_8)
                + (state != null
                        ? "&state=" + java.net.URLEncoder.encode(state, StandardCharsets.UTF_8)
                        : "");
        return target;
    }

    private String buildCodeRedirect(String redirectUri, String code, String state) {
        return redirectUri + (redirectUri.contains("?") ? "&" : "?")
                + "code=" + java.net.URLEncoder.encode(code, StandardCharsets.UTF_8)
                + (state != null
                        ? "&state=" + java.net.URLEncoder.encode(state, StandardCharsets.UTF_8)
                        : "");
    }

    // ---------------------------------------------------------------------
    // 11. RÉPONSES JSON DE TOKEN
    // ---------------------------------------------------------------------

    private String jsonString(String value) {
        if (value == null) {
            return "null";
        }
        StringBuilder result = new StringBuilder("\"");
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> result.append("\\\"");
                case '\\' -> result.append("\\\\");
                case '\b' -> result.append("\\b");
                case '\f' -> result.append("\\f");
                case '\n' -> result.append("\\n");
                case '\r' -> result.append("\\r");
                case '\t' -> result.append("\\t");
                default -> {
                    if (c < 0x20) {
                        result.append(String.format("\\u%04x", (int) c));
                    } else {
                        result.append(c);
                    }
                }
            }
        }
        result.append("\"");
        return result.toString();
    }

    // ---------------------------------------------------------------------
    // 12. EN-TÊTES DE SÉCURITÉ HTML
    // ---------------------------------------------------------------------

    private String renderLoginPage(
            String clientId,
            String redirectUri,
            String state,
            String nonce,
            String codeChallenge,
            String codeChallengeMethod,
            String error) {

        String safeClientId = escapeHtml(clientId);
        String safeRedirectUri = escapeHtml(redirectUri);
        String safeState = escapeHtml(state);
        String safeNonce = escapeHtml(nonce);
        String safeCodeChallenge = escapeHtml(codeChallenge);
        String safeCodeChallengeMethod = escapeHtml(codeChallengeMethod);
        String safeError = escapeHtml(error);

        return "<!DOCTYPE html>\n"
                + "<html lang=\"en\">\n"
                + "<head>\n"
                + "  <meta charset=\"UTF-8\">\n"
                + "  <meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0\">\n"
                + "  <title>Smart Building IAM - Sign In</title>\n"
                + "  <style>\n"
                + "    body { font-family: -apple-system, BlinkMacSystemFont, sans-serif; "
                + "background: #0f172a; color: #f8fafc; display: flex; justify-content: center; "
                + "align-items: center; min-height: 100vh; margin: 0; }\n"
                + "    .card { background: #1e293b; padding: 2rem; border-radius: 12px; "
                + "width: 340px; max-width: calc(100% - 48px); "
                + "box-shadow: 0 10px 25px rgba(0,0,0,0.5); }\n"
                + "    h2 { text-align: center; margin-top: 0; color: #38bdf8; }\n"
                + "    input { width: 100%; box-sizing: border-box; padding: 10px; "
                + "margin: 8px 0 16px 0; border-radius: 6px; border: 1px solid #475569; "
                + "background: #0f172a; color: #fff; }\n"
                + "    button { width: 100%; padding: 12px; background: #0284c7; color: #fff; "
                + "border: none; border-radius: 6px; font-weight: bold; cursor: pointer; }\n"
                + "    button:hover { background: #0369a1; }\n"
                + "    .error { background: #ef444433; border: 1px solid #ef4444; "
                + "color: #fca5a5; padding: 8px; border-radius: 6px; margin-bottom: 12px; "
                + "font-size: 14px; text-align: center; }\n"
                + "  </style>\n"
                + "</head>\n"
                + "<body>\n"
                + "<div class=\"card\">\n"
                + "  <h2>Smart Building IAM</h2>\n"
                + "  <p style=\"font-size:13px; color:#94a3b8; text-align:center;\">"
                + "Secure OAuth 2.0 PKCE Authentication</p>\n"
                + (error != null && !error.isBlank()
                        ? "  <div class=\"error\" role=\"alert\">" + safeError + "</div>\n"
                        : "")
                + "  <form method=\"POST\" action=\"authorize\" autocomplete=\"on\">\n"
                + "    <input type=\"hidden\" name=\"client_id\" value=\"" + safeClientId + "\">\n"
                + "    <input type=\"hidden\" name=\"redirect_uri\" value=\"" + safeRedirectUri + "\">\n"
                + "    <input type=\"hidden\" name=\"state\" value=\"" + safeState + "\">\n"
                + "    <input type=\"hidden\" name=\"nonce\" value=\"" + safeNonce + "\">\n"
                + "    <input type=\"hidden\" name=\"code_challenge\" value=\"" + safeCodeChallenge + "\">\n"
                + "    <input type=\"hidden\" name=\"code_challenge_method\" value=\"" + safeCodeChallengeMethod + "\">\n"
                + "    <label for=\"username\">Username</label>\n"
                + "    <input id=\"username\" type=\"text\" name=\"username\" autocomplete=\"username\" required autofocus>\n"
                + "    <label for=\"password\">Password</label>\n"
                + "    <input id=\"password\" type=\"password\" name=\"password\" autocomplete=\"current-password\" required>\n"
                + "    <button type=\"submit\">Sign In</button>\n"
                + "  </form>\n"
                + "</div>\n"
                + "</body>\n"
                + "</html>";
    }

    private static String escapeHtml(String value) {
        if (value == null) return "";
        return value.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#x27;");
    }

    // ---------------------------------------------------------------------
    // 13. DONNÉES DES CODES D'AUTORISATION
    // ---------------------------------------------------------------------

    private static class AuthCodeData {
        final String code;
        final String clientId;
        final String redirectUri;
        final String codeChallenge;
        final String userId;
        final String username;
        final String name;
        final String role;
        final String nonce;
        final long expiresAt;

        AuthCodeData(String code, String clientId, String redirectUri, String codeChallenge,
                     String userId, String username, String name, String role,
                     String nonce, long expiresAt) {
            this.code = code;
            this.clientId = clientId;
            this.redirectUri = redirectUri;
            this.codeChallenge = codeChallenge;
            this.userId = userId;
            this.username = username;
            this.name = name;
            this.role = role;
            this.nonce = nonce;
            this.expiresAt = expiresAt;
        }
    }

    // ---------------------------------------------------------------------
    // 14. DONNÉES DES REFRESH TOKENS
    // ---------------------------------------------------------------------

    private static class RefreshTokenData {
        final String token;
        final String userId;
        final String username;
        final String name;
        final String role;
        final String clientId;
        final long expiresAt;

        RefreshTokenData(String token, String userId, String username, String name,
                         String role, String clientId, long expiresAt) {
            this.token = token;
            this.userId = userId;
            this.username = username;
            this.name = name;
            this.role = role;
            this.clientId = clientId;
            this.expiresAt = expiresAt;
        }
    }

    // ---------------------------------------------------------------------
    // 15. TEST HELPERS
    // ---------------------------------------------------------------------

    /**
     * Pour les tests : réinitialise l'état.
     */
    void resetForTest() {
        authCodes.clear();
        refreshTokens.clear();
        loginAttempts.clear();
    }

    /**
     * Pour les tests : injection manuelle des dépendances sans CDI.
     */
    void initForTest(UserRepository userRepository, OidcKeyService keyService) {
        this.userRepository = userRepository;
        this.keyService = keyService;
        resetForTest();
    }
}