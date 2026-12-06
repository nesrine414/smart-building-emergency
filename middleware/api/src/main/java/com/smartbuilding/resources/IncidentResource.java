package com.smartbuilding.resources;

import com.smartbuilding.entities.Incident;
import com.smartbuilding.security.RequireRole;
import com.smartbuilding.services.IncidentService;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.PATCH;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.SecurityContext;
import com.smartbuilding.security.BuildingScope;
import jakarta.ws.rs.core.Response;
import java.util.List;
import java.util.Map;
import com.smartbuilding.detection.Detection;
import com.smartbuilding.entities.Room;
import com.smartbuilding.repositories.RoomRepository;
@Path("/incidents")
@ApplicationScoped
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
public class IncidentResource {

    /** Périmètre de bâtiments de l'utilisateur (ADMIN : tous ; OCCUPANT : les siens). */
    @jakarta.inject.Inject
    private com.smartbuilding.security.BuildingScopeResolver buildingScopeResolver;

    @Inject
    private IncidentService incidentService;
    @Inject
    private RoomRepository roomRepository;
    // 1. GET /api/incidents?status=OPEN (Connecté requis : OCCUPANT ou ADMIN)
    @GET
    public Response getIncidents(@QueryParam("status") String status, @Context SecurityContext securityContext) {
        BuildingScope scope = buildingScopeResolver.scopeOf(securityContext);
        List<Incident> list = incidentService.findAll(status).stream()
                .filter(incident -> scope.allows(incident.getBuildingId())).toList();
        return Response.ok(list).build();
    }

    // 2. GET /api/incidents/{id} (Connecté requis : OCCUPANT ou ADMIN)
    @GET
    @Path("/{id}")
    public Response getIncidentById(@PathParam("id") String id, @Context SecurityContext securityContext) {
        // Hors périmètre : 404, comme un incident inexistant.
        BuildingScope scope = buildingScopeResolver.scopeOf(securityContext);
        return incidentService.findById(id)
                .filter(incident -> scope.allows(incident.getBuildingId()))
                .map(incident -> Response.ok(incident).build())
                .orElse(Response.status(Response.Status.NOT_FOUND).build());
    }

    // 3. PATCH /api/incidents/{id} (Rôle ADMIN requis !)
    @PATCH
    @Path("/{id}")
    @RequireRole("ADMIN")
    public Response updateStatus(@PathParam("id") String id, Map<String, String> payload) {
        if (payload == null || !payload.containsKey("status")) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(Map.of("error", "Le champ 'status' est obligatoire"))
                    .build();
        }

        String newStatus = payload.get("status");
        try {
            return incidentService.updateStatus(id, newStatus)
                    .map(updated -> Response.ok(updated).build())
                    .orElse(Response.status(Response.Status.NOT_FOUND).build());
        } catch (IllegalArgumentException e) {
            // Statut inconnu (seuls ACKNOWLEDGED et RESOLVED sont acceptés).
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(Map.of("error", e.getMessage()))
                    .build();
        } catch (IllegalStateException e) {
            // Transition interdite ou statut modifié entre-temps par un autre administrateur.
            return Response.status(Response.Status.CONFLICT)
                    .entity(Map.of("error", e.getMessage()))
                    .build();
        }
    }

    // 4. POST /api/incidents (Connecté requis)

    @POST
    public Response createIncident(IncidentReportRequest request, @Context SecurityContext securityContext) {

        if (request == null
                || request.getRoomId() == null
                || request.getRoomId().isBlank()
                || request.getType() == null
                || request.getType().isBlank()
                || request.getDescription() == null
                || request.getDescription().isBlank()) {

            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(Map.of(
                            "error",
                            "roomId, type et description sont obligatoires"
                    ))
                    .build();
        }

        String roomId = request.getRoomId().trim();
        String type = request.getType().trim();
        String description = request.getDescription().trim();

        if (!Detection.FIRE.equals(type)
                && !Detection.GAS_LEAK.equals(type)) {

            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(Map.of("error", "Type d'incident invalide"))
                    .build();
        }

        if (roomId.length() > 128 || description.length() > 1000) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(Map.of("error", "Données trop longues"))
                    .build();
        }

        try {
            Room room = roomRepository.findById(roomId)
                    .orElse(null);

            if (room == null) {
                return Response.status(Response.Status.NOT_FOUND)
                        .entity(Map.of("error", "Salle introuvable"))
                        .build();
            }

            if (room.getBuildingId() == null
                    || room.getBuildingId().isBlank()) {

                return Response.status(Response.Status.CONFLICT)
                        .entity(Map.of(
                                "error",
                                "Bâtiment non renseigné pour cette salle"
                        ))
                        .build();
            }

            // Signalement limité aux bâtiments du périmètre de l'utilisateur.
            if (!buildingScopeResolver.scopeOf(securityContext).allows(room.getBuildingId())) {
                return Response.status(Response.Status.FORBIDDEN)
                        .entity(Map.of("error", "Salle hors de votre périmètre"))
                        .build();
            }

            Incident created = incidentService.saveReported(
                    room.getBuildingId(),
                    roomId,
                    type,
                    description
            );

            return Response.status(Response.Status.CREATED)
                    .entity(created)
                    .build();

        } catch (RuntimeException e) {

            return Response.status(Response.Status.INTERNAL_SERVER_ERROR)
                    .entity(Map.of(
                            "error",
                            "Impossible de créer le signalement"
                    ))
                    .build();
        }
    }
}