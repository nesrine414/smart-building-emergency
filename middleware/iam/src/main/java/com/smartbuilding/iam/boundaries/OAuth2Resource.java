package com.smartbuilding.iam.boundaries;

import com.smartbuilding.iam.controllers.OAuth2Service;

import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.FormParam;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.UriInfo;

import java.net.URI;
import java.util.Map;

/**
 * REST endpoints for OAuth 2.0 / OpenID Connect.
 * Delegates business logic to OAuth2Service.
 */
@Path("/oauth2")
public class OAuth2Resource {

    @Inject
    private OAuth2Service oauth2Service;

    // ---------------------------------------------------------------------
    // 1. OPENID CONNECT DISCOVERY
    // ---------------------------------------------------------------------

    @GET
    @Path("/.well-known/openid-configuration")
    @Produces(MediaType.APPLICATION_JSON)
    public Response getOpenIdConfiguration(@Context UriInfo uriInfo) {
        OAuth2Service.OpenIdConfig config = oauth2Service.getOpenIdConfig();
        return Response.ok(config.json())
                .type(MediaType.APPLICATION_JSON)
                .header("Cache-Control", "no-store")
                .build();
    }

    // ---------------------------------------------------------------------
    // 2. JSON WEB KEY SET
    // ---------------------------------------------------------------------

    @GET
    @Path("/jwks")
    @Produces(MediaType.APPLICATION_JSON)
    public Response getJwks() {
        OAuth2Service.JwksResult jwks = oauth2Service.getJwks();
        return Response.ok(jwks.json())
                .type(MediaType.APPLICATION_JSON)
                .header("Cache-Control", "no-store")
                .build();
    }

    // ---------------------------------------------------------------------
    // 3. AUTHORIZE : AFFICHAGE DU FORMULAIRE DE CONNEXION (GET)
    // ---------------------------------------------------------------------

    @GET
    @Path("/authorize")
    @Produces(MediaType.TEXT_HTML)
    public Response authorize(
            @QueryParam("response_type") String responseType,
            @QueryParam("client_id") String clientId,
            @QueryParam("redirect_uri") String redirectUri,
            @QueryParam("scope") String scope,
            @QueryParam("state") String state,
            @QueryParam("nonce") String nonce,
            @QueryParam("code_challenge") String codeChallenge,
            @QueryParam("code_challenge_method") String codeChallengeMethod) {

        OAuth2Service.AuthorizeGetResult result = oauth2Service.authorizeGet(
                responseType, clientId, redirectUri, scope, state, nonce,
                codeChallenge, codeChallengeMethod);

        if (result instanceof OAuth2Service.AuthorizeGetResult.LoginPage loginPage) {
            return secureHtmlResponse(Response.ok(loginPage.html())).build();
        } else if (result instanceof OAuth2Service.AuthorizeGetResult.ErrorRedirect errorRedirect) {
            return Response.seeOther(URI.create(errorRedirect.targetUri()))
                    .header("Cache-Control", "no-store")
                    .header("Referrer-Policy", "no-referrer")
                    .build();
        } else if (result instanceof OAuth2Service.AuthorizeGetResult.InvalidClient invalidClient) {
            return secureHtmlResponse(Response.status(Response.Status.BAD_REQUEST))
                    .entity("<h2>Erreur OAuth 2.0</h2><p>" + invalidClient.message() + "</p>")
                    .build();
        } else if (result instanceof OAuth2Service.AuthorizeGetResult.InvalidRedirectUri invalidRedirectUri) {
            return secureHtmlResponse(Response.status(Response.Status.BAD_REQUEST))
                    .entity("<h2>Erreur OAuth 2.0</h2><p>" + invalidRedirectUri.message() + "</p>")
                    .build();
        } else if (result instanceof OAuth2Service.AuthorizeGetResult.UnsupportedResponseType unsupported) {
            return Response.seeOther(URI.create(unsupported.redirectUri()))
                    .header("Cache-Control", "no-store")
                    .header("Referrer-Policy", "no-referrer")
                    .build();
        } else if (result instanceof OAuth2Service.AuthorizeGetResult.InvalidPkceChallenge invalidPkce) {
            return Response.seeOther(URI.create(invalidPkce.redirectUri()))
                    .header("Cache-Control", "no-store")
                    .header("Referrer-Policy", "no-referrer")
                    .build();
        } else {
            return secureHtmlResponse(Response.status(Response.Status.INTERNAL_SERVER_ERROR))
                    .entity("<h2>Erreur interne</h2>")
                    .build();
        }
    }

