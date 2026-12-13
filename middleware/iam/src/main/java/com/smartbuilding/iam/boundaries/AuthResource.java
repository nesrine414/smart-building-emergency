package com.smartbuilding.iam.boundaries;

import com.smartbuilding.iam.controllers.AuthService;

import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import java.util.Map;

/**
 * REST endpoint for direct authentication (legacy/compat).
 * Delegates business logic to AuthService.
 *
 * Cette route est conservée pour assurer la compatibilité
 * avec le Front Office existant pendant sa migration vers OIDC.
 *
 * À supprimer lorsque le Front Office utilisera exclusivement
 * Authorization Code Flow + PKCE.
 */
@Path("/auth")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
public class AuthResource {

    @Inject
    private AuthService authService;

    @POST
    @Path("/login")
    public Response login(Map<String, String> credentials) {
        // 1. Vérification du corps de la requête
        if (credentials == null) {
            return error(
                    Response.Status.BAD_REQUEST,
                    "invalid_request",
                    "Corps de la requête manquant."
            );
        }

        String username = credentials.get("username");
        String password = credentials.get("password");

        if (username == null || password == null) {
            return error(
                    Response.Status.BAD_REQUEST,
                    "invalid_request",
                    "username et password sont obligatoires."
            );
        }

        // 2. Délégation à AuthService
        AuthService.AuthResult authResult = authService.authenticate(username, password);

        // 3. Construction de la réponse selon le résultat
        if (authResult instanceof AuthService.AuthResult.Success success) {
            return Response.ok(
                    Map.of(
                            "token", success.token(),
                            "tokenType", success.tokenType(),
                            "role", success.role(),
                            "name", success.name(),
                            "expiresAt", success.expiresAt()
                    )
            )
                    .header("Cache-Control", "no-store")
                    .header("Pragma", "no-cache")
                    .build();
        } else if (authResult instanceof AuthService.AuthResult.InvalidRequest) {
            return error(
                    Response.Status.BAD_REQUEST,
                    "invalid_request",
                    "Identifiants invalides."
            );
        } else if (authResult instanceof AuthService.AuthResult.InvalidCredentials) {
            return error(
                    Response.Status.UNAUTHORIZED,
                    "invalid_credentials",
                    "Identifiants invalides."
            );
        } else if (authResult instanceof AuthService.AuthResult.RateLimited) {
            return error(
                    Response.Status.TOO_MANY_REQUESTS,
                    "too_many_attempts",
                    "Trop de tentatives. Réessayez ultérieurement."
            );
        } else if (authResult instanceof AuthService.AuthResult.ServerError serverError) {
            return error(
                    Response.Status.INTERNAL_SERVER_ERROR,
                    "server_error",
                    serverError.message()
            );
        } else {
            // Should never happen with sealed interface
            return error(
                    Response.Status.INTERNAL_SERVER_ERROR,
                    "server_error",
                    "Résultat d'authentification inattendu."
            );
        }
    }

    /**
     * Construction uniforme des réponses d'erreur.
     */
    private Response error(Response.Status status, String error, String description) {
        return Response.status(status)
                .entity(Map.of("error", error, "message", description))
                .header("Cache-Control", "no-store")
                .header("Pragma", "no-cache")
                .build();
    }
}