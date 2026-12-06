package com.smartbuilding.resources;

import com.smartbuilding.entities.Building;
import com.smartbuilding.entities.Incident;
import com.smartbuilding.entities.Room;
import com.smartbuilding.entities.Sensor;
import com.smartbuilding.security.RequireRole;
import com.smartbuilding.services.ActuatorService;
import com.smartbuilding.services.BuildingManager;
import com.smartbuilding.services.IncidentService;
import com.smartbuilding.services.ActuatorStateService;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import com.smartbuilding.repositories.RoomRepository;
import com.smartbuilding.security.BuildingScope;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.SecurityContext;
import java.util.Set;
import java.util.stream.Collectors;
import jakarta.ws.rs.core.Response;
import java.util.List;
import java.util.Map;

@Path("/")
@ApplicationScoped
@Produces(MediaType.APPLICATION_JSON)
public class BuildingResource {

    /** Périmètre de bâtiments de l'utilisateur (ADMIN : tous ; OCCUPANT : les siens). */
    @jakarta.inject.Inject
    private com.smartbuilding.security.BuildingScopeResolver buildingScopeResolver;

    @Inject
    private BuildingManager buildingManager;

    @Inject
    private IncidentService incidentService;

    @Inject
    private ActuatorService actuatorService;
    @Inject
    private ActuatorStateService actuatorStateService;

    @Inject
    private RoomRepository roomRepository;

    /** true si la salle existe et appartient à un bâtiment du périmètre (salle inconnue : refusée sauf ADMIN). */
    private boolean roomAllowed(String roomId, BuildingScope scope) {
        if (scope.isAll()) {
            return true;
        }
        return roomId != null && roomRepository.findById(roomId).map(room -> scope.allows(room.getBuildingId())).orElse(false);
    }
    // GET /api/buildings (Connecté requis : OCCUPANT ou ADMIN)
    @GET
    @Path("/buildings")
    public List<Building> getBuildings(@Context SecurityContext securityContext) {
        BuildingScope scope = buildingScopeResolver.scopeOf(securityContext);
        return buildingManager.getAllBuildings().stream().filter(b -> scope.allows(b.getId())).toList();
    }

    // GET /api/buildings/{id}/rooms (Connecté requis)
    @GET
    @Path("/buildings/{id}/rooms")
    public Response getRooms(@PathParam("id") String buildingId, @Context SecurityContext securityContext) {
        if (!buildingScopeResolver.scopeOf(securityContext).allows(buildingId)) {
            return Response.status(Response.Status.NOT_FOUND).build();
        }
        return Response.ok(buildingManager.getRoomsByBuilding(buildingId)).build();
    }

    // GET /api/buildings/{id}/status (Connecté requis)
    @GET
    @Path("/buildings/{id}/status")
    public Response getBuildingStatus(@PathParam("id") String buildingId, @Context SecurityContext securityContext) {
        if (!buildingScopeResolver.scopeOf(securityContext).allows(buildingId)) {
            return Response.status(Response.Status.NOT_FOUND).build();
        }
        List<Incident> openIncidents = incidentService.findAll("OPEN");
        long count = openIncidents.stream()
                .filter(inc -> buildingId.equals(inc.getBuildingId()))
                .count();

        String status = count > 0 ? "ALERT" : "SAFE";
        return Response.ok(Map.of(
                "buildingId", buildingId,
                "status", status,
                "openIncidents", count
        )).build();
    }

    // GET /api/sensors?roomId=room-101 (Connecté requis)
    @GET
    @Path("/sensors")
    public List<Sensor> getSensors(@QueryParam("roomId") String roomId, @Context SecurityContext securityContext) {
        BuildingScope scope = buildingScopeResolver.scopeOf(securityContext);
        if (scope.isAll()) {
            return buildingManager.getSensors(roomId);
        }
        if (roomId != null && !roomId.isBlank()) {
            return roomAllowed(roomId, scope) ? buildingManager.getSensors(roomId) : List.of();
        }
        Set<String> rooms = scope.buildingIds().stream()
                .flatMap(b -> buildingManager.getRoomsByBuilding(b).stream()).map(Room::getId).collect(Collectors.toSet());
        return buildingManager.getSensors(null).stream().filter(s -> rooms.contains(s.getRoomId())).toList();
    }
    // GET /api/rooms/{roomId}/actuators
    @GET
    @Path("/rooms/{roomId}/actuators")
    public Response getActuatorStates(@PathParam("roomId") String roomId, @Context SecurityContext securityContext) {
        if (!roomAllowed(roomId, buildingScopeResolver.scopeOf(securityContext))) {
            return Response.status(Response.Status.NOT_FOUND).build();
        }
        return Response.ok(actuatorStateService.getStates(roomId)).build();
    }


    @POST
    @Path("/rooms/{roomId}/actuators")
    @Consumes(MediaType.APPLICATION_JSON)
    @RequireRole("ADMIN")
    public Response triggerActuator(
            @PathParam("roomId") String roomId,
            Map<String, String> payload) {

        // Validation de l'identifiant de la salle
        if (roomId == null || roomId.isBlank() || roomId.length() > 128) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(Map.of("error", "Identifiant de salle invalide"))
                    .build();
        }

        // Validation du contenu JSON
        if (payload == null
                || !payload.containsKey("actuator")
                || !payload.containsKey("action")) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(Map.of("error", "actuator et action sont obligatoires"))
                    .build();
        }

        String actuator = payload.get("actuator");
        String action = payload.get("action");

        // Validation stricte des commandes autorisées
        if (!ActuatorService.isValid(actuator, action)) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(Map.of("error", "Actionneur ou action invalide"))
                    .build();
        }

        try {
            actuatorService.send(roomId, actuator, action);

            return Response.status(Response.Status.ACCEPTED)
                    .entity(Map.of(
                            "status", "COMMAND_PUBLISHED",
                            "roomId", roomId,
                            "actuator", actuator,
                            "action", action
                    ))
                    .build();

        } catch (IllegalArgumentException e) {
            return Response.status(Response.Status.NOT_FOUND)
                    .entity(Map.of("error", "Salle introuvable ou paramètres invalides"))
                    .build();

        } catch (RuntimeException e) {
            return Response.status(Response.Status.SERVICE_UNAVAILABLE)
                    .entity(Map.of("error", "Impossible de publier la commande"))
                    .build();
        }
    }
}