    // ---------------------------------------------------------------------
    // 4. AUTHORIZE : TRAITEMENT DU FORMULAIRE DE CONNEXION (POST)
    // ---------------------------------------------------------------------

    @POST
    @Path("/authorize")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    @Produces(MediaType.TEXT_HTML)
    public Response processLogin(
            @FormParam("username") String username,
            @FormParam("password") String password,
            @FormParam("client_id") String clientId,
            @FormParam("redirect_uri") String redirectUri,
            @FormParam("state") String state,
            @FormParam("nonce") String nonce,
            @FormParam("code_challenge") String codeChallenge,
            @FormParam("code_challenge_method") String codeChallengeMethod) {

        OAuth2Service.ProcessLoginResult result = oauth2Service.processLogin(
                username, password, clientId, redirectUri, state, nonce,
                codeChallenge, codeChallengeMethod);

        if (result instanceof OAuth2Service.ProcessLoginResult.RedirectWithCode redirect) {
            return Response.seeOther(URI.create(redirect.targetUri()))
                    .header("Cache-Control", "no-store")
                    .header("Referrer-Policy", "no-referrer")
                    .build();
        } else if (result instanceof OAuth2Service.ProcessLoginResult.ErrorHtml errorHtml) {
            return secureHtmlResponse(Response.status(Response.Status.UNAUTHORIZED))
                    .entity(errorHtml.html())
                    .build();
        } else if (result instanceof OAuth2Service.ProcessLoginResult.InvalidClient invalidClient) {
            return secureHtmlResponse(Response.status(Response.Status.BAD_REQUEST))
                    .entity("<h2>Requête OAuth2 invalide : client inconnu.</h2>")
                    .build();
        } else if (result instanceof OAuth2Service.ProcessLoginResult.InvalidRedirectUri invalidRedirectUri) {
            return secureHtmlResponse(Response.status(Response.Status.BAD_REQUEST))
                    .entity("<h2>Requête OAuth2 invalide : redirection interdite.</h2>")
                    .build();
        } else if (result instanceof OAuth2Service.ProcessLoginResult.InvalidPkceChallenge invalidPkce) {
            return secureHtmlResponse(Response.status(Response.Status.BAD_REQUEST))
                    .entity("<h2>Requête OAuth2 invalide : challenge PKCE incorrect.</h2>")
                    .build();
        } else if (result instanceof OAuth2Service.ProcessLoginResult.MissingStateOrNonce missing) {
            return secureHtmlResponse(Response.status(Response.Status.BAD_REQUEST))
                    .entity("<h2>Requête OAuth2 invalide : state ou nonce manquant.</h2>")
                    .build();
        } else if (result instanceof OAuth2Service.ProcessLoginResult.InvalidCredentials invalidCredentials) {
            return secureHtmlResponse(Response.status(Response.Status.UNAUTHORIZED))
                    .entity(invalidCredentials.html())
                    .build();
        } else if (result instanceof OAuth2Service.ProcessLoginResult.RateLimited rateLimited) {
            return secureHtmlResponse(
                    Response.status(429)
                            .header("Retry-After", String.valueOf(rateLimited.retryAfterSeconds())))
                    .entity("<h2>Trop de tentatives</h2>"
                            + "<p>Veuillez réessayer dans "
                            + rateLimited.retryAfterSeconds()
                            + " seconde(s).</p>")
                    .build();
        } else if (result instanceof OAuth2Service.ProcessLoginResult.AccessDenied accessDenied) {
            return Response.seeOther(URI.create(accessDenied.redirectUri()))
                    .header("Cache-Control", "no-store")
                    .header("Referrer-Policy", "no-referrer")
                    .build();
        } else {
            return secureHtmlResponse(Response.status(Response.Status.INTERNAL_SERVER_ERROR))
                    .entity("<h2>Erreur interne</h2>")
                    .build();
        }
    }

