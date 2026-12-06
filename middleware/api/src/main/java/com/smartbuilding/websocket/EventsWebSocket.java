
package com.smartbuilding.websocket;

import com.smartbuilding.security.TokenValidator;
import jakarta.enterprise.inject.spi.CDI;
import jakarta.websocket.OnClose;
import jakarta.websocket.OnError;
import jakarta.websocket.OnOpen;
import jakarta.websocket.Session;
import jakarta.websocket.server.ServerEndpoint;
import java.util.logging.Level;
import java.util.logging.Logger;

@ServerEndpoint("/ws/events")
public class EventsWebSocket {

    private static final Logger LOG =
            Logger.getLogger(EventsWebSocket.class.getName());

    private EventBroadcaster getBroadcaster() {
        return CDI.current()
                .select(EventBroadcaster.class)
                .get();
    }

    @OnOpen
    public void onOpen(Session session) {

        // Extraction du token depuis la query string.
        String query = session.getRequestURI().getQuery();
        String token = null;

        if (query != null) {
            for (String param : query.split("&")) {
                if (param.startsWith("token=")) {
                    token = param.substring("token=".length());
                    break;
                }
            }
        }

        // Utilisation du validateur RS256 commun avec l'API REST.
        TokenValidator tokenValidator = CDI.current()
                .select(TokenValidator.class)
                .get();

        java.util.Optional<com.nimbusds.jwt.JWTClaimsSet> claims =
                token == null || token.isBlank() ? java.util.Optional.empty() : tokenValidator.validate(token);

        if (claims.isEmpty()) {

            LOG.warning(
                    "Connexion WebSocket refusée : token JWT absent ou invalide."
            );

            try {
                session.close(new jakarta.websocket.CloseReason(
                        jakarta.websocket.CloseReason.CloseCodes.CANNOT_ACCEPT,
                        "Jeton JWT invalide ou manquant"
                ));
            } catch (Exception e) {
                LOG.log(Level.FINE,
                        "Impossible de fermer la session WebSocket.", e);
            }

            return;
        }

        // Périmètre de bâtiments de l'utilisateur : seuls les événements de ses bâtiments lui sont diffusés.
        try {
            Object username = claims.get().getClaim("username");
            Object role = claims.get().getClaim("role");
            com.smartbuilding.security.BuildingScope scope = CDI.current()
                    .select(com.smartbuilding.security.BuildingScopeResolver.class).get()
                    .resolve(username != null ? username.toString() : claims.get().getSubject(),
                            role != null ? role.toString() : null);
            session.getUserProperties().put(com.smartbuilding.security.BuildingScope.SESSION_PROPERTY, scope);
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "Perimetre WebSocket illisible : aucun evenement ne sera diffuse", e);
        }

        getBroadcaster().addSession(session);
    }

    @OnClose
    public void onClose(Session session) {
        getBroadcaster().removeSession(session);
    }

    @OnError
    public void onError(Session session, Throwable throwable) {

        LOG.log(
                Level.WARNING,
                "Erreur sur session WebSocket "
                        + (session != null ? session.getId() : "inconnue"),
                throwable
        );

        if (session != null) {
            getBroadcaster().removeSession(session);
        }
    }
}
