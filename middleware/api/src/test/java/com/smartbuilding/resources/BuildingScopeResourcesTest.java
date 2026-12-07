package com.smartbuilding.resources;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.smartbuilding.entities.Building;
import com.smartbuilding.entities.Incident;
import com.smartbuilding.entities.Room;
import com.smartbuilding.entities.SensorReading;
import com.smartbuilding.repositories.RoomRepository;
import com.smartbuilding.security.BuildingScope;
import com.smartbuilding.security.ScopedSecurityContext;
import com.smartbuilding.services.BuildingManager;
import com.smartbuilding.services.IncidentService;
import com.smartbuilding.services.LatestReadingsService;
import com.smartbuilding.services.ReadingService;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Filtrage par bâtiment côté serveur (REST) : ADMIN voit tout ; un OCCUPANT ne voit que ses bâtiments ; un
 * OCCUPANT sans bâtiment ne voit rien ; changer un paramètre HTTP ne donne accès à rien de plus.
 */
class BuildingScopeResourcesTest {

    private static final SecurityContext ADMIN = new ScopedSecurityContext("admin", "ADMIN", true, BuildingScope.all());
    private static final SecurityContext OCC_BLD1 =
            new ScopedSecurityContext("alice", "OCCUPANT", true, BuildingScope.of(Set.of("bld-01")));
    private static final SecurityContext OCC_NONE = new ScopedSecurityContext("bob", "OCCUPANT", true, BuildingScope.none());

    private static void inject(Object target, String field, Object value) throws Exception {
        Field f = target.getClass().getDeclaredField(field);
        f.setAccessible(true);
        f.set(target, value);
    }

    private static SensorReading reading(String id, String building, String room) {
        SensorReading r = new SensorReading();
        r.setId(id);
        r.setBuildingId(building);
        r.setRoomId(room);
        r.setSensorId("gas-" + room);
        r.setType("GAS");
        return r;
    }

    private static final List<SensorReading> READINGS = List.of(
            reading("r1", "bld-01", "room-101"), reading("r2", "bld-02", "room-201b"), reading("r3", null, "room-x"));

    private ReadingResource readingResource() throws Exception {
        ReadingResource resource = new ReadingResource();
        inject(resource, "buildingScopeResolver", new com.smartbuilding.security.BuildingScopeResolver());
        inject(resource, "latestReadingsService", new LatestReadingsService() {
            @Override
            public List<SensorReading> latestPerSensor(int maxAgeHours, long now) {
                return READINGS;
            }
        });
        inject(resource, "readingService", new ReadingService() {
            @Override
            public List<SensorReading> findLatest(int limit, String sensorId) {
                return READINGS;
            }

            @Override
            public Optional<SensorReading> findById(String id) {
                return READINGS.stream().filter(r -> r.getId().equals(id)).findFirst();
            }

            @Override
            public SensorReading save(SensorReading r) {
                return r;
            }
        });
        return resource;
    }

    @SuppressWarnings("unchecked")
    private static List<String> buildings(Response response) {
        return ((List<Object>) response.getEntity()).stream().map(o -> o instanceof SensorReading r
                ? String.valueOf(r.getBuildingId()) : String.valueOf(((Incident) o).getBuildingId())).toList();
    }

    @Test
    void readings_latestAndHistory_areFilteredByBuilding() throws Exception {
        ReadingResource resource = readingResource();
        assertEquals(List.of("bld-01", "bld-02", "null"), buildings(resource.getLatestPerSensor(24, ADMIN)));
        assertEquals(List.of("bld-01"), buildings(resource.getLatestPerSensor(24, OCC_BLD1)));
        assertEquals(List.of(), buildings(resource.getLatestPerSensor(24, OCC_NONE)));
        assertEquals(List.of("bld-01"), buildings(resource.getReadings(50, null, OCC_BLD1)));
        assertEquals(List.of(), buildings(resource.getReadings(50, null, OCC_NONE)));
        assertEquals(List.of("bld-01", "bld-02", "null"), buildings(resource.getReadings(50, null, ADMIN)));
    }

    @Test
    void reading_ofAnotherBuilding_isNotFound_andCannotBeInjected() throws Exception {
        ReadingResource resource = readingResource();
        assertEquals(200, resource.getReadingById("r1", OCC_BLD1).getStatus());
        assertEquals(404, resource.getReadingById("r2", OCC_BLD1).getStatus(), "autre bâtiment : 404");
        assertEquals(404, resource.getReadingById("r1", OCC_NONE).getStatus());
        assertEquals(200, resource.getReadingById("r2", ADMIN).getStatus());
        assertEquals(403, resource.createReading(reading("n1", "bld-02", "room-201b"), OCC_BLD1).getStatus());
        assertEquals(201, resource.createReading(reading("n2", "bld-01", "room-101"), OCC_BLD1).getStatus());
        assertEquals(201, resource.createReading(reading("n3", "bld-02", "room-201b"), ADMIN).getStatus());
    }

