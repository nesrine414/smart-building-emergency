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
    public void testAuthenticate_Success_ReturnsSuccessResult() {
        AuthService.AuthResult result = authService.authenticate("occupant", "occupant123");

        assertInstanceOf(AuthService.AuthResult.Success.class, result);
        AuthService.AuthResult.Success success = (AuthService.AuthResult.Success) result;
        assertNotNull(success.token());
        assertEquals("Bearer", success.tokenType());
        assertEquals("OCCUPANT", success.role());
        assertEquals("Test Occupant", success.name());
        assertTrue(success.expiresAt() > System.currentTimeMillis());
    }

    @Test
    public void testAuthenticate_InvalidCredentials_ReturnsInvalidCredentials() {
        AuthService.AuthResult result = authService.authenticate("occupant", "wrongpassword");

        assertInstanceOf(AuthService.AuthResult.InvalidCredentials.class, result);
    }

    @Test
    public void testAuthenticate_UserNotFound_ReturnsInvalidCredentials() {
        AuthService.AuthResult result = authService.authenticate("nonexistent", "password");

        assertInstanceOf(AuthService.AuthResult.InvalidCredentials.class, result);
    }

    @Test
    public void testAuthenticate_NullUsername_ReturnsInvalidRequest() {
        AuthService.AuthResult result = authService.authenticate(null, "password");

        assertInstanceOf(AuthService.AuthResult.InvalidRequest.class, result);
        AuthService.AuthResult.InvalidRequest ir = (AuthService.AuthResult.InvalidRequest) result;
        assertNotNull(ir.message());
    }

    @Test
    public void testAuthenticate_NullPassword_ReturnsInvalidRequest() {
        AuthService.AuthResult result = authService.authenticate("occupant", null);

        assertInstanceOf(AuthService.AuthResult.InvalidRequest.class, result);
    }

    @Test
    public void testAuthenticate_EmptyUsername_ReturnsInvalidRequest() {
        AuthService.AuthResult result = authService.authenticate("", "password");

        assertInstanceOf(AuthService.AuthResult.InvalidRequest.class, result);
    }

    @Test
    public void testAuthenticate_EmptyPassword_ReturnsInvalidRequest() {
        AuthService.AuthResult result = authService.authenticate("occupant", "");

        assertInstanceOf(AuthService.AuthResult.InvalidRequest.class, result);
    }

    @Test
    public void testAuthenticate_UsernameTooLong_ReturnsInvalidRequest() {
        String longUsername = "a".repeat(129);
        AuthService.AuthResult result = authService.authenticate(longUsername, "password");

        assertInstanceOf(AuthService.AuthResult.InvalidRequest.class, result);
    }

    @Test
    public void testAuthenticate_PasswordTooLong_ReturnsInvalidRequest() {
        String longPassword = "a".repeat(1025);
        AuthService.AuthResult result = authService.authenticate("occupant", longPassword);

        assertInstanceOf(AuthService.AuthResult.InvalidRequest.class, result);
    }

    @Test
    public void testAuthenticate_RateLimiting_BlocksAfterMaxAttempts() {
        // 5 échecs
        for (int i = 0; i < 5; i++) {
            AuthService.AuthResult result = authService.authenticate("occupant", "wrongpassword");
            assertInstanceOf(AuthService.AuthResult.InvalidCredentials.class, result);
        }

        // 6e tentative : rate limited
        AuthService.AuthResult result = authService.authenticate("occupant", "wrongpassword");
        assertInstanceOf(AuthService.AuthResult.RateLimited.class, result);
    }

    @Test
    public void testAuthenticate_SuccessResetsRateLimit() {
        // 4 échecs
        for (int i = 0; i < 4; i++) {
            authService.authenticate("occupant", "wrongpassword");
        }

        // Succès : remet le compteur à zéro
        AuthService.AuthResult result = authService.authenticate("occupant", "occupant123");
        assertInstanceOf(AuthService.AuthResult.Success.class, result);

        // Nouvelle tentative avec mauvais mot de passe : compteur repart de 1
        result = authService.authenticate("occupant", "wrongpassword");
        assertInstanceOf(AuthService.AuthResult.InvalidCredentials.class, result); // pas rate limited
    }

    @Test
    public void testAuthenticate_CaseInsensitiveRateLimiting() {
        // Échecs avec majuscules
        for (int i = 0; i < 5; i++) {
            authService.authenticate("OCCUPANT", "wrongpassword");
        }

        // Tentative en minuscules : doit être bloquée
        AuthService.AuthResult result = authService.authenticate("occupant", "wrongpassword");
        assertInstanceOf(AuthService.AuthResult.RateLimited.class, result);
    }
}