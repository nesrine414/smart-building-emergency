package com.smartbuilding.services;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoCollection;
import com.smartbuilding.entities.SensorReading;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.bson.Document;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** GET /api/readings/latest : dernière mesure par (bâtiment, salle, capteur, Edge). MongoDB réel requis. */
class LatestReadingsServiceTest {

    private MongoClient client;
    private MongoCollection<Document> readings;
    private LatestReadingsService service;
    private final long now = 1_800_000_000_000L;

    @BeforeEach
    void setUp() {
        String uri = System.getenv("SBE_TEST_MONGODB_URI");
        Assumptions.assumeTrue(uri != null && !uri.isBlank(), "SBE_TEST_MONGODB_URI non défini : test ignoré");
        client = MongoClients.create(uri);
        readings = client.getDatabase("sbe_test").getCollection("readings_" + UUID.randomUUID().toString().replace("-", ""));
        service = new LatestReadingsService();
        service.init(readings);
    }

    @AfterEach
    void tearDown() {
        if (readings != null) readings.drop();
        if (client != null) client.close();
    }

    private void insert(String edgeId, String room, String sensor, long ageMs, double value) {
        Document d = new Document("_id", UUID.randomUUID().toString()).append("buildingId", "bld-01")
                .append("roomId", room).append("sensorId", sensor).append("type", "GAS").append("unit", "ppm")
                .append("timestamp", now - ageMs).append("value", value);
        if (edgeId != null) d.append("edgeId", edgeId);
        readings.insertOne(d);
    }

    @Test
    void latestPerSensorAndPerEdge_withLegacyReadingsKeptAsUnknownSource() {
        // Un Edge très bavard (étage 1) ne doit pas évincer les autres.
        for (int i = 0; i < 500; i++) insert("pi-etage-1", "room-101", "gas-101", i * 100L, 400 + i);
        insert("pi-etage-2", "room-201", "gas-201", 5_000, 520);
        insert("pi-etage-2", "room-201", "gas-201", 9_000, 510);
        insert("pi-etage-3", "room-301", "gas-301", 50 * 60_000L, 1800);  // Edge muet depuis 50 min
        insert(null, "room-101", "gas-101", 2 * 3_600_000L, 300);          // ancienne mesure sans edgeId
        insert("pi-etage-1", "room-101", "gas-101", 30 * 3_600_000L, 999); // hors fenêtre de 24 h

        List<SensorReading> latest = service.latestPerSensor(24, now);
        Map<String, Double> byKey = latest.stream().collect(Collectors.toMap(
                r -> r.getRoomId() + "|" + r.getSensorId() + "|" + r.getEdgeId(), SensorReading::getValue));

        assertEquals(Map.of(
                "room-101|gas-101|pi-etage-1", 400.0,
                "room-201|gas-201|pi-etage-2", 520.0,
                "room-301|gas-301|pi-etage-3", 1800.0,
                "room-101|gas-101|null", 300.0), byKey);
        assertNull(latest.stream().filter(r -> r.getValue() == 300.0).findFirst().orElseThrow().getEdgeId());
    }

    @Test
    void windowIsBounded() {
        insert("pi-etage-3", "room-301", "gas-301", 3 * 3_600_000L, 1800);
        assertEquals(0, service.latestPerSensor(1, now).size());
        assertEquals(1, service.latestPerSensor(4, now).size());
        assertEquals(1, service.latestPerSensor(10_000, now).size(), "plafonné à 168 h");
    }
}
