package com.smartbuilding.iam.controllers;

import com.smartbuilding.entities.User;
import com.smartbuilding.repositories.UserRepository;
import com.smartbuilding.security.OidcIssuerConfig;
import com.smartbuilding.security.PasswordUtil;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Business logic for authentication operations.
 * Extracted from AuthResource to follow BCE package structure.
 */
@ApplicationScoped
public class AuthService {

    private static final Logger LOG = Logger.getLogger(AuthService.class.getName());

    private static final int MAX_LOGIN_ATTEMPTS = 5;
    private static final long LOGIN_WINDOW_MS = 60_000L;
    private static final int MAX_USERNAME_LENGTH = 128;
    private static final int MAX_PASSWORD_LENGTH = 1024;

    /*
     * Protection contre les tentatives répétées de connexion.
     *
     * Attention : cette limitation est conservée en mémoire.
     * Elle ne remplace pas une limitation centralisée si plusieurs
     * instances de l'application sont déployées.
     */
    private static final ConcurrentHashMap<String, LoginAttempt> LOGIN_ATTEMPTS = new ConcurrentHashMap<>();

    @Inject
    private UserRepository userRepository;

    @Inject
    private OidcKeyService keyService;

    /**
     * Result of an authentication attempt.
     */
    public sealed interface AuthResult permits AuthResult.Success, AuthResult.InvalidRequest, AuthResult.InvalidCredentials, AuthResult.RateLimited, AuthResult.ServerError {
        /** Authentication successful with token data. */
        record Success(String token, String tokenType, String role, String name, long expiresAt) implements AuthResult {}

        /** Invalid request (missing body, missing fields, empty, too long). */
        record InvalidRequest(String message) implements AuthResult {}

        /** Invalid credentials (user not found or wrong password). */
        record InvalidCredentials() implements AuthResult {}

        /** Rate limited (too many attempts). */
        record RateLimited() implements AuthResult {}

        /** Server error (token generation failed, incomplete user data, exception). */
        record ServerError(String message) implements AuthResult {}
    }

    /**
     * Authentifie un utilisateur et génère un token JWT RS256.
     *
     * @param username nom d'utilisateur
     * @param password mot de passe en clair
     * @return AuthResult indiquant le résultat de l'authentification
     */
    public AuthResult authenticate(String username, String password) {
        // 1. Validation des entrées
        if (username == null || password == null) {
            return new AuthResult.InvalidRequest("Corps de la requête manquant.");
        }

        username = username.trim();

        if (username.isEmpty()
                || password.isEmpty()
                || username.length() > MAX_USERNAME_LENGTH
                || password.length() > MAX_PASSWORD_LENGTH) {
            return new AuthResult.InvalidRequest("Identifiants invalides.");
        }

        // 2. Clé normalisée pour la limitation des tentatives
        String attemptKey = username.toLowerCase(Locale.ROOT);

        // 3. Vérification de la limitation des tentatives
        if (isRateLimited(attemptKey)) {
            return new AuthResult.RateLimited();
        }

        // 4. Recherche de l'utilisateur et vérification du mot de passe
        try {
            Optional<User> optUser = userRepository.findByUsername(username);

            if (optUser.isEmpty()) {
                registerFailedAttempt(attemptKey);
                return new AuthResult.InvalidCredentials();
            }

            User user = optUser.get();
            String passwordHash = user.getPasswordHash();

            if (passwordHash == null
                    || passwordHash.isBlank()
                    || !PasswordUtil.verifyPassword(password, passwordHash)) {
                registerFailedAttempt(attemptKey);
                return new AuthResult.InvalidCredentials();
            }

            // 5. Vérification des informations nécessaires à la création du token
            if (user.getId() == null
                    || user.getUsername() == null
                    || user.getRole() == null
                    || user.getName() == null) {
                LOG.severe("Compte utilisateur incomplet.");
                return new AuthResult.ServerError("Impossible de finaliser l'authentification.");
            }

            // 6. Réinitialisation du compteur après authentification réussie
            LOGIN_ATTEMPTS.remove(attemptKey);

            // 7. Génération du JWT signé en RS256
            String issuer = OidcIssuerConfig.getIssuer();
            String token = keyService.generateAccessToken(
                    issuer,
                    user.getId(),
                    user.getUsername(),
                    user.getName(),
                    user.getRole()
            );

            if (token == null || token.isBlank()) {
                throw new IllegalStateException(
                        "Le service de génération du token a retourné une valeur vide."
                );
            }

            // 8. Durée de validité annoncée : 15 minutes
            long expiresAt = System.currentTimeMillis() + (15 * 60 * 1000L);

            // 9. Réponse sans informations sensibles
            return new AuthResult.Success(token, "Bearer", user.getRole(), user.getName(), expiresAt);

        } catch (Exception e) {
            LOG.log(Level.SEVERE, "Échec du traitement de l'authentification.", e);
            return new AuthResult.ServerError("Une erreur interne est survenue.");
        }
    }

    /**
     * Vérifie si l'utilisateur a atteint la limite de tentatives.
     */
    boolean isRateLimited(String username) {
        LoginAttempt attempt = LOGIN_ATTEMPTS.get(username);
        if (attempt == null) {
            return false;
        }
        long now = System.currentTimeMillis();
        if (now - attempt.windowStart >= LOGIN_WINDOW_MS) {
            LOGIN_ATTEMPTS.remove(username, attempt);
            return false;
        }
        return attempt.failures >= MAX_LOGIN_ATTEMPTS;
    }

    /**
     * Enregistre un échec de connexion.
     */
    void registerFailedAttempt(String username) {
        long now = System.currentTimeMillis();
        LOGIN_ATTEMPTS.compute(username, (key, current) -> {
            if (current == null || now - current.windowStart >= LOGIN_WINDOW_MS) {
                return new LoginAttempt(now, 1);
            }
            return new LoginAttempt(current.windowStart, current.failures + 1);
        });
    }

    /**
     * État des tentatives de connexion.
     * Package-private for testing.
     */
    static final class LoginAttempt {
        private final long windowStart;
        private final int failures;

        private LoginAttempt(long windowStart, int failures) {
            this.windowStart = windowStart;
            this.failures = failures;
        }
    }

    /**
     * Pour les tests : réinitialise l'état des tentatives.
     */
    void resetLoginAttemptsForTest() {
        LOGIN_ATTEMPTS.clear();
    }

    /**
     * Pour les tests : injection manuelle des dépendances sans CDI.
     */
    void initForTest(UserRepository userRepository, OidcKeyService keyService) {
        this.userRepository = userRepository;
        this.keyService = keyService;
        resetLoginAttemptsForTest();
    }
}