    // ---------------------------------------------------------------------
    // 5. TOKEN : AUTHORIZATION CODE ET REFRESH TOKEN
    // ---------------------------------------------------------------------

    @POST
    @Path("/token")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    @Produces(MediaType.APPLICATION_JSON)
    public Response exchangeToken(
            @FormParam("grant_type") String grantType,
            @FormParam("code") String code,
            @FormParam("redirect_uri") String redirectUri,
            @FormParam("client_id") String clientId,
            @FormParam("code_verifier") String codeVerifier,
            @FormParam("refresh_token") String refreshToken,
            @Context UriInfo uriInfo) {

        String baseUri = uriInfo.getBaseUri().toString();
        OAuth2Service.TokenResult result = oauth2Service.exchangeToken(
                grantType, code, redirectUri, clientId, codeVerifier, refreshToken, baseUri);

        if (result instanceof OAuth2Service.TokenResult.TokenResponse tokenResponse) {
            return tokenResponse(tokenResponse.json());
        } else if (result instanceof OAuth2Service.TokenResult.InvalidClient invalidClient) {
            return tokenError("invalid_client", invalidClient.description());
        } else if (result instanceof OAuth2Service.TokenResult.InvalidGrant invalidGrant) {
            return tokenError("invalid_grant", invalidGrant.description());
        } else if (result instanceof OAuth2Service.TokenResult.UnsupportedGrantType unsupported) {
            return tokenError("unsupported_grant_type", unsupported.description());
        } else if (result instanceof OAuth2Service.TokenResult.ServerError serverError) {
            return tokenError("server_error", serverError.description());
        } else {
            return tokenError("server_error", "Résultat inattendu du service OAuth2");
        }
    }

    // ---------------------------------------------------------------------
    // 6. REVOKE : RÉVOCATION DU REFRESH TOKEN
    // ---------------------------------------------------------------------

    @POST
    @Path("/revoke")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    @Produces(MediaType.APPLICATION_JSON)
    public Response revokeToken(
            @FormParam("token") String token,
            @FormParam("client_id") String clientId) {

        oauth2Service.revokeToken(token, clientId);

        return Response.ok()
                .header("Cache-Control", "no-store")
                .header("Pragma", "no-cache")
                .build();
    }

    // ---------------------------------------------------------------------
    // UTILITAIRES : RÉPONSES HTML ET JSON
    // ---------------------------------------------------------------------

    private Response.ResponseBuilder secureHtmlResponse(Response.ResponseBuilder response) {
        return response
                .type("text/html; charset=UTF-8")
                .header("Cache-Control", "no-store, no-cache, must-revalidate")
                .header("Pragma", "no-cache")
                .header("X-Content-Type-Options", "nosniff")
                .header("X-Frame-Options", "DENY")
                .header("Referrer-Policy", "no-referrer")
                .header("Content-Security-Policy",
                        "default-src 'none'; "
                        + "style-src 'unsafe-inline'; "
                        + "base-uri 'none'; "
                        + "frame-ancestors 'none'");
    }

    private Response tokenResponse(String json) {
        return Response.ok(json)
                .type(MediaType.APPLICATION_JSON)
                .header("Cache-Control", "no-store")
                .header("Pragma", "no-cache")
                .build();
    }

    private Response tokenError(String error, String description) {
        String json = "{"
                + "\"error\":" + jsonString(error) + ","
                + "\"error_description\":" + jsonString(description)
                + "}";
        return Response.status(Response.Status.BAD_REQUEST)
                .entity(json)
                .type(MediaType.APPLICATION_JSON)
                .header("Cache-Control", "no-store")
                .header("Pragma", "no-cache")
                .build();
    }

    private String jsonString(String value) {
        if (value == null) return "null";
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
}