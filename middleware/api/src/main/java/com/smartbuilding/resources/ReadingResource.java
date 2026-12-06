
package com.smartbuilding.resources;

import com.smartbuilding.entities.SensorReading;
import com.smartbuilding.services.ReadingService;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.GET;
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

@Path("/readings")
@ApplicationScoped
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
public class ReadingResource {

    /** Périmètre de bâtiments de l'utilisateur (ADMIN : tous ; OCCUPANT : les siens). */
    @jakarta.inject.Inject
    private com.smartbuilding.security.BuildingScopeResolver buildingScopeResolver;

    @Inject
    private ReadingService readingService;

    @Inject
    private com.smartbuilding.services.LatestReadingsService latestReadingsService;

    /**
     * GET /api/readings/latest?maxAgeHours=24
     * Dernière mesure de chaque capteur et de chaque Edge (bâtiment, salle, capteur, edgeId),
     * sur la fenêtre demandée (1 à 168 h). Rechargement des PWA au démarrage et après reconnexion.
     */
    @GET
    @Path("/latest")
    public Response getLatestPerSensor(@QueryParam("maxAgeHours") @DefaultValue("24") int maxAgeHours,
                                       @Context SecurityContext securityContext) {
        if (maxAgeHours < 1 || maxAgeHours > 168) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity("Le paramètre maxAgeHours doit être compris entre 1 et 168")
                    .build();
        }
        BuildingScope scope = buildingScopeResolver.scopeOf(securityContext);
        List<SensorReading> latest = latestReadingsService.latestPerSensor(maxAgeHours, System.currentTimeMillis())
                .stream().filter(r -> scope.allows(r.getBuildingId())).toList();
        return Response.ok(latest).build();
    }

    /**
     * GET /api/readings?limit=50&sensorId=gas-101
     * Retourne les mesures les plus récentes.
     */
    @GET
    public Response getReadings(
            @QueryParam("limit") @DefaultValue("50") int limit,
            @QueryParam("sensorId") String sensorId,
            @Context SecurityContext securityContext) {

        if (limit < 1) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity("Le paramètre limit doit être supérieur à 0")
                    .build();
        }

        try {
            // Périmètre de l'utilisateur : un OCCUPANT ne reçoit que les mesures de ses bâtiments ; la lecture se
            // fait sur une fenêtre plus large (500) pour que la limite porte sur SES mesures.
            BuildingScope scope = buildingScopeResolver.scopeOf(securityContext);
            int max = Math.min(limit, 500);
            List<SensorReading> results = scope.isAll()
                    ? readingService.findLatest(max, sensorId)
                    : readingService.findLatest(500, sensorId).stream()
                            .filter(r -> scope.allows(r.getBuildingId())).limit(max).toList();

            return Response.ok(results).build();

        } catch (Exception e) {
            return Response.status(Response.Status.INTERNAL_SERVER_ERROR)
                    .entity("Erreur lors de la récupération des mesures")
                    .build();
        }
    }

    /**
     * GET /api/readings/{id}
     */
    @GET
    @Path("/{id}")
    public Response getReadingById(@PathParam("id") String id, @Context SecurityContext securityContext) {

        // Hors périmètre : 404, comme une mesure inexistante (aucune information sur les autres bâtiments).
        BuildingScope scope = buildingScopeResolver.scopeOf(securityContext);
        return readingService.findById(id)
                .filter(reading -> scope.allows(reading.getBuildingId()))
                .map(reading -> Response.ok(reading).build())
                .orElse(Response.status(Response.Status.NOT_FOUND).build());
    }

    /**
     * POST /api/readings
     */
    @POST
    public Response createReading(SensorReading reading, @Context SecurityContext securityContext) {

        if (reading == null
                || reading.getType() == null
                || reading.getSensorId() == null
                || reading.getSensorId().isBlank()) {

            return Response.status(Response.Status.BAD_REQUEST)
                    .entity("sensorId et type sont obligatoires")
                    .build();
        }

        // Écriture limitée au périmètre de l'utilisateur (un OCCUPANT ne peut pas injecter de mesure ailleurs).
        if (!buildingScopeResolver.scopeOf(securityContext).allows(reading.getBuildingId())) {
            return Response.status(Response.Status.FORBIDDEN)
                    .entity("Bâtiment hors de votre périmètre")
                    .build();
        }

        try {
            SensorReading saved = readingService.save(reading);

            return Response.status(Response.Status.CREATED)
                    .entity(saved)
                    .build();

        } catch (Exception e) {
            return Response.status(Response.Status.INTERNAL_SERVER_ERROR)
                    .entity("Erreur lors de l'enregistrement de la mesure")
                    .build();
        }
    }
}
