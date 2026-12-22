package com.smartbuilding.services;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoCollection;
import com.smartbuilding.detection.Detection;
import com.smartbuilding.entities.Incident;
import com.smartbuilding.entities.Room;
import com.smartbuilding.events.IncidentChanged;
import com.smartbuilding.events.IncidentDetected;
import com.smartbuilding.repositories.RoomRepository;
import jakarta.enterprise.event.Observes;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.bson.Document;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Chaîne détection -> incident -> IncidentDetected, avec signalements manuels.
 *
 * IncidentDetected est le seul événement observé par MqttActuatorService (vérifié ci-dessous) :
 * compter ces événements revient à compter les déclenchements de réactions physiques
 * (FIRE : SIREN ON + EMERGENCY_EXIT OPEN ; GAS_LEAK : VENTILATION ON + GAS_VALVE CLOSE).
 *
 * Tests MongoDB ignorés si SBE_TEST_MONGODB_URI n'est pas défini (sauf le test structurel).
 */
class IncidentDetectionServiceTest {

    // 102 : salle voisine de 101 sur le MÊME étage, propre à ce test (les salles touchées par un incident sont
    // celles de l'étage d'origine, IncidentAdvisor.affectedRoomIds) ; 201 est à l'étage 2.
    private static final Map<String, Room> ROOMS = Map.of(
            "101", new Room("101", "building-1", "101", 1, 0, 0, 10, 10, "exit-1"),
            "102", new Room("102", "building-1", "102", 1, 10, 0, 10, 10, "exit-1"),
            "201", new Room("201", "building-1", "201", 2, 10, 0, 10, 10, "exit-1"));

    private MongoClient client;
    private MongoCollection<Document> collection;
    private RecordingEvent<IncidentChanged> changed;
    private RecordingEvent<IncidentDetected> detected;
    private IncidentService incidents;
    private IncidentDetectionService detection;

    private void connectMongo() throws Exception {
        String uri = System.getenv("SBE_TEST_MONGODB_URI");
        Assumptions.assumeTrue(uri != null && !uri.isBlank(),
                "SBE_TEST_MONGODB_URI non défini : tests MongoDB ignorés");
        client = MongoClients.create(uri);
        collection = client.getDatabase("sbe_test")
                .getCollection("incidents_" + UUID.randomUUID().toString().replace("-", ""));
        changed = new RecordingEvent<>();
        detected = new RecordingEvent<>();
        incidents = new IncidentService();
        incidents.init(collection, changed, detected);
        detection = new IncidentDetectionService();
        inject(detection, "incidentService", incidents);
        inject(detection, "roomRepository", roomRepository());
    }

    @BeforeEach
    void setUp(org.junit.jupiter.api.TestInfo info) throws Exception {
        if (!info.getTestMethod().orElseThrow().getName().startsWith("structural")) {
            connectMongo();
        }
    }

    @AfterEach
    void tearDown() {
        if (collection != null) {
            collection.drop();
        }
        if (client != null) {
            client.close();
        }
    }

    private static void inject(Object target, String field, Object value) throws Exception {
        Field f = target.getClass().getDeclaredField(field);
        f.setAccessible(true);
        f.set(target, value);
    }

