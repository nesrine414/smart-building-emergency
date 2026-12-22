package com.smartbuilding.resources;

import com.smartbuilding.entities.PushSubscription;
import com.smartbuilding.security.Public;
import com.smartbuilding.services.PushService;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import com.smartbuilding.security.BuildingScope;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.SecurityContext;
import jakarta.ws.rs.core.Response;
import java.util.Map;

@Path("/push")
@ApplicationScoped
@Produces(MediaType.APPLICATION_JSON)
public class PushResource {

    /** Périmètre de bâtiments de l'utilisateur (ADMIN : tous ; OCCUPANT : les siens). */
    @jakarta.inject.Inject
    private com.smartbuilding.security.BuildingScopeResolver buildingScopeResolver;

    @Inject
    private PushService pushService;

    // 1. GET /api/push/public-key (Accès Public)
    @GET
    @Path("/public-key")
    @Public
    public Response getPublicKey() {
        return Response.ok(Map.of("publicKey", pushService.getPublicKey())).build();
    }

    // 2. POST /api/push/subscriptions (Connecté requis)
    @POST
    @Path("/subscriptions")
    @Consumes(MediaType.APPLICATION_JSON)
    public Response subscribe(Map<String, Object> payload, @Context SecurityContext securityContext) {
        if (payload == null || !payload.containsKey("subscription")) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(Map.of("error", "subscription est obligatoire"))
                    .build();
        }

        @SuppressWarnings("unchecked")
        Map<String, Object> subMap = (Map<String, Object>) payload.get("subscription");
        String endpoint = (String) subMap.get("endpoint");

        @SuppressWarnings("unchecked")
        Map<String, String> keys = (Map<String, String>) subMap.get("keys");

        PushSubscription sub = new PushSubscription();
        sub.setEndpoint(endpoint);
        if (keys != null) {
            sub.setP256dh(keys.get("p256dh"));
            sub.setAuth(keys.get("auth"));
        }
        // Notifications limitées aux bâtiments du périmètre : pas d'abonnement aux alertes d'un autre bâtiment.
        String buildingId = payload.get("buildingId") instanceof String b ? b : null;
        if (!buildingScopeResolver.scopeOf(securityContext).allows(buildingId)) {
            return Response.status(Response.Status.FORBIDDEN)
                    .entity(Map.of("error", "Bâtiment hors de votre périmètre"))
                    .build();
        }
        sub.setBuildingId(buildingId);
        if (payload.get("floor") instanceof Number num) {
            sub.setFloor(num.intValue());
        }
        sub.setRoomId((String) payload.get("roomId"));

        pushService.saveSubscription(sub);

        return Response.status(Response.Status.CREATED)
                .entity(Map.of("status", "SUBSCRIBED", "endpoint", endpoint))
                .build();
    }

    // 4. POST /api/push/test {endpoint} (Connecté requis) : notification de démonstration envoyée au seul
    //    abonnement du navigateur appelant (son endpoint, secret propre au navigateur), sans aucun incident.
    @POST
    @Path("/test")
    @Consumes(MediaType.APPLICATION_JSON)
    public Response sendTest(Map<String, Object> payload) {
        String endpoint = payload != null && payload.get("endpoint") instanceof String e ? e : null;
        if (endpoint == null || endpoint.isBlank()) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(Map.of("error", "endpoint est obligatoire"))
                    .build();
        }
        int status = pushService.sendTest(endpoint);
        if (status == 0) {
            return Response.status(Response.Status.NOT_FOUND)
                    .entity(Map.of("error", "Abonnement inconnu : réactivez les notifications"))
                    .build();
        }
        if (status >= 200 && status < 300) {
            return Response.accepted(Map.of("status", "SENT", "pushServiceStatus", status)).build();
        }
        return Response.status(Response.Status.BAD_GATEWAY)
                .entity(Map.of("error", "Le service Push du navigateur a refusé l'envoi", "pushServiceStatus", status))
                .build();
    }

    // 3. DELETE /api/push/subscriptions?endpoint=... (Connecté requis)
    @DELETE
    @Path("/subscriptions")
    public Response unsubscribe(@QueryParam("endpoint") String endpoint) {
        if (endpoint == null || endpoint.isBlank()) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(Map.of("error", "endpoint est obligatoire"))
                    .build();
        }

        pushService.deleteSubscription(endpoint);
        return Response.noContent().build();
    }
}