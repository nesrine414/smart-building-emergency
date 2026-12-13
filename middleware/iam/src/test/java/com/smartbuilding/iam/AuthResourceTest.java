package com.smartbuilding.iam;

import com.smartbuilding.iam.boundaries.AuthResource;
import com.smartbuilding.iam.controllers.AuthService;
import com.smartbuilding.iam.controllers.OidcKeyService;
import com.smartbuilding.entities.User;
import com.smartbuilding.repositories.UserRepository;
import com.smartbuilding.security.PasswordUtil;
import jakarta.ws.rs.core.Response;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.lang.reflect.Field;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;

public class AuthResourceTest {

    private AuthResource authResource;
    private AuthService authService;
    private OidcKeyService keyService;
    private UserRepository userRepository;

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
        when(userRepository.findByUsername("admin")).thenReturn(Optional.empty());

        // 3. Instancier AuthService et injecter les dépendances
        authService = new AuthService();
        injectField(authService, "userRepository", userRepository);
        injectField(authService, "keyService", keyService);
        invokePrivateMethod(authService, "resetLoginAttemptsForTest");

        // 4. Instancier AuthResource et injecter AuthService
        authResource = new AuthResource();
        injectField(authResource, "authService", authService);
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

    @Test
    public void testLogin_Success_Returns200WithToken() {
        Response response = authResource.login(Map.of("username", "occupant", "password", "occupant123"));

        assertEquals(Response.Status.OK.getStatusCode(), response.getStatus());
        Map<?, ?> body = (Map<?, ?>) response.getEntity();
        assertNotNull(body.get("token"));
        assertEquals("Bearer", body.get("tokenType"));
        assertEquals("OCCUPANT", body.get("role"));
        assertEquals("Test Occupant", body.get("name"));
        assertNotNull(body.get("expiresAt"));
        assertEquals("no-store", response.getHeaderString("Cache-Control"));
        assertEquals("no-cache", response.getHeaderString("Pragma"));
    }

    @Test
    public void testLogin_NullBody_Returns400() {
        Response response = authResource.login(null);

        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), response.getStatus());
        Map<?, ?> body = (Map<?, ?>) response.getEntity();
        assertEquals("invalid_request", body.get("error"));
        assertEquals("Corps de la requête manquant.", body.get("message"));
    }

    @Test
    public void testLogin_MissingUsername_Returns400() {
        Response response = authResource.login(Map.of("password", "occupant123"));

        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), response.getStatus());
        Map<?, ?> body = (Map<?, ?>) response.getEntity();
        assertEquals("invalid_request", body.get("error"));
        assertEquals("username et password sont obligatoires.", body.get("message"));
    }

    @Test
    public void testLogin_MissingPassword_Returns400() {
        Response response = authResource.login(Map.of("username", "occupant"));

        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), response.getStatus());
        Map<?, ?> body = (Map<?, ?>) response.getEntity();
        assertEquals("invalid_request", body.get("error"));
        assertEquals("username et password sont obligatoires.", body.get("message"));
    }

    @Test
    public void testLogin_EmptyUsername_Returns400() {
        Response response = authResource.login(Map.of("username", "", "password", "occupant123"));

        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), response.getStatus());
        Map<?, ?> body = (Map<?, ?>) response.getEntity();
        assertEquals("invalid_request", body.get("error"));
    }

    @Test
    public void testLogin_EmptyPassword_Returns400() {
        Response response = authResource.login(Map.of("username", "occupant", "password", ""));

        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), response.getStatus());
        Map<?, ?> body = (Map<?, ?>) response.getEntity();
        assertEquals("invalid_request", body.get("error"));
    }

    @Test
    public void testLogin_UsernameTooLong_Returns400() {
        String longUsername = "a".repeat(129);
        Response response = authResource.login(Map.of("username", longUsername, "password", "occupant123"));

        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), response.getStatus());
        Map<?, ?> body = (Map<?, ?>) response.getEntity();
        assertEquals("invalid_request", body.get("error"));
    }

    @Test
    public void testLogin_PasswordTooLong_Returns400() {
        String longPassword = "a".repeat(1025);
        Response response = authResource.login(Map.of("username", "occupant", "password", longPassword));

        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), response.getStatus());
        Map<?, ?> body = (Map<?, ?>) response.getEntity();
        assertEquals("invalid_request", body.get("error"));
    }

    @Test
    public void testLogin_InvalidCredentials_Returns401() {
        Response response = authResource.login(Map.of("username", "occupant", "password", "wrongpassword"));

        assertEquals(Response.Status.UNAUTHORIZED.getStatusCode(), response.getStatus());
        Map<?, ?> body = (Map<?, ?>) response.getEntity();
        assertEquals("invalid_credentials", body.get("error"));
        assertEquals("Identifiants invalides.", body.get("message"));
    }

    @Test
    public void testLogin_UserNotFound_Returns401() {
        Response response = authResource.login(Map.of("username", "nonexistent", "password", "password"));

        assertEquals(Response.Status.UNAUTHORIZED.getStatusCode(), response.getStatus());
        Map<?, ?> body = (Map<?, ?>) response.getEntity();
        assertEquals("invalid_credentials", body.get("error"));
    }

    @Test
    public void testLogin_RateLimited_Returns429() {
        // 5 échecs
        for (int i = 0; i < 5; i++) {
            authResource.login(Map.of("username", "occupant", "password", "wrongpassword"));
        }

        // 6e tentative : rate limited
        Response response = authResource.login(Map.of("username", "occupant", "password", "wrongpassword"));

        assertEquals(Response.Status.TOO_MANY_REQUESTS.getStatusCode(), response.getStatus());
        Map<?, ?> body = (Map<?, ?>) response.getEntity();
        assertEquals("too_many_attempts", body.get("error"));
        assertEquals("Trop de tentatives. Réessayez ultérieurement.", body.get("message"));
    }

    @Test
    public void testLogin_SuccessResetsRateLimit() {
        // 4 échecs
        for (int i = 0; i < 4; i++) {
            authResource.login(Map.of("username", "occupant", "password", "wrongpassword"));
        }

        // Succès
        Response response = authResource.login(Map.of("username", "occupant", "password", "occupant123"));
        assertEquals(Response.Status.OK.getStatusCode(), response.getStatus());

        // Nouvelle tentative avec mauvais mot de passe : pas rate limited
        response = authResource.login(Map.of("username", "occupant", "password", "wrongpassword"));
        assertEquals(Response.Status.UNAUTHORIZED.getStatusCode(), response.getStatus());
    }

    @Test
    public void testLogin_CaseInsensitiveRateLimiting() {
        // Échecs avec majuscules
        for (int i = 0; i < 5; i++) {
            authResource.login(Map.of("username", "OCCUPANT", "password", "wrongpassword"));
        }

        // Tentative en minuscules : doit être bloquée
        Response response = authResource.login(Map.of("username", "occupant", "password", "wrongpassword"));

        assertEquals(Response.Status.TOO_MANY_REQUESTS.getStatusCode(), response.getStatus());
    }
}