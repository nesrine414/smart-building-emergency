package com.smartbuilding.services;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.Filters;
import com.smartbuilding.detection.Detection;
import com.smartbuilding.entities.Building;
import com.smartbuilding.entities.Room;
import com.smartbuilding.events.IncidentChanged;
import com.smartbuilding.events.IncidentDetected;
import com.smartbuilding.repositories.BuildingRepository;
import com.smartbuilding.repositories.RoomRepository;
import jakarta.json.bind.Jsonb;
import jakarta.json.bind.JsonbBuilder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;

/**
 * Plusieurs instances backend (chacune son IncidentService, son moteur de détection, son service
 * d'actionneurs et son client MQTT) partagent la même collection MongoDB réelle, comme deux WildFly derrière
 * le même broker avec des abonnements non partagés : chaque instance reçoit chaque mesure.
 *
 * Exigence vérifiée : une commande d'actionneur n'est publiée qu'une fois au total, quelle que soit
 * l'instance, en cas de concurrence, de répétition et de redistribution après reconnexion. Ce n'est pas la
 * déduplication des mesures qui le garantit, mais la transition d'état atomique de l'incident dans MongoDB
 * (insertion protégée par l'index unique active_detection, ou réservation conditionnelle de la première
 * détection) : seule l'instance qui gagne la transition émet IncidentDetected.
 *
 * Ignoré si SBE_TEST_MONGODB_URI n'est pas défini.
 */
class ActuatorMultiInstanceTest {

    private static final int INSTANCES = 3;
    private static final int THREADS_PER_INSTANCE = 8;

    private final Jsonb jsonb = JsonbBuilder.create();
    private MongoClient client;
    private MongoCollection<Document> collection;
    private final List<Instance> instances = new ArrayList<>();

    /** Une instance backend complète, sans conteneur CDI. */
    private final class Instance {
        final MqttActuatorServiceTest.CapturingMqtt mqtt = new MqttActuatorServiceTest.CapturingMqtt();
        final IncidentService incidents = new IncidentService();
        final IncidentDetectionService detection = new IncidentDetectionService();

        Instance(RoomRepository rooms, BuildingRepository buildings) throws Exception {
            ActuatorStateService states = new ActuatorStateService();
            MqttActuatorServiceTest.inject(states, "actuatorChanged", new RecordingEvent<>());
            MqttActuatorService actuators = new MqttActuatorService();
            MqttActuatorServiceTest.inject(actuators, "mqtt", mqtt);
            MqttActuatorServiceTest.inject(actuators, "states", states);
            MqttActuatorServiceTest.inject(actuators, "roomRepository", rooms);
            MqttActuatorServiceTest.inject(actuators, "buildingRepository", buildings);
            incidents.init(collection, new RecordingEvent<IncidentChanged>(),
                    new ActuatorChainTest.DeliveringEvent<IncidentDetected>(actuators::onIncidentDetected));
            MqttActuatorServiceTest.inject(detection, "incidentService", incidents);
            MqttActuatorServiceTest.inject(detection, "roomRepository", rooms);
        }
    }

