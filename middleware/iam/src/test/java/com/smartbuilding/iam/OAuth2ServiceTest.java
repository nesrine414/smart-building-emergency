package com.smartbuilding.iam;

import com.smartbuilding.iam.controllers.OAuth2Service;
import com.smartbuilding.iam.controllers.OidcKeyService;
import com.smartbuilding.entities.User;
import com.smartbuilding.repositories.UserRepository;
import com.smartbuilding.security.PasswordUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.lang.reflect.Field;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;

public class OAuth2ServiceTest {

    private OAuth2Service oauth2Service;
    private OidcKeyService keyService;
    private UserRepository userRepository;

    private final String codeVerifier = "mon-super-code-verifier-secret-tres-long-et-securise-123456789";
    private String codeChallenge;

    @BeforeEach
    public void setUp() throws Exception {
        // 1. Initialiser le service de clés avec une paire RSA temporaire de test
        keyService = new OidcKeyService();
        initializeTestKeyService();

        // 2. Mocker le UserRepository avec un utilisateur de test
        userRepository = Mockito.mock(UserRepository.class);
        User testUser = new User(
                "user-123",
                "occupant",
                PasswordUtil.hashPassword("occupant123"),
                "OCCUPANT",
                "Test Occupant"
        );
        when(userRepository.findByUsername("occupant")).thenReturn(Optional.of(testUser));
        when(userRepository.findByUsername("admin")).thenReturn(Optional.of(
                new User("admin-123", "admin", PasswordUtil.hashPassword("admin123"), "ADMIN", "Admin User")
        ));

        // 3. Instancier OAuth2Service et injecter les dépendances
        oauth2Service = new OAuth2Service();
        injectField(oauth2Service, "keyService", keyService);
        injectField(oauth2Service, "userRepository", userRepository);
        invokePrivateMethod(oauth2Service, "resetForTest");

        // 4. Calculer le code_challenge attendu
        java.security.MessageDigest sha256 = java.security.MessageDigest.getInstance("SHA-256");
        byte[] hash = sha256.digest(codeVerifier.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        codeChallenge = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(hash);
    }

    private void injectField(Object target, String fieldName, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(fieldName);
        field.setAccessible(true);
        field.set(target, value);
    }

    private void invokePrivateMethod(Object target, String methodName) throws Exception {
        java.lang.reflect.Method method = target.getClass().getDeclaredMethod(methodName);
        method.setAccessible(true);
        method.invoke(target);
    }

    private void initializeTestKeyService() throws Exception {
        java.security.KeyPairGenerator generator = java.security.KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        java.security.KeyPair pair = generator.generateKeyPair();

        java.security.interfaces.RSAPrivateKey privateKey = (java.security.interfaces.RSAPrivateKey) pair.getPrivate();
        java.security.interfaces.RSAPublicKey publicKey = (java.security.interfaces.RSAPublicKey) pair.getPublic();

        java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
        byte[] hash = digest.digest(publicKey.getEncoded());

        StringBuilder hex = new StringBuilder();
        for (byte b : hash) {
            hex.append(String.format("%02x", b & 0xff));
        }
        String keyId = hex.toString();

        com.nimbusds.jose.jwk.RSAKey rsaJWK = new com.nimbusds.jose.jwk.RSAKey.Builder(publicKey)
                .keyUse(com.nimbusds.jose.jwk.KeyUse.SIGNATURE)
                .algorithm(com.nimbusds.jose.JWSAlgorithm.RS256)
                .keyID(keyId)
                .build();

        String jwksJson = new com.nimbusds.jose.jwk.JWKSet(rsaJWK).toString();

        injectField(keyService, "privateKey", privateKey);
        injectField(keyService, "publicKey", publicKey);
        injectField(keyService, "keyId", keyId);
        injectField(keyService, "jwksJson", jwksJson);
    }

    // ========== OpenID Connect Discovery ==========

    @Test
    public void testOpenIdConfig_ReturnsValidJson() {
        OAuth2Service.OpenIdConfig config = oauth2Service.getOpenIdConfig();

        assertNotNull(config.json());
        assertTrue(config.json().contains("issuer"));
        assertTrue(config.json().contains("authorization_endpoint"));
        assertTrue(config.json().contains("token_endpoint"));
        assertTrue(config.json().contains("jwks_uri"));
        assertTrue(config.json().contains("revocation_endpoint"));
        assertTrue(config.json().contains("RS256"));
        assertTrue(config.json().contains("S256"));
    }

    // ========== JWKS ==========

    @Test
    public void testJwks_ReturnsValidJson() {
        OAuth2Service.JwksResult jwks = oauth2Service.getJwks();

        assertNotNull(jwks.json());
        assertTrue(jwks.json().contains("keys"));
        assertTrue(jwks.json().contains("RSA"));
        assertTrue(jwks.json().contains("RS256"));
    }

    // ========== Authorize GET ==========

    @Test
    public void testAuthorizeGet_ValidParams_ReturnsLoginPage() {
        OAuth2Service.AuthorizeGetResult result = oauth2Service.authorizeGet(
                "code", "sbe-front", "https://www.sbe-team.me/callback",
                "openid", "state123", "nonce123", codeChallenge, "S256");

        assertInstanceOf(OAuth2Service.AuthorizeGetResult.LoginPage.class, result);
        OAuth2Service.AuthorizeGetResult.LoginPage page = (OAuth2Service.AuthorizeGetResult.LoginPage) result;
        assertTrue(page.html().contains("Smart Building IAM"));
        assertTrue(page.html().contains("sbe-front"));
    }

    @Test
    public void testAuthorizeGet_UnknownClient_ReturnsError() {
        OAuth2Service.AuthorizeGetResult result = oauth2Service.authorizeGet(
                "code", "unknown-client", "https://www.sbe-team.me/callback",
                "openid", "state123", "nonce123", codeChallenge, "S256");

        assertInstanceOf(OAuth2Service.AuthorizeGetResult.InvalidClient.class, result);
    }

    @Test
    public void testAuthorizeGet_InvalidRedirectUri_ReturnsError() {
        OAuth2Service.AuthorizeGetResult result = oauth2Service.authorizeGet(
                "code", "sbe-front", "http://evil.com/callback",
                "openid", "state123", "nonce123", codeChallenge, "S256");

        assertInstanceOf(OAuth2Service.AuthorizeGetResult.InvalidRedirectUri.class, result);
    }

    @Test
    public void testAuthorizeGet_UnsupportedResponseType_ReturnsErrorRedirect() {
        OAuth2Service.AuthorizeGetResult result = oauth2Service.authorizeGet(
                "token", "sbe-front", "https://www.sbe-team.me/callback",
                "openid", "state123", "nonce123", codeChallenge, "S256");

        assertInstanceOf(OAuth2Service.AuthorizeGetResult.UnsupportedResponseType.class, result);
    }

    @Test
    public void testAuthorizeGet_InvalidPkceChallenge_ReturnsErrorRedirect() {
        OAuth2Service.AuthorizeGetResult result = oauth2Service.authorizeGet(
                "code", "sbe-front", "https://www.sbe-team.me/callback",
                "openid", "state123", "nonce123", "invalid-challenge", "S256");

        assertInstanceOf(OAuth2Service.AuthorizeGetResult.InvalidPkceChallenge.class, result);
    }

    @Test
    public void testAuthorizeGet_MissingPkceMethod_ReturnsErrorRedirect() {
        OAuth2Service.AuthorizeGetResult result = oauth2Service.authorizeGet(
                "code", "sbe-front", "https://www.sbe-team.me/callback",
                "openid", "state123", "nonce123", codeChallenge, "plain");

        assertInstanceOf(OAuth2Service.AuthorizeGetResult.InvalidPkceChallenge.class, result);
    }

    // ========== Process Login (POST authorize) ==========

    @Test
    public void testProcessLogin_ValidCredentials_ReturnsRedirectWithCode() {
        OAuth2Service.ProcessLoginResult result = oauth2Service.processLogin(
                "occupant", "occupant123", "sbe-front",
                "https://www.sbe-team.me/callback", "state123", "nonce123",
                codeChallenge, "S256");

        assertInstanceOf(OAuth2Service.ProcessLoginResult.RedirectWithCode.class, result);
        OAuth2Service.ProcessLoginResult.RedirectWithCode redirect = (OAuth2Service.ProcessLoginResult.RedirectWithCode) result;
        assertTrue(redirect.targetUri().contains("code="));
        assertTrue(redirect.targetUri().contains("state=state123"));
    }

    @Test
    public void testProcessLogin_InvalidCredentials_ReturnsErrorHtml() {
        OAuth2Service.ProcessLoginResult result = oauth2Service.processLogin(
                "occupant", "wrongpassword", "sbe-front",
                "https://www.sbe-team.me/callback", "state123", "nonce123",
                codeChallenge, "S256");

        assertInstanceOf(OAuth2Service.ProcessLoginResult.InvalidCredentials.class, result);
    }

    @Test
    public void testProcessLogin_UnknownUser_ReturnsErrorHtml() {
        OAuth2Service.ProcessLoginResult result = oauth2Service.processLogin(
                "nonexistent", "password", "sbe-front",
                "https://www.sbe-team.me/callback", "state123", "nonce123",
                codeChallenge, "S256");

        assertInstanceOf(OAuth2Service.ProcessLoginResult.InvalidCredentials.class, result);
    }

    @Test
    public void testProcessLogin_UnknownClient_ReturnsError() {
        OAuth2Service.ProcessLoginResult result = oauth2Service.processLogin(
                "occupant", "occupant123", "unknown",
                "https://www.sbe-team.me/callback", "state123", "nonce123",
                codeChallenge, "S256");

        assertInstanceOf(OAuth2Service.ProcessLoginResult.InvalidClient.class, result);
    }

    @Test
    public void testProcessLogin_InvalidRedirectUri_ReturnsError() {
        OAuth2Service.ProcessLoginResult result = oauth2Service.processLogin(
                "occupant", "occupant123", "sbe-front",
                "http://evil.com/callback", "state123", "nonce123",
                codeChallenge, "S256");

        assertInstanceOf(OAuth2Service.ProcessLoginResult.InvalidRedirectUri.class, result);
    }

    @Test
    public void testProcessLogin_MissingStateOrNonce_ReturnsError() {
        OAuth2Service.ProcessLoginResult result = oauth2Service.processLogin(
                "occupant", "occupant123", "sbe-front",
                "https://www.sbe-team.me/callback", "", "nonce123",
                codeChallenge, "S256");

        assertInstanceOf(OAuth2Service.ProcessLoginResult.MissingStateOrNonce.class, result);
    }

    @Test
    public void testProcessLogin_RateLimited_AfterMaxAttempts() {
        // 5 échecs
        for (int i = 0; i < 5; i++) {
            OAuth2Service.ProcessLoginResult result = oauth2Service.processLogin(
                    "occupant", "wrongpassword", "sbe-front",
                    "https://www.sbe-team.me/callback", "state123", "nonce123",
                    codeChallenge, "S256");
            assertInstanceOf(OAuth2Service.ProcessLoginResult.InvalidCredentials.class, result);
        }

        // 6e tentative : rate limited
        OAuth2Service.ProcessLoginResult result = oauth2Service.processLogin(
                "occupant", "wrongpassword", "sbe-front",
                "https://www.sbe-team.me/callback", "state123", "nonce123",
                codeChallenge, "S256");

        assertInstanceOf(OAuth2Service.ProcessLoginResult.RateLimited.class, result);
    }

    @Test
    public void testProcessLogin_SuccessResetsRateLimit() {
        // 4 échecs
        for (int i = 0; i < 4; i++) {
            oauth2Service.processLogin("occupant", "wrongpassword", "sbe-front",
                    "https://www.sbe-team.me/callback", "state123", "nonce123", codeChallenge, "S256");
        }

        // Succès : remet le compteur à zéro
        OAuth2Service.ProcessLoginResult result = oauth2Service.processLogin(
                "occupant", "occupant123", "sbe-front",
                "https://www.sbe-team.me/callback", "state123", "nonce123",
                codeChallenge, "S256");
        assertInstanceOf(OAuth2Service.ProcessLoginResult.RedirectWithCode.class, result);

        // Nouvelle tentative avec mauvais mot de passe : pas rate limited
        result = oauth2Service.processLogin(
                "occupant", "wrongpassword", "sbe-front",
                "https://www.sbe-team.me/callback", "state123", "nonce123",
                codeChallenge, "S256");
        assertInstanceOf(OAuth2Service.ProcessLoginResult.InvalidCredentials.class, result);
    }

    @Test
    public void testProcessLogin_CaseInsensitiveRateLimiting() {
        for (int i = 0; i < 5; i++) {
            oauth2Service.processLogin("OCCUPANT", "wrongpassword", "sbe-front",
                    "https://www.sbe-team.me/callback", "state123", "nonce123", codeChallenge, "S256");
        }

        OAuth2Service.ProcessLoginResult result = oauth2Service.processLogin(
                "occupant", "wrongpassword", "sbe-front",
                "https://www.sbe-team.me/callback", "state123", "nonce123",
                codeChallenge, "S256");
        assertInstanceOf(OAuth2Service.ProcessLoginResult.RateLimited.class, result);
    }

    @Test
    public void testProcessLogin_AdminClientRequiresAdminRole() {
        // Create admin user
        // Test with sbe-front (should work)
        OAuth2Service.ProcessLoginResult result = oauth2Service.processLogin(
                "admin", "admin123", "sbe-front",
                "https://www.sbe-team.me/callback", "state123", "nonce123",
                codeChallenge, "S256");
        assertInstanceOf(OAuth2Service.ProcessLoginResult.RedirectWithCode.class, result);

        // Test with sbe-admin (should work for admin)
        result = oauth2Service.processLogin(
                "admin", "admin123", "sbe-admin",
                "https://admin.sbe-team.me/callback", "state123", "nonce123",
                codeChallenge, "S256");
        assertInstanceOf(OAuth2Service.ProcessLoginResult.RedirectWithCode.class, result);

        // Test with sbe-admin but non-admin user (should fail)
        result = oauth2Service.processLogin(
                "occupant", "occupant123", "sbe-admin",
                "https://admin.sbe-team.me/callback", "state123", "nonce123",
                codeChallenge, "S256");
        assertInstanceOf(OAuth2Service.ProcessLoginResult.AccessDenied.class, result);
    }

    // ========== Token Endpoint ==========

    private String getValidAuthCode() {
        OAuth2Service.ProcessLoginResult result = oauth2Service.processLogin(
                "occupant", "occupant123", "sbe-front",
                "https://www.sbe-team.me/callback", "state123", "nonce123",
                codeChallenge, "S256");

        assertInstanceOf(OAuth2Service.ProcessLoginResult.RedirectWithCode.class, result);
        String targetUri = ((OAuth2Service.ProcessLoginResult.RedirectWithCode) result).targetUri();

        // Extract code from redirect URI
        String query;
        try {
            query = new java.net.URI(targetUri).getQuery();
        } catch (java.net.URISyntaxException e) {
            throw new RuntimeException(e);
        }
        for (String param : query.split("&")) {
            if (param.startsWith("code=")) {
                return param.substring(5);
            }
        }
        fail("Code not found in redirect URI");
        return null;
    }

    @Test
    public void testExchangeToken_AuthorizationCode_Success() {
        String code = getValidAuthCode();

        OAuth2Service.TokenResult result = oauth2Service.exchangeToken(
                "authorization_code", code,
                "https://www.sbe-team.me/callback", "sbe-front",
                codeVerifier, null, "http://localhost:8081/iam/api/");

        assertInstanceOf(OAuth2Service.TokenResult.TokenResponse.class, result);
        String json = ((OAuth2Service.TokenResult.TokenResponse) result).json();
        assertTrue(json.contains("access_token"));
        assertTrue(json.contains("id_token"));
        assertTrue(json.contains("refresh_token"));
        assertTrue(json.contains("Bearer"));
    }

    @Test
    public void testExchangeToken_InvalidCodeVerifier_Fails() {
        String code = getValidAuthCode();

        OAuth2Service.TokenResult result = oauth2Service.exchangeToken(
                "authorization_code", code,
                "https://www.sbe-team.me/callback", "sbe-front",
                "wrong-verifier", null, "http://localhost:8081/iam/api/");

        assertInstanceOf(OAuth2Service.TokenResult.InvalidGrant.class, result);
    }

    @Test
    public void testExchangeToken_ReusedCode_Fails() {
        String code = getValidAuthCode();

        // First exchange succeeds
        OAuth2Service.TokenResult result1 = oauth2Service.exchangeToken(
                "authorization_code", code,
                "https://www.sbe-team.me/callback", "sbe-front",
                codeVerifier, null, "http://localhost:8081/iam/api/");
        assertInstanceOf(OAuth2Service.TokenResult.TokenResponse.class, result1);

        // Second exchange fails
        OAuth2Service.TokenResult result2 = oauth2Service.exchangeToken(
                "authorization_code", code,
                "https://www.sbe-team.me/callback", "sbe-front",
                codeVerifier, null, "http://localhost:8081/iam/api/");
        assertInstanceOf(OAuth2Service.TokenResult.InvalidGrant.class, result2);
    }

    @Test
    public void testExchangeToken_WrongRedirectUri_Fails() {
        String code = getValidAuthCode();

        OAuth2Service.TokenResult result = oauth2Service.exchangeToken(
                "authorization_code", code,
                "http://evil.com/callback", "sbe-front",
                codeVerifier, null, "http://localhost:8081/iam/api/");

        assertInstanceOf(OAuth2Service.TokenResult.InvalidGrant.class, result);
    }

    @Test
    public void testExchangeToken_RefreshToken_Success() {
        // First get auth code and exchange for tokens
        String code = getValidAuthCode();
        OAuth2Service.TokenResult tokenResult = oauth2Service.exchangeToken(
                "authorization_code", code,
                "https://www.sbe-team.me/callback", "sbe-front",
                codeVerifier, null, "http://localhost:8081/iam/api/");

        assertInstanceOf(OAuth2Service.TokenResult.TokenResponse.class, tokenResult);
        String json = ((OAuth2Service.TokenResult.TokenResponse) tokenResult).json();

        // Extract refresh token from JSON
        String refreshToken = extractJsonValue(json, "refresh_token");

        // Now use refresh token
        OAuth2Service.TokenResult refreshResult = oauth2Service.exchangeToken(
                "refresh_token", null,
                null, "sbe-front",
                null, refreshToken, "http://localhost:8081/iam/api/");

        assertInstanceOf(OAuth2Service.TokenResult.TokenResponse.class, refreshResult);
        String refreshJson = ((OAuth2Service.TokenResult.TokenResponse) refreshResult).json();
        assertTrue(refreshJson.contains("access_token"));
        assertTrue(refreshJson.contains("refresh_token"));
        // New refresh token should be different (rotation)
        String newRefreshToken = extractJsonValue(refreshJson, "refresh_token");
        assertNotEquals(refreshToken, newRefreshToken);
    }

    @Test
    public void testExchangeToken_ReusedRefreshToken_Fails() {
        String code = getValidAuthCode();
        OAuth2Service.TokenResult tokenResult = oauth2Service.exchangeToken(
                "authorization_code", code,
                "https://www.sbe-team.me/callback", "sbe-front",
                codeVerifier, null, "http://localhost:8081/iam/api/");

        String json = ((OAuth2Service.TokenResult.TokenResponse) tokenResult).json();
        String refreshToken = extractJsonValue(json, "refresh_token");

        // First refresh succeeds
        OAuth2Service.TokenResult result1 = oauth2Service.exchangeToken(
                "refresh_token", null, null, "sbe-front", null, refreshToken, "http://localhost:8081/iam/api/");
        assertInstanceOf(OAuth2Service.TokenResult.TokenResponse.class, result1);

        // Second refresh fails (rotation)
        OAuth2Service.TokenResult result2 = oauth2Service.exchangeToken(
                "refresh_token", null, null, "sbe-front", null, refreshToken, "http://localhost:8081/iam/api/");
        assertInstanceOf(OAuth2Service.TokenResult.InvalidGrant.class, result2);
    }

    @Test
    public void testExchangeToken_WrongClient_Fails() {
        String code = getValidAuthCode();
        OAuth2Service.TokenResult tokenResult = oauth2Service.exchangeToken(
                "authorization_code", code,
                "https://www.sbe-team.me/callback", "sbe-front",
                codeVerifier, null, "http://localhost:8081/iam/api/");

        String json = ((OAuth2Service.TokenResult.TokenResponse) tokenResult).json();
        String refreshToken = extractJsonValue(json, "refresh_token");

        // Try with wrong client
        OAuth2Service.TokenResult result = oauth2Service.exchangeToken(
                "refresh_token", null, null, "sbe-admin", null, refreshToken, "http://localhost:8081/iam/api/");

        assertInstanceOf(OAuth2Service.TokenResult.InvalidGrant.class, result);
    }

    @Test
    public void testExchangeToken_UnknownGrantType_Fails() {
        OAuth2Service.TokenResult result = oauth2Service.exchangeToken(
                "password", null, null, "sbe-front", null, null, "http://localhost:8081/iam/api/");

        assertInstanceOf(OAuth2Service.TokenResult.UnsupportedGrantType.class, result);
    }

    // ========== Revoke ==========

    @Test
    public void testRevokeToken_ValidToken_RemovesToken() {
        String code = getValidAuthCode();
        OAuth2Service.TokenResult tokenResult = oauth2Service.exchangeToken(
                "authorization_code", code,
                "https://www.sbe-team.me/callback", "sbe-front",
                codeVerifier, null, "http://localhost:8081/iam/api/");

        String json = ((OAuth2Service.TokenResult.TokenResponse) tokenResult).json();
        String refreshToken = extractJsonValue(json, "refresh_token");

        // Revoke should succeed
        OAuth2Service.RevokeResult result = oauth2Service.revokeToken(refreshToken, "sbe-front");
        assertTrue(result.success());

        // Token should no longer work for refresh
        OAuth2Service.TokenResult result2 = oauth2Service.exchangeToken(
                "refresh_token", null, null, "sbe-front", null, refreshToken, "http://localhost:8081/iam/api/");
        assertInstanceOf(OAuth2Service.TokenResult.InvalidGrant.class, result2);
    }

    @Test
    public void testRevokeToken_UnknownToken_ReturnsSuccess() {
        // RFC 7009: return 200 even for unknown token
        OAuth2Service.RevokeResult result = oauth2Service.revokeToken("unknown-token", "sbe-front");
        assertTrue(result.success());
    }

    @Test
    public void testRevokeToken_WrongClient_DoesNotRevoke() {
        String code = getValidAuthCode();
        OAuth2Service.TokenResult tokenResult = oauth2Service.exchangeToken(
                "authorization_code", code,
                "https://www.sbe-team.me/callback", "sbe-front",
                codeVerifier, null, "http://localhost:8081/iam/api/");

        String json = ((OAuth2Service.TokenResult.TokenResponse) tokenResult).json();
        String refreshToken = extractJsonValue(json, "refresh_token");

        // Try to revoke with wrong client
        OAuth2Service.RevokeResult result = oauth2Service.revokeToken(refreshToken, "sbe-admin");
        assertTrue(result.success()); // Still returns success per RFC 7009

        // Token should still work
        OAuth2Service.TokenResult result2 = oauth2Service.exchangeToken(
                "refresh_token", null, null, "sbe-front", null, refreshToken, "http://localhost:8081/iam/api/");
        assertInstanceOf(OAuth2Service.TokenResult.TokenResponse.class, result2);
    }

    // ========== Dev Redirect URIs ==========

    @Test
    public void testDevRedirectUris_ParsesCorrectly() {
        String value = "sbe-front=http://127.0.0.1:4200/callback,sbe-admin=http://127.0.0.1:4201/callback";
        java.util.Set<String> uris = OAuth2Service.devRedirectUris(value);

        assertEquals(2, uris.size());
        assertTrue(uris.contains("sbe-front=http://127.0.0.1:4200/callback"));
        assertTrue(uris.contains("sbe-admin=http://127.0.0.1:4201/callback"));
    }

    @Test
    public void testDevRedirectUris_RejectsInvalidFormat() {
        java.util.Set<String> uris = OAuth2Service.devRedirectUris("invalid-format");
        assertTrue(uris.isEmpty());
    }

    @Test
    public void testDevRedirectUris_RejectsNonLocalhost() {
        java.util.Set<String> uris = OAuth2Service.devRedirectUris("sbe-front=https://evil.com/callback");
        assertTrue(uris.isEmpty());
    }

    @Test
    public void testDevRedirectUris_RejectsUnknownClient() {
        java.util.Set<String> uris = OAuth2Service.devRedirectUris("unknown=http://127.0.0.1:4200/callback");
        assertTrue(uris.isEmpty());
    }

    // ========== PKCE Validation ==========

    @Test
    public void testVerifyPkce_ValidCodeVerifier_ReturnsTrue() {
        boolean result = invokePrivateMethod(oauth2Service, "verifyPkce", codeVerifier, codeChallenge);
        assertTrue(result);
    }

    @Test
    public void testVerifyPkce_InvalidCodeVerifier_ReturnsFalse() {
        boolean result = invokePrivateMethod(oauth2Service, "verifyPkce", "wrong-verifier", codeChallenge);
        assertFalse(result);
    }

    @Test
    public void testIsValidPkceChallenge_ValidS256_ReturnsTrue() {
        boolean result = invokePrivateMethod(oauth2Service, "isValidPkceChallenge", codeChallenge, "S256");
        assertTrue(result);
    }

    @Test
    public void testIsValidPkceChallenge_InvalidMethod_ReturnsFalse() {
        boolean result = invokePrivateMethod(oauth2Service, "isValidPkceChallenge", codeChallenge, "plain");
        assertFalse(result);
    }

    @Test
    public void testIsValidPkceChallenge_InvalidLength_ReturnsFalse() {
        boolean result = invokePrivateMethod(oauth2Service, "isValidPkceChallenge", "short", "S256");
        assertFalse(result);
    }

    // ========== Redirect URI Validation ==========

    @Test
    public void testIsAllowedRedirectUri_ProductionUris_Allowed() {
        boolean result = invokePrivateMethod(oauth2Service, "isAllowedRedirectUri",
                "sbe-front", "https://www.sbe-team.me/callback");
        assertTrue(result);

        result = invokePrivateMethod(oauth2Service, "isAllowedRedirectUri",
                "sbe-admin", "https://admin.sbe-team.me/callback");
        assertTrue(result);
    }

    @Test
    public void testIsAllowedRedirectUri_InvalidUris_Rejected() {
        boolean result = invokePrivateMethod(oauth2Service, "isAllowedRedirectUri",
                "sbe-front", "https://evil.com/callback");
        assertFalse(result);
    }

    // ========== Helper methods ==========

    private String extractJsonValue(String json, String key) {
        String searchKey = "\"" + key + "\":\"";
        int start = json.indexOf(searchKey);
        if (start == -1) return null;
        start += searchKey.length();
        int end = json.indexOf("\"", start);
        return json.substring(start, end);
    }

    private <T> T invokePrivateMethod(Object target, String methodName, Object... args) {
        try {
            java.lang.reflect.Method[] methods = target.getClass().getDeclaredMethods();
            for (java.lang.reflect.Method method : methods) {
                if (method.getName().equals(methodName) && method.getParameterCount() == args.length) {
                    method.setAccessible(true);
                    return (T) method.invoke(target, args);
                }
            }
            throw new NoSuchMethodException(methodName);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }
}