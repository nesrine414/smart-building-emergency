package com.smartbuilding.services;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoCollection;
import com.smartbuilding.detection.Detection;
import com.smartbuilding.entities.Building;
import com.smartbuilding.entities.Room;
import com.smartbuilding.events.IncidentChanged;
import com.smartbuilding.events.IncidentDetected;
import com.smartbuilding.repositories.BuildingRepository;
import com.smartbuilding.repositories.RoomRepository;
import jakarta.enterprise.event.Event;
import jakarta.enterprise.event.NotificationOptions;
import jakarta.enterprise.util.TypeLiteral;
import jakarta.json.bind.Jsonb;
import jakarta.json.bind.JsonbBuilder;
import java.lang.annotation.Annotation;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;
import org.bson.Document;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Chaîne complète sans conteneur CDI : signalement / détection -> IncidentService (MongoDB réel)
 * -> IncidentDetected -> MqttActuatorService -> commandes MQTT publiées (capturées).
 * Ignoré si SBE_TEST_MONGODB_URI n'est pas défini.
 */
class ActuatorChainTest {

    /** Événement CDI synchrone qui délivre à un observateur (comme @Observes). */
    static final class DeliveringEvent<T> implements Event<T> {
        private final Consumer<T> observer;
        DeliveringEvent(Consumer<T> observer) { this.observer = observer; }
        @Override public void fire(T event) { observer.accept(event); }
        @Override public <U extends T> CompletionStage<U> fireAsync(U event) { fire(event); return CompletableFuture.completedFuture(event); }
        @Override public <U extends T> CompletionStage<U> fireAsync(U event, NotificationOptions o) { return fireAsync(event); }
        @Override public Event<T> select(Annotation... q) { throw new UnsupportedOperationException(); }
        @Override public <U extends T> Event<U> select(Class<U> s, Annotation... q) { throw new UnsupportedOperationException(); }
        @Override public <U extends T> Event<U> select(TypeLiteral<U> s, Annotation... q) { throw new UnsupportedOperationException(); }
    }

    private final Jsonb jsonb = JsonbBuilder.create();
    private MongoClient client;
    private MongoCollection<Document> collection;
    private IncidentService incidents;
    private IncidentDetectionService detection;
    private MqttActuatorServiceTest.CapturingMqtt mqtt;

    @BeforeEach
    void setUp() throws Exception {
        String uri = System.getenv("SBE_TEST_MONGODB_URI");
        Assumptions.assumeTrue(uri != null && !uri.isBlank(), "SBE_TEST_MONGODB_URI non défini : test ignoré");
        client = MongoClients.create(uri);
        collection = client.getDatabase("sbe_test").getCollection("incidents_" + UUID.randomUUID().toString().replace("-", ""));

        Map<String, Room> rooms = new HashMap<>();
        for (Room room : BuildingManager.REFERENCE_ROOMS) rooms.put(room.getId(), room);
        Map<String, Building> buildings = Map.of("bld-01", new Building("bld-01", "Main Tower", "adresse", 12));
        RoomRepository roomRepository = MqttActuatorServiceTest.repository(RoomRepository.class, rooms);

        mqtt = new MqttActuatorServiceTest.CapturingMqtt();
        ActuatorStateService states = new ActuatorStateService();
        MqttActuatorServiceTest.inject(states, "actuatorChanged", new RecordingEvent<>());
        MqttActuatorService actuators = new MqttActuatorService();
        MqttActuatorServiceTest.inject(actuators, "mqtt", mqtt);
        MqttActuatorServiceTest.inject(actuators, "states", states);
        MqttActuatorServiceTest.inject(actuators, "roomRepository", roomRepository);
        MqttActuatorServiceTest.inject(actuators, "buildingRepository", MqttActuatorServiceTest.repository(BuildingRepository.class, buildings));

        incidents = new IncidentService();
        incidents.init(collection, new RecordingEvent<IncidentChanged>(), new DeliveringEvent<IncidentDetected>(actuators::onIncidentDetected));
        detection = new IncidentDetectionService();
        MqttActuatorServiceTest.inject(detection, "incidentService", incidents);
        MqttActuatorServiceTest.inject(detection, "roomRepository", roomRepository);
    }

    @AfterEach
    void tearDown() {
        if (collection != null) collection.drop();
        if (client != null) client.close();
    }

    private static Detection reading(String room, String type, String severity) {
        return new Detection("bld-01", room, type.toLowerCase() + "-" + room, type, severity, false, "test", System.currentTimeMillis());
    }

    private List<String> commands(String room) {
        return mqtt.published.stream()
                .filter(p -> p[0].equals("smartbuilding/bld-01/" + room + "/cmd"))
                .map(p -> { Map<?, ?> b = jsonb.fromJson(p[1], Map.class); return b.get("actuator") + " " + b.get("action"); })
                .sorted().toList();
    }

    @Test
    void manualReportAlone_noActuator() {
        incidents.saveReported("bld-01", "room-301", Detection.GAS_LEAK, "odeur de gaz");
        assertTrue(mqtt.published.isEmpty());
    }

    @Test
    void firstRealDetectionOnManualReport_triggersExactlyOnce_thenNoRepeat() {
        incidents.saveReported("bld-01", "room-301", Detection.GAS_LEAK, "odeur de gaz");

        detection.openOrUpdate(reading("room-301", Detection.GAS_LEAK, "MEDIUM"));
        assertEquals(List.of("GAS_VALVE CLOSE", "VENTILATION ON"), commands("room-301"));

        detection.openOrUpdate(reading("room-301", Detection.GAS_LEAK, "MEDIUM"));
        detection.openOrUpdate(reading("room-301", Detection.GAS_LEAK, "CRITICAL"));
        assertEquals(List.of("GAS_VALVE CLOSE", "VENTILATION ON"), commands("room-301"), "aucune répétition");
    }

    @Test
    void threeFloors_detectedIncidents_eachFloorGetsItsOwnCommands() {
        detection.openOrUpdate(reading("room-101", Detection.FIRE, "HIGH"));
        detection.openOrUpdate(reading("room-201", Detection.FIRE, "HIGH"));
        detection.openOrUpdate(reading("room-301", Detection.GAS_LEAK, "CRITICAL"));

        assertEquals(List.of("EMERGENCY_EXIT OPEN", "SIREN ON"), commands("room-101"));
        assertEquals(List.of("EMERGENCY_EXIT OPEN", "SIREN ON"), commands("room-201"));
        assertEquals(List.of("GAS_VALVE CLOSE", "VENTILATION ON"), commands("room-301"));
        assertEquals(6, mqtt.published.size());
    }
}