    private static RoomRepository roomRepository() {
        return (RoomRepository) Proxy.newProxyInstance(
                RoomRepository.class.getClassLoader(),
                new Class<?>[] {RoomRepository.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "findById" -> Optional.ofNullable(ROOMS.get((String) args[0]));
                    case "findAll" -> ROOMS.values().stream();
                    case "toString" -> "RoomRepository de test";
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private static Detection reading(String roomId, String type, String severity, boolean occupied) {
        String sensor = (type.equals(Detection.FIRE) ? "fire-" : "gas-") + roomId;
        return new Detection("building-1", roomId, sensor, type, severity, occupied,
                "mesure de test", System.currentTimeMillis());
    }

    private long incidentsOf(String roomId, String type) {
        return collection.countDocuments(new Document("roomId", roomId).append("type", type));
    }

    // 1 + 8. Signalement manuel seul.
    @Test
    void manualReportAloneTriggersNoAutomaticReaction() {
        incidents.saveReported("building-1", "101", Detection.FIRE, "fumée");

        assertEquals(0, detected.fired.size());
        assertEquals(List.of("CREATED"), changed.fired.stream().map(IncidentChanged::change).toList());
    }

    // 2. Signalement manuel FIRE puis détection FIRE (même sévérité : ancien chemin « rien à faire »).
    @Test
    void manualFireThenSensorFireTriggersAutomaticReactionOnce() {
        Incident reported = incidents.saveReported("building-1", "101", Detection.FIRE, "fumée");

        Incident result = detection.openOrUpdate(reading("101", Detection.FIRE, "MEDIUM", false));

        assertEquals(reported.getId(), result.getId());
        assertEquals(1, detected.fired.size());
        assertEquals(Detection.FIRE, detected.fired.get(0).incident().getType());
        assertEquals("101", detected.fired.get(0).incident().getRoomId());
        assertEquals(1, incidentsOf("101", Detection.FIRE));
        Incident stored = incidents.findById(reported.getId()).orElseThrow();
        assertEquals("fire-101", stored.getSensorId());
        assertEquals(List.of("101", "102"), stored.getAffectedRoomIds(), "salle d'origine puis voisine du même étage");

        detection.openOrUpdate(reading("101", Detection.FIRE, "MEDIUM", false));
        assertEquals(1, detected.fired.size());
    }

    // 3. Signalement manuel GAS_LEAK puis détection GAS_LEAK.
    @Test
    void manualGasLeakThenSensorGasLeakTriggersAutomaticReactionOnce() {
        Incident reported = incidents.saveReported("building-1", "201", Detection.GAS_LEAK, "odeur de gaz");

        detection.openOrUpdate(reading("201", Detection.GAS_LEAK, "HIGH", false));
        detection.openOrUpdate(reading("201", Detection.GAS_LEAK, "HIGH", false));

        assertEquals(1, detected.fired.size());
        assertEquals(Detection.GAS_LEAK, detected.fired.get(0).incident().getType());
        assertEquals(reported.getId(), detected.fired.get(0).incident().getId());
        assertEquals(1, incidentsOf("201", Detection.GAS_LEAK));
        assertEquals("HIGH", incidents.findById(reported.getId()).orElseThrow().getSeverity());
    }

    // 4 + 7. Incident automatique existant : pas de répétition ; sévérité et occupation mises à jour.
    @Test
    void existingDetectedIncidentIsUpdatedWithoutRetriggering() {
        Incident first = detection.openOrUpdate(reading("101", Detection.FIRE, "MEDIUM", false));
        assertEquals(1, detected.fired.size());

        detection.openOrUpdate(reading("101", Detection.FIRE, "MEDIUM", false));
        detection.openOrUpdate(reading("101", Detection.FIRE, "LOW", false));
        Incident worse = detection.openOrUpdate(reading("101", Detection.FIRE, "CRITICAL", false));
        Incident occupied = detection.openOrUpdate(reading("101", Detection.FIRE, "HIGH", true));

        assertEquals(1, detected.fired.size());
        assertEquals(first.getId(), worse.getId());
        assertEquals("CRITICAL", worse.getSeverity());
        assertEquals("CRITICAL", occupied.getSeverity());
        assertTrue(occupied.isOccupied());
        assertEquals(1, incidentsOf("101", Detection.FIRE));
        long updates = changed.fired.stream().filter(e -> "UPDATED".equals(e.change())).count();
        assertEquals(2, updates);
    }

    // 5. Incident ACKNOWLEDGED : pas de nouvel incident ni de nouvelle réaction ; statut conservé.
    @Test
    void acknowledgedIncidentStaysAcknowledgedAndIsNotRetriggered() {
        Incident first = detection.openOrUpdate(reading("101", Detection.FIRE, "MEDIUM", false));
        incidents.updateStatus(first.getId(), "ACKNOWLEDGED");

        Incident after = detection.openOrUpdate(reading("101", Detection.FIRE, "HIGH", false));

        assertEquals(1, detected.fired.size());
        assertEquals(first.getId(), after.getId());
        assertEquals("ACKNOWLEDGED", after.getStatus());
        assertEquals("HIGH", after.getSeverity());
        assertEquals(1, incidentsOf("101", Detection.FIRE));
    }

    // 5 bis. Signalement manuel ACKNOWLEDGED puis première détection : réaction déclenchée une fois.
    @Test
    void acknowledgedManualReportConfirmedBySensorTriggersOnce() {
        Incident reported = incidents.saveReported("building-1", "101", Detection.GAS_LEAK, "odeur");
        incidents.updateStatus(reported.getId(), "ACKNOWLEDGED");

        Incident after = detection.openOrUpdate(reading("101", Detection.GAS_LEAK, "MEDIUM", false));
        detection.openOrUpdate(reading("101", Detection.GAS_LEAK, "MEDIUM", false));

        assertEquals(1, detected.fired.size());
        assertEquals("ACKNOWLEDGED", after.getStatus());
    }

    // Incident résolu : une nouvelle détection ouvre un nouvel incident (règle existante conservée).
    @Test
    void resolvedIncidentIsFollowedByANewDetectedIncident() {
        Incident first = detection.openOrUpdate(reading("101", Detection.FIRE, "MEDIUM", false));
        incidents.updateStatus(first.getId(), "RESOLVED");

        Incident second = detection.openOrUpdate(reading("101", Detection.FIRE, "MEDIUM", false));

        assertFalse(first.getId().equals(second.getId()));
        assertEquals(2, detected.fired.size());
    }

    // Signalement manuel et incident détecté coexistants : l'incident détecté est mis à jour, pas de relance.
    @Test
    void detectionPrefersAlreadyDetectedIncidentOverLaterManualReport() {
        Incident auto = detection.openOrUpdate(reading("101", Detection.FIRE, "MEDIUM", false));
        incidents.saveReported("building-1", "101", Detection.FIRE, "signalé après la détection");

        Incident result = detection.openOrUpdate(reading("101", Detection.FIRE, "HIGH", false));

        assertEquals(auto.getId(), result.getId());
        assertEquals(1, detected.fired.size());
    }

    // 6. Détections simultanées : un seul incident, un seul déclenchement.
    @Test
    void concurrentDetectionsCreateOneIncidentAndTriggerOnce() throws Exception {
        incidents.saveReported("building-1", "201", Detection.FIRE, "fumée");
        int threads = 16;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<Incident>> results = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                String room = i % 2 == 0 ? "101" : "201";  // 101 : nouvel incident ; 201 : signalement
                results.add(pool.submit(() -> {
                    start.await();
                    return detection.openOrUpdate(reading(room, Detection.FIRE, "HIGH", false));
                }));
            }
            start.countDown();
            for (Future<Incident> result : results) {
                assertNotNull(result.get(60, TimeUnit.SECONDS));
            }
        } finally {
            pool.shutdownNow();
        }

        assertEquals(1, incidentsOf("101", Detection.FIRE));
        assertEquals(1, incidentsOf("201", Detection.FIRE));
        assertEquals(2, detected.fired.size());
        assertEquals(2, detected.fired.stream().map(e -> e.incident().getRoomId()).distinct().count());
    }

    // §1. Texte de l'occupant conservé à travers la chaîne de détection.
    @Test
    void humanReportTextSurvivesSensorConfirmationAndUpdates() {
        Incident reported = incidents.saveReported("building-1", "101", Detection.FIRE, "fumée près de l'ascenseur");

        detection.openOrUpdate(reading("101", Detection.FIRE, "MEDIUM", false));
        detection.openOrUpdate(reading("101", Detection.FIRE, "CRITICAL", true));

        Incident stored = incidents.findById(reported.getId()).orElseThrow();
        assertEquals("fumée près de l'ascenseur", stored.getReportedDescription());
        assertEquals(reported.getReportedAt(), stored.getReportedAt());
        assertNotNull(stored.getDetectionDescription());
        assertEquals(stored.getDetectionDescription(), stored.getDescription());
        assertFalse(stored.getDetectionDescription().contains("ascenseur"));
        assertTrue(stored.getDetectedAt() >= stored.getReportedAt());
        assertEquals(1, detected.fired.size());
    }

    // RESOLVED n'est jamais réactivé : la détection suivante ouvre un nouvel incident.
    @Test
    void resolvedIncidentIsNeverReactivated() {
        Incident first = detection.openOrUpdate(reading("101", Detection.GAS_LEAK, "HIGH", false));
        incidents.updateStatus(first.getId(), "RESOLVED");

        detection.openOrUpdate(reading("101", Detection.GAS_LEAK, "CRITICAL", true));

        Incident old = incidents.findById(first.getId()).orElseThrow();
        assertEquals("RESOLVED", old.getStatus());
        assertEquals("HIGH", old.getSeverity());
        assertEquals(2, incidentsOf("101", Detection.GAS_LEAK));
    }

    /** Autre instance de l'application : services distincts (verrous distincts), même base. */
    private IncidentDetectionService otherInstance(RecordingEvent<IncidentDetected> otherDetected)
            throws Exception {
        IncidentService otherIncidents = new IncidentService();
        otherIncidents.init(collection, new RecordingEvent<>(), otherDetected);
        IncidentDetectionService other = new IncidentDetectionService();
        inject(other, "incidentService", otherIncidents);
        inject(other, "roomRepository", roomRepository());
        return other;
    }

    // §3. Deux instances traitent les mêmes lectures : un incident, un déclenchement, aucune erreur.
    @Test
    void twoInstancesProcessingTheSameReadingsTriggerOnce() throws Exception {
        RecordingEvent<IncidentDetected> otherDetected = new RecordingEvent<>();
        IncidentDetectionService other = otherInstance(otherDetected);
        incidents.saveReported("building-1", "201", Detection.GAS_LEAK, "odeur");

        for (int round = 0; round < 10; round++) {
            ExecutorService pool = Executors.newFixedThreadPool(4);
            CountDownLatch start = new CountDownLatch(1);
            List<Future<Incident>> results = new ArrayList<>();
            try {
                for (IncidentDetectionService instance : List.of(detection, other, detection, other)) {
                    for (String room : List.of("101", "201")) {
                        results.add(pool.submit(() -> {
                            start.await();
                            return instance.openOrUpdate(reading(room, Detection.GAS_LEAK, "HIGH", false));
                        }));
                    }
                }
                start.countDown();
                for (Future<Incident> result : results) {
                    assertNotNull(result.get(60, TimeUnit.SECONDS));
                }
            } finally {
                pool.shutdownNow();
            }
        }

        assertEquals(1, incidentsOf("101", Detection.GAS_LEAK));
        assertEquals(1, incidentsOf("201", Detection.GAS_LEAK));
        assertEquals(2, detected.fired.size() + otherDetected.fired.size());
    }

    // §3. Signalement manuel et détection simultanés : aucune détection perdue, un seul déclenchement.
    // Limite assumée : selon l'ordre, le signalement peut rester un incident distinct (2 documents).
    @Test
    void simultaneousManualReportAndDetectionNeverLoseOrDuplicateTheReaction() throws Exception {
        for (int round = 0; round < 20; round++) {
            String room = (round % 2 == 0) ? "101" : "201";
            String type = round < 10 ? Detection.FIRE : Detection.GAS_LEAK;
            collection.deleteMany(new Document());
            detected.fired.clear();
            ExecutorService pool = Executors.newFixedThreadPool(2);
            CountDownLatch start = new CountDownLatch(1);
            try {
                Future<?> manual = pool.submit(() -> {
                    start.await();
                    return incidents.saveReported("building-1", room, type, "signalement");
                });
                Future<?> sensor = pool.submit(() -> {
                    start.await();
                    return detection.openOrUpdate(reading(room, type, "HIGH", false));
                });
                start.countDown();
                manual.get(30, TimeUnit.SECONDS);
                sensor.get(30, TimeUnit.SECONDS);
            } finally {
                pool.shutdownNow();
            }
            detection.openOrUpdate(reading(room, type, "HIGH", false));

            assertEquals(1, detected.fired.size(), "round " + round);
            long total = incidentsOf(room, type);
            assertTrue(total == 1 || total == 2, "round " + round + " : " + total);
            assertEquals(1, collection.countDocuments(new Document("roomId", room)
                    .append("type", type).append("detectedAt", new Document("$ne", null))));
        }
    }

    // §3. Un administrateur résout pendant les détections : jamais réactivé, aucune détection perdue.
    @Test
    void adminResolvingDuringDetectionsNeverReactivatesTheIncident() throws Exception {
        for (int round = 0; round < 10; round++) {
            collection.deleteMany(new Document());
            detected.fired.clear();
            Incident first = detection.openOrUpdate(reading("101", Detection.FIRE, "MEDIUM", false));
            ExecutorService pool = Executors.newFixedThreadPool(3);
            CountDownLatch start = new CountDownLatch(1);
            try {
                Future<?> admin = pool.submit(() -> {
                    start.await();
                    return incidents.updateStatus(first.getId(), "RESOLVED");
                });
                Future<?> s1 = pool.submit(() -> {
                    start.await();
                    return detection.openOrUpdate(reading("101", Detection.FIRE, "CRITICAL", true));
                });
                start.countDown();
                admin.get(30, TimeUnit.SECONDS);
                s1.get(30, TimeUnit.SECONDS);
            } finally {
                pool.shutdownNow();
            }
            detection.openOrUpdate(reading("101", Detection.FIRE, "HIGH", false));

            assertEquals("RESOLVED", incidents.findById(first.getId()).orElseThrow().getStatus());
            // Le danger persiste après la résolution : un incident actif détecté existe à nouveau.
            assertEquals(1, incidents.findUnresolved("101", Detection.FIRE).size());
            assertEquals(2, detected.fired.size(), "round " + round);
        }
    }

    // Structure : seules les détections atteignent les actionneurs.
    @Test
    void structuralActuatorsObserveOnlyIncidentDetected() {
        List<Class<?>> observed = new ArrayList<>();
        for (Method m : MqttActuatorService.class.getDeclaredMethods()) {
            for (Parameter p : m.getParameters()) {
                if (p.isAnnotationPresent(Observes.class)) {
                    observed.add(p.getType());
                }
            }
        }
        assertEquals(List.of(IncidentDetected.class), observed,
                "MqttActuatorService ne doit observer que IncidentDetected : " + Arrays.toString(observed.toArray()));
    }
}