    @BeforeEach
    void setUp() throws Exception {
        String uri = System.getenv("SBE_TEST_MONGODB_URI");
        Assumptions.assumeTrue(uri != null && !uri.isBlank(), "SBE_TEST_MONGODB_URI non défini : test ignoré");
        client = MongoClients.create(uri);
        collection = client.getDatabase("sbe_test").getCollection("incidents_" + UUID.randomUUID().toString().replace("-", ""));
        Map<String, Room> rooms = new HashMap<>();
        for (Room room : BuildingManager.REFERENCE_ROOMS) {
            rooms.put(room.getId(), room);
        }
        RoomRepository roomRepository = MqttActuatorServiceTest.repository(RoomRepository.class, rooms);
        BuildingRepository buildingRepository = MqttActuatorServiceTest.repository(BuildingRepository.class,
                Map.of("bld-01", new Building("bld-01", "Main Tower", "adresse", 12)));
        for (int i = 0; i < INSTANCES; i++) {
            instances.add(new Instance(roomRepository, buildingRepository));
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

    private static Detection reading(String room, String type, String severity) {
        return new Detection("bld-01", room, type.toLowerCase() + "-" + room, type, severity, false, "test",
                System.currentTimeMillis());
    }

    /** Commandes publiées par toutes les instances pour une salle : "ACTIONNEUR ACTION incidentId". */
    private List<String> allCommands(String room) {
        List<String> commands = new ArrayList<>();
        for (Instance instance : instances) {
            for (String[] p : instance.mqtt.published) {
                if (p[0].equals("smartbuilding/bld-01/" + room + "/cmd")) {
                    Map<?, ?> b = jsonb.fromJson(p[1], Map.class);
                    commands.add(b.get("actuator") + " " + b.get("action") + " " + b.get("incidentId"));
                }
            }
        }
        commands.sort(null);
        return commands;
    }

    private static List<String> pairWithoutIds(List<String> commands) {
        return commands.stream().map(c -> c.substring(0, c.lastIndexOf(' '))).sorted().toList();
    }

    /** Toutes les instances, plusieurs fils chacune, reçoivent la même détection au même instant. */
    private void concurrently(Detection detection) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(INSTANCES * THREADS_PER_INSTANCE);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        for (Instance instance : instances) {
            for (int t = 0; t < THREADS_PER_INSTANCE; t++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    instance.detection.openOrUpdate(detection);
                    return null;
                }));
            }
        }
        start.countDown();
        for (Future<?> f : futures) {
            f.get(30, TimeUnit.SECONDS); // une exception d'une instance ferait échouer le test
        }
        pool.shutdown();
    }

    @RepeatedTest(5)
    void concurrentFirstDetection_onAllInstances_commandsPublishedOnceInTotal() throws Exception {
        concurrently(reading("room-301", Detection.GAS_LEAK, "HIGH"));

        List<String> commands = allCommands("room-301");
        assertEquals(List.of("GAS_VALVE CLOSE", "VENTILATION ON"), pairWithoutIds(commands));
        assertEquals(1, commands.stream().map(c -> c.substring(c.lastIndexOf(' ') + 1)).distinct().count(),
                "commandes rattachées au même incident");
        assertEquals(1, collection.countDocuments(Filters.ne("status", "RESOLVED")), "un seul incident actif");
    }

    @RepeatedTest(5)
    void concurrentFirstConfirmationOfAManualReport_commandsPublishedOnceInTotal() throws Exception {
        instances.get(0).incidents.saveReported("bld-01", "room-101", Detection.FIRE, "fumée dans le couloir");
        concurrently(reading("room-101", Detection.FIRE, "HIGH"));

        assertEquals(List.of("EMERGENCY_EXIT OPEN", "SIREN ON"), pairWithoutIds(allCommands("room-101")));
        assertEquals(1, collection.countDocuments());
    }

    @Test
    void repetitionAndRedeliveryAfterReconnection_noNewCommand() throws Exception {
        concurrently(reading("room-201", Detection.FIRE, "MEDIUM"));
        List<String> first = allCommands("room-201");
        assertEquals(2, first.size());

        // Après une reconnexion, le broker redistribue les mesures en attente à chaque instance ;
        // la sévérité monte, l'occupation change : mise à jour de l'incident, sans nouvelle commande.
        for (int i = 0; i < 20; i++) {
            for (Instance instance : instances) {
                instance.detection.openOrUpdate(reading("room-201", Detection.FIRE, i < 10 ? "MEDIUM" : "CRITICAL"));
            }
        }
        concurrently(reading("room-201", Detection.FIRE, "CRITICAL"));
        assertEquals(first, allCommands("room-201"), "aucune commande supplémentaire");
    }

    @Test
    void resolvedThenDetectedAgain_isANewIncident_withExactlyOneNewPairOfCommands() throws Exception {
        concurrently(reading("room-301", Detection.GAS_LEAK, "HIGH"));
        String firstId = collection.find().first().getString("_id");
        instances.get(1).incidents.updateStatus(firstId, "RESOLVED");

        concurrently(reading("room-301", Detection.GAS_LEAK, "HIGH"));

        List<String> commands = allCommands("room-301");
        assertEquals(4, commands.size(), "une paire par incident");
        assertEquals(2, commands.stream().map(c -> c.substring(c.lastIndexOf(' ') + 1)).distinct().count());
        assertTrue(commands.stream().filter(c -> c.endsWith(firstId)).count() == 2);
    }
}