    private static Incident incident(String id, String building, String room) {
        Incident i = new Incident();
        i.setId(id);
        i.setBuildingId(building);
        i.setRoomId(room);
        i.setType("FIRE");
        i.setStatus("OPEN");
        return i;
    }

    @Test
    void incidents_listDetailAndReport_respectTheScope() throws Exception {
        List<Incident> all = List.of(incident("i1", "bld-01", "room-101"), incident("i2", "bld-02", "room-201b"));
        IncidentResource resource = new IncidentResource();
        inject(resource, "buildingScopeResolver", new com.smartbuilding.security.BuildingScopeResolver());
        inject(resource, "incidentService", new IncidentService() {
            @Override
            public List<Incident> findAll(String status) {
                return all;
            }

            @Override
            public Optional<Incident> findById(String id) {
                return all.stream().filter(i -> i.getId().equals(id)).findFirst();
            }
        });
        Map<String, Room> rooms = Map.of("room-201b", new Room("room-201b", "bld-02", "201", 2, 0, 0, 1, 1, "A"));
        inject(resource, "roomRepository", Proxy.newProxyInstance(RoomRepository.class.getClassLoader(),
                new Class<?>[] {RoomRepository.class}, (p, m, a) -> "findById".equals(m.getName())
                        ? Optional.ofNullable(rooms.get((String) a[0])) : null));

        assertEquals(List.of("bld-01"), buildings(resource.getIncidents(null, OCC_BLD1)));
        assertEquals(List.of(), buildings(resource.getIncidents(null, OCC_NONE)));
        assertEquals(List.of("bld-01", "bld-02"), buildings(resource.getIncidents(null, ADMIN)));
        assertEquals(404, resource.getIncidentById("i2", OCC_BLD1).getStatus());
        assertEquals(200, resource.getIncidentById("i1", OCC_BLD1).getStatus());

        IncidentReportRequest report = new IncidentReportRequest();
        report.setRoomId("room-201b");
        report.setType("FIRE");
        report.setDescription("fumée");
        assertEquals(403, resource.createIncident(report, OCC_BLD1).getStatus(), "signalement hors périmètre refusé");
    }

    @Test
    void buildingsRoomsAndStatus_respectTheScope() throws Exception {
        BuildingResource resource = new BuildingResource();
        inject(resource, "buildingScopeResolver", new com.smartbuilding.security.BuildingScopeResolver());
        inject(resource, "buildingManager", new BuildingManager() {
            @Override
            public List<Building> getAllBuildings() {
                return List.of(new Building("bld-01", "A", "a", 1), new Building("bld-02", "B", "b", 1));
            }

            @Override
            public List<Room> getRoomsByBuilding(String buildingId) {
                return List.of(new Room("room-x", buildingId, "1", 1, 0, 0, 1, 1, "A"));
            }
        });
        inject(resource, "incidentService", new IncidentService() {
            @Override
            public List<Incident> findAll(String status) {
                return List.of();
            }
        });
        assertEquals(List.of("bld-01"), resource.getBuildings(OCC_BLD1).stream().map(Building::getId).toList());
        assertEquals(List.of(), resource.getBuildings(OCC_NONE));
        assertEquals(2, resource.getBuildings(ADMIN).size());
        assertEquals(404, resource.getRooms("bld-02", OCC_BLD1).getStatus(), "paramètre modifié : refusé");
        assertEquals(200, resource.getRooms("bld-01", OCC_BLD1).getStatus());
        assertEquals(404, resource.getBuildingStatus("bld-02", OCC_BLD1).getStatus());
        assertEquals(200, resource.getBuildingStatus("bld-02", ADMIN).getStatus());
    }

    @Test
    void pushSubscription_toAnotherBuilding_isRefused() throws Exception {
        PushResource resource = new PushResource();
        inject(resource, "buildingScopeResolver", new com.smartbuilding.security.BuildingScopeResolver());
        Map<String, Object> payload = Map.of("subscription", Map.of("endpoint", "https://push.example.test/1",
                "keys", Map.of("p256dh", "k", "auth", "a")), "buildingId", "bld-02", "roomId", "room-201b");
        assertEquals(403, resource.subscribe(payload, OCC_BLD1).getStatus());
        assertTrue(resource.subscribe(Map.of("subscription", Map.of("endpoint", "e"), "buildingId", "bld-01"),
                OCC_NONE).getStatus() == 403, "sans bâtiment : refusé");
    }
}
