package com.smartbuilding.iam;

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

public class AuthServiceTest {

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
        // Réinitialiser les tentatives de connexion
        invokePrivateMethod(authService, "resetLoginAttemptsForTest");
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
    public void testAuthenticate_Success_ReturnsToken() {
        Map<String, Object> result = authService.authenticate("occupant", "occupant123");

        assertNotNull(result);
        assertTrue(result.containsKey("token"));
        assertTrue(result.containsKey("tokenType"));
        assertEquals("Bearer", result.get("tokenType"));
        assertTrue(result.containsKey("role"));
        assertEquals("OCCUPANT", result.get("role"));
        assertTrue(result.containsKey("name"));
        assertEquals("Test Occupant", result.get("name"));
        assertTrue(result.containsKey("expiresAt"));
        assertTrue(((Number) result.get("expiresAt")).longValue() > System.currentTimeMillis());
    }

    @Test
    public void testAuthenticate_InvalidCredentials_ReturnsNull() {
        Map<String, Object> result = authService.authenticate("occupant", "wrongpassword");

        assertNull(result);
    }

    @Test
    public void testAuthenticate_UserNotFound_ReturnsNull() {
        Map<String, Object> result = authService.authenticate("nonexistent", "password");

        assertNull(result);
    }

    @Test
    public void testAuthenticate_NullUsername_ReturnsNull() {
        Map<String, Object> result = authService.authenticate(null, "password");

        assertNull(result);
    }

    @Test
    public void testAuthenticate_NullPassword_ReturnsNull() {
        Map<String, Object> result = authService.authenticate("occupant", null);

        assertNull(result);
    }

    @Test
    public void testAuthenticate_EmptyUsername_ReturnsNull() {
        Map<String, Object> result = authService.authenticate("", "password");

        assertNull(result);
    }

    @Test
    public void testAuthenticate_EmptyPassword_ReturnsNull() {
        Map<String, Object> result = authService.authenticate("occupant", "");

        assertNull(result);
    }

    @Test
    public void testAuthenticate_UsernameTooLong_ReturnsNull() {
        String longUsername = "a".repeat(129);
        Map<String, Object> result = authService.authenticate(longUsername, "password");

        assertNull(result);
    }

    @Test
    public void testAuthenticate_PasswordTooLong_ReturnsNull() {
        String longPassword = "a".repeat(1025);
        Map<String, Object> result = authService.authenticate("occupant", longPassword);

        assertNull(result);
    }

    @Test
    public void testAuthenticate_RateLimiting_BlocksAfterMaxAttempts() {
        // 5 échecs
        for (int i = 0; i < 5; i++) {
            Map<String, Object> result = authService.authenticate("occupant", "wrongpassword");
            assertNull(result);
        }

        // 6e tentative : rate limited
        Map<String, Object> result = authService.authenticate("occupant", "wrongpassword");
        assertNotNull(result);
        assertTrue(Boolean.TRUE.equals(result.get("rateLimited")));
    }

    @Test
    public void testAuthenticate_SuccessResetsRateLimit() {
        // 4 échecs
        for (int i = 0; i < 4; i++) {
            authService.authenticate("occupant", "wrongpassword");
        }

        // Succès : remet le compteur à zéro
        Map<String, Object> result = authService.authenticate("occupant", "occupant123");
        assertNotNull(result);
        assertTrue(result.containsKey("token"));

        // Nouvelle tentative avec mauvais mot de passe : compteur repart de 1
        result = authService.authenticate("occupant", "wrongpassword");
        assertNull(result); // pas rate limited, juste échec normal
    }

    @Test
    public void testAuthenticate_CaseInsensitiveRateLimiting() {
        // Échecs avec majuscules
        for (int i = 0; i < 5; i++) {
            authService.authenticate("OCCUPANT", "wrongpassword");
        }

        // Tentative en minuscules : doit être bloquée
        Map<String, Object> result = authService.authenticate("occupant", "wrongpassword");
        assertNotNull(result);
        assertTrue(Boolean.TRUE.equals(result.get("rateLimited")));
    }
}