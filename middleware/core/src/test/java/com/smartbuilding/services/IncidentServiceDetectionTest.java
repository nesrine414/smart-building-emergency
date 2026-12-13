package com.smartbuilding.services;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoCollection;
import com.smartbuilding.entities.Incident;
import com.smartbuilding.events.IncidentChanged;
import com.smartbuilding.events.IncidentDetected;
import java.util.ArrayList;
import java.util.List;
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
 * Séparation signalement manuel / détection par capteur dans IncidentService.
 *
 * Tests d'intégration sur un vrai MongoDB (mises à jour conditionnelles atomiques) : ignorés si
 * SBE_TEST_MONGODB_URI n'est pas défini, par ex. SBE_TEST_MONGODB_URI=mongodb://localhost:27017.
 */
class IncidentServiceDetectionTest {

    private MongoClient client;
    private MongoCollection<Document> collection;
    private RecordingEvent<IncidentChanged> changed;
    private RecordingEvent<IncidentDetected> detected;
    private IncidentService service;

    @BeforeEach
    void setUp() {
        String uri = System.getenv("SBE_TEST_MONGODB_URI");
        Assumptions.assumeTrue(uri != null && !uri.isBlank(),
                "SBE_TEST_MONGODB_URI non défini : tests MongoDB ignorés");
        client = MongoClients.create(uri);
        collection = client.getDatabase("sbe_test")
                .getCollection("incidents_" + UUID.randomUUID().toString().replace("-", ""));
        changed = new RecordingEvent<>();
        detected = new RecordingEvent<>();
        service = new IncidentService();
        service.init(collection, changed, detected);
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

    private Incident detectedUpdateOf(Incident stored, String severity, String sensorId) {
        Incident copy = service.findById(stored.getId()).orElseThrow();
        copy.setSeverity(severity);
        copy.setSensorId(sensorId);
        copy.setDescription("détection " + sensorId);
        return copy;
    }

    private Incident newDetection(String type) {
        Incident incident = new Incident();
        incident.setBuildingId("building-1");
        incident.setRoomId("101");
        incident.setSensorId("sensor-1");
        incident.setType(type);
        incident.setSeverity("HIGH");
        incident.setDescription("détection");
        incident.setAffectedRoomIds(List.of("101"));
        return incident;
    }

    @Test
    void manualReportFiresIncidentChangedButNeverIncidentDetected() {
        Incident reported = service.saveReported("building-1", "101", "FIRE", "fumée dans le couloir");

        assertEquals(1, changed.fired.size());
        assertEquals("CREATED", changed.fired.get(0).change());
        assertEquals(reported.getId(), changed.fired.get(0).incident().getId());
        assertEquals(0, detected.fired.size());
        Incident stored = service.findById(reported.getId()).orElseThrow();
        assertNull(stored.getDetectedAt());
        assertNull(stored.getSensorId());
    }

    @Test
    void newDetectedIncidentFiresCreatedAndDetectedOnce() {
        Incident saved = service.saveDetected(newDetection("GAS_LEAK"));

        assertEquals(List.of("CREATED"), changed.fired.stream().map(IncidentChanged::change).toList());
        assertEquals(1, detected.fired.size());
        assertNotNull(service.findById(saved.getId()).orElseThrow().getDetectedAt());
    }

    @Test
    void firstSensorConfirmationOfManualReportFiresDetectedOnceThenNeverAgain() {
        for (String type : List.of("FIRE", "GAS_LEAK")) {
            detected.fired.clear();
            Incident reported = service.saveReported("building-1", "101", type, "signalement");

            Incident confirmed = service.saveDetected(detectedUpdateOf(reported, "HIGH", "sensor-1"));
            assertEquals(1, detected.fired.size(), type);
            assertEquals(reported.getId(), detected.fired.get(0).incident().getId(), type);
            assertEquals(type, detected.fired.get(0).incident().getType(), type);
            assertNotNull(confirmed.getDetectedAt(), type);

            // Mises à jour suivantes (sévérité) : aucune nouvelle réaction.
            Incident again = service.saveDetected(detectedUpdateOf(reported, "CRITICAL", "sensor-2"));
            assertEquals(1, detected.fired.size(), type);
            assertEquals("CRITICAL", again.getSeverity(), type);
            assertEquals("sensor-2", again.getSensorId(), type);
        }
        assertEquals(1, collection.countDocuments(new Document("type", "FIRE")));
        assertEquals(1, collection.countDocuments(new Document("type", "GAS_LEAK")));
    }

    @Test
    void acknowledgedManualReportConfirmedBySensorFiresDetectedAndKeepsStatus() {
        Incident reported = service.saveReported("building-1", "101", "FIRE", "signalement");
        service.updateStatus(reported.getId(), "ACKNOWLEDGED");

        Incident confirmed = service.saveDetected(detectedUpdateOf(reported, "HIGH", "sensor-1"));

        assertEquals(1, detected.fired.size());
        assertEquals("ACKNOWLEDGED", confirmed.getStatus());
    }

    @Test
    void concurrentConfirmationsOfTheSameManualReportFireDetectedExactlyOnce() throws Exception {
        Incident reported = service.saveReported("building-1", "101", "FIRE", "signalement");
        int threads = 16;
        List<Incident> copies = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            copies.add(detectedUpdateOf(reported, "HIGH", "sensor-" + i));
        }
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<Incident>> results = new ArrayList<>();
            for (Incident copy : copies) {
                results.add(pool.submit(() -> {
                    start.await();
                    return service.saveDetected(copy);
                }));
            }
            start.countDown();
            for (Future<Incident> result : results) {
                assertNotNull(result.get(30, TimeUnit.SECONDS));
            }
        } finally {
            pool.shutdownNow();
        }

