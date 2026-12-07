package com.smartbuilding.security;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jose.proc.JWSVerificationKeySelector;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.nimbusds.jwt.proc.DefaultJWTProcessor;

import java.lang.reflect.Field;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.util.Collections;
import java.util.Date;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class TokenValidatorTest {

    private static KeyPair signingKeyPair;
    private static KeyPair anotherKeyPair;

    private TokenValidator validator;

    @BeforeAll
    static void generateKeys() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        signingKeyPair = generator.generateKeyPair();
        anotherKeyPair = generator.generateKeyPair();
    }

    @BeforeEach
    void setUp() throws Exception {
        validator = new TokenValidator();

        RSAKey publicJwk = new RSAKey.Builder(
                (RSAPublicKey) signingKeyPair.getPublic())
                .keyID("test-key")
                .build();

        ImmutableJWKSet<SecurityContext> keySource =
                new ImmutableJWKSet<>(new JWKSet(publicJwk));

        JWSVerificationKeySelector<SecurityContext> selector =
                new JWSVerificationKeySelector<>(
                        JWSAlgorithm.RS256, keySource);

        DefaultJWTProcessor<SecurityContext> processor =
                new DefaultJWTProcessor<>();

        processor.setJWSKeySelector(selector);

        Field field = TokenValidator.class.getDeclaredField("jwtProcessor");
        field.setAccessible(true);
        field.set(validator, processor);
    }

    private String createToken(
            KeyPair keyPair,
            String issuer,
            String audience,
            Date expirationDate) throws Exception {

        Date now = new Date();

        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .issuer(issuer)
                .audience(Collections.singletonList(audience))
                .issueTime(new Date(now.getTime() - 60_000))
                .expirationTime(expirationDate)
                .build();

        SignedJWT jwt = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.RS256)
                        .keyID("test-key")
                        .build(),
                claims);

        jwt.sign(new RSASSASigner(
                (RSAPrivateKey) keyPair.getPrivate()));

        return jwt.serialize();
    }

    private String createValidToken() throws Exception {
        return createToken(
                signingKeyPair,
                OidcIssuerConfig.getIssuer(),
                "sbe-api",
                new Date(System.currentTimeMillis() + 60_000));
    }

    @Test
    void validTokenShouldBeAccepted() throws Exception {
        assertTrue(validator.validate(createValidToken()).isPresent());
    }

    @Test
    void invalidSignatureShouldBeRejected() throws Exception {
        String token = createToken(
                anotherKeyPair,
                OidcIssuerConfig.getIssuer(),
                "sbe-api",
                new Date(System.currentTimeMillis() + 60_000));

        assertFalse(validator.validate(token).isPresent());
    }

    @Test
    void expiredTokenShouldBeRejected() throws Exception {
        String token = createToken(
                signingKeyPair,
                OidcIssuerConfig.getIssuer(),
                "sbe-api",
                new Date(System.currentTimeMillis() - 60_000));

        assertFalse(validator.validate(token).isPresent());
    }

    @Test
    void wrongIssuerShouldBeRejected() throws Exception {
        String token = createToken(
                signingKeyPair,
                "https://wrong-issuer.example.com",
                "sbe-api",
                new Date(System.currentTimeMillis() + 60_000));

        assertFalse(validator.validate(token).isPresent());
    }

    @Test
    void wrongAudienceShouldBeRejected() throws Exception {
        String token = createToken(
                signingKeyPair,
                OidcIssuerConfig.getIssuer(),
                "another-api",
                new Date(System.currentTimeMillis() + 60_000));

        assertFalse(validator.validate(token).isPresent());
    }

    @Test
    void nullTokenShouldBeRejected() {
        assertFalse(validator.validate(null).isPresent());
    }

    @Test
    void blankTokenShouldBeRejected() {
        assertFalse(validator.validate("   ").isPresent());
    }
}