        assertEquals(1, detected.fired.size());
        assertEquals(1, collection.countDocuments());
    }

    @Test
    void detectionUpdateDoesNotOverwriteStatusChangedMeanwhile() {
        Incident created = service.saveDetected(newDetection("FIRE"));
        Incident stale = service.findById(created.getId()).orElseThrow();  // lu avec OPEN

        service.updateStatus(created.getId(), "ACKNOWLEDGED");
        stale.setSeverity("CRITICAL");
        Incident saved = service.saveDetected(stale);

        assertEquals("ACKNOWLEDGED", saved.getStatus());
        assertEquals("ACKNOWLEDGED", service.findById(created.getId()).orElseThrow().getStatus());
        assertEquals("CRITICAL", saved.getSeverity());
        assertEquals(1, detected.fired.size());
    }

    @Test
    void incidentResolvedMeanwhileIsNotModifiedNorReannounced() {
        Incident reported = service.saveReported("building-1", "101", "FIRE", "signalement");
        Incident stale = detectedUpdateOf(reported, "HIGH", "sensor-1");
        service.updateStatus(reported.getId(), "RESOLVED");
        int changesBefore = changed.fired.size();

        Incident result = service.saveDetected(stale);

        assertEquals("RESOLVED", result.getStatus());
        assertEquals(0, detected.fired.size());
        assertEquals(changesBefore, changed.fired.size());
        assertNull(service.findById(reported.getId()).orElseThrow().getSensorId());
    }

    @Test
    void humanReportIsPreservedWhenASensorConfirmsIt() {
        Incident reported = service.saveReported("building-1", "101", "FIRE", "fumée dans le couloir");
        assertEquals("fumée dans le couloir", reported.getReportedDescription());
        assertEquals(reported.getTimestamp(), reported.getReportedAt());

        Incident confirmation = detectedUpdateOf(reported, "HIGH", "sensor-1");
        confirmation.setDescription("Fumée mesurée par sensor-1");
        confirmation.setDetectionDescription("Fumée mesurée par sensor-1");
        service.saveDetected(confirmation);
        Incident later = detectedUpdateOf(reported, "CRITICAL", "sensor-2");
        later.setDescription("Fumée mesurée par sensor-2");
        later.setDetectionDescription("Fumée mesurée par sensor-2");
        service.saveDetected(later);

        Incident stored = service.findById(reported.getId()).orElseThrow();
        assertEquals("fumée dans le couloir", stored.getReportedDescription());
        assertEquals(reported.getReportedAt(), stored.getReportedAt());
        assertEquals("Fumée mesurée par sensor-2", stored.getDetectionDescription());
        assertEquals("Fumée mesurée par sensor-2", stored.getDescription());
        assertNotNull(stored.getDetectedAt());
        assertTrue(stored.getDetectedAt() >= stored.getReportedAt());
        assertEquals(reported.getTimestamp(), stored.getTimestamp());
    }

    @Test
    void legacyManualReportKeepsItsTextWhenConfirmed() {
        collection.insertOne(new Document("_id", "legacy-manual")
                .append("buildingId", "building-1").append("roomId", "101")
                .append("sensorId", null).append("type", "GAS_LEAK")
                .append("severity", "MEDIUM").append("status", "OPEN")
                .append("description", "odeur de gaz signalée")
                .append("timestamp", 2000L).append("updatedAt", 2000L)
                .append("affectedRoomIds", List.of("101")));

        Incident legacy = service.findById("legacy-manual").orElseThrow();
        assertEquals("odeur de gaz signalée", legacy.getReportedDescription());
        assertEquals(2000L, legacy.getReportedAt());
        assertNull(legacy.getDetectedAt());

        legacy.setSensorId("gas-1");
        legacy.setDescription("Gaz mesuré");
        legacy.setDetectionDescription("Gaz mesuré");
        service.saveDetected(legacy);

        Document raw = collection.find(new Document("_id", "legacy-manual")).first();
        assertEquals("odeur de gaz signalée", raw.getString("reportedDescription"));
        assertEquals(2000L, raw.get("reportedAt", Number.class).longValue());
        assertEquals(1, detected.fired.size());
    }

    @Test
    void uniqueIndexOnActiveDetectionExists() {
        Document index = collection.listIndexes().into(new ArrayList<>()).stream()
                .filter(i -> "active_detection".equals(i.getString("name")))
                .findFirst().orElseThrow();
        assertTrue(index.getBoolean("unique"));
        assertNotNull(index.get("partialFilterExpression"));
    }

    /** Deuxième « instance » de l'application : autre IncidentService sur la même collection. */
    private IncidentService otherInstance(RecordingEvent<IncidentDetected> otherDetected) {
        IncidentService other = new IncidentService();
        other.init(collection, new RecordingEvent<>(), otherDetected);
        return other;
    }

    @Test
    void secondInstanceCannotOpenASecondActiveDetectedIncident() {
        RecordingEvent<IncidentDetected> otherDetected = new RecordingEvent<>();
        IncidentService other = otherInstance(otherDetected);
        Incident first = service.saveDetected(newDetection("FIRE"));

        assertThrows(DuplicateActiveIncidentException.class,
                () -> other.saveDetected(newDetection("FIRE")));
        assertEquals(1, collection.countDocuments());
        assertEquals(0, otherDetected.fired.size());

        // Une fois résolu, la clé est libérée : un nouvel incident peut être ouvert.
        service.updateStatus(first.getId(), "RESOLVED");
        assertNull(collection.find(new Document("_id", first.getId())).first()
                .get(IncidentService.DETECTION_KEY));
        other.saveDetected(newDetection("FIRE"));
        assertEquals(1, otherDetected.fired.size());
    }

    @Test
    void manualReportCannotBeConfirmedWhileAnotherInstanceHoldsTheActiveDetection() {
        Incident reported = service.saveReported("building-1", "101", "FIRE", "signalement");
        RecordingEvent<IncidentDetected> otherDetected = new RecordingEvent<>();
        otherInstance(otherDetected).saveDetected(newDetection("FIRE"));

        assertThrows(DuplicateActiveIncidentException.class,
                () -> service.saveDetected(detectedUpdateOf(reported, "HIGH", "sensor-1")));
        assertEquals(0, detected.fired.size());
        assertEquals(1, otherDetected.fired.size());
        assertNull(service.findById(reported.getId()).orElseThrow().getDetectedAt());
    }

    @Test
    void concurrentAdminStatusChangesNeverReopenAResolvedIncident() throws Exception {
        for (int round = 0; round < 20; round++) {
            Incident incident = service.saveReported("building-1", String.valueOf(101 + round), "FIRE", "signalement");
            int threads = 8;
            ExecutorService pool = Executors.newFixedThreadPool(threads);
            CountDownLatch start = new CountDownLatch(1);
            List<Future<String>> results = new ArrayList<>();
            try {
                for (int i = 0; i < threads; i++) {
                    String target = i % 2 == 0 ? "ACKNOWLEDGED" : "RESOLVED";
                    results.add(pool.submit(() -> {
                        start.await();
                        try {
                            service.updateStatus(incident.getId(), target);
                            return target;
                        } catch (IllegalStateException refused) {
                            return "REFUSED";
                        }
                    }));
                }
                start.countDown();
                boolean resolvedOnce = false;
                for (Future<String> result : results) {
                    resolvedOnce |= "RESOLVED".equals(result.get(30, TimeUnit.SECONDS));
                }
                String finalStatus = service.findById(incident.getId()).orElseThrow().getStatus();
                if (resolvedOnce) {
                    assertEquals("RESOLVED", finalStatus, "round " + round);
                }
            } finally {
                pool.shutdownNow();
            }
        }
    }

    @Test
    void legacyDetectedIncidentWithoutDetectedAtIsNotReannounced() {
        collection.insertOne(new Document("_id", "legacy-1")
                .append("buildingId", "building-1").append("roomId", "101")
                .append("sensorId", "sensor-1").append("type", "FIRE")
                .append("severity", "HIGH").append("status", "OPEN")
                .append("timestamp", 1000L).append("updatedAt", 1000L)
                .append("affectedRoomIds", List.of("101")));

        Incident legacy = service.findById("legacy-1").orElseThrow();
        assertEquals(1000L, legacy.getDetectedAt());
        legacy.setSeverity("CRITICAL");
        service.saveDetected(legacy);

        assertEquals(0, detected.fired.size());
        assertTrue(changed.fired.stream().allMatch(e -> "UPDATED".equals(e.change())));
    }
}
