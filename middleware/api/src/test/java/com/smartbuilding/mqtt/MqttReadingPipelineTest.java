package com.smartbuilding.mqtt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.smartbuilding.entities.SensorReading;
import com.smartbuilding.events.ReadingSaved;
import com.smartbuilding.repositories.SensorReadingRepository;
import com.smartbuilding.services.ReadingService;
import jakarta.enterprise.event.Event;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.eclipse.paho.client.mqttv3.MqttMessage;
import org.junit.jupiter.api.Test;

/**
 * Chaîne de réception réelle (MqttListener.messageArrived -> ReadingService.saveIfNew) avec un dépôt en
 * mémoire à identifiant unique (comme _id MongoDB) : déduplication sans perte de mesure légitime, et
 * contrôle de l'edgeId déclaré.
 */
class MqttReadingPipelineTest {

    /** Collection partagée (une base MongoDB pour toutes les instances backend). */
    private final Map<String, SensorReading> collection = new LinkedHashMap<>();

    /** Une instance backend : son listener, son ReadingService, ses événements diffusés. */
    private final class Backend {
        final List<ReadingSaved> broadcast = new ArrayList<>();
        final MqttListener listener = new MqttListener();
        final ReadingService readingService = new ReadingService();

        Backend() throws Exception {
            SensorReadingRepository repository = (SensorReadingRepository) Proxy.newProxyInstance(
                    SensorReadingRepository.class.getClassLoader(), new Class<?>[] {SensorReadingRepository.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "findById" -> Optional.ofNullable(collection.get((String) args[0]));
                        case "save" -> {
                            SensorReading r = (SensorReading) args[0];
                            collection.put(r.getId(), r); // save = upsert par _id
                            yield r;
                        }
                        case "toString" -> "collection de test";
                        default -> throw new UnsupportedOperationException(method.getName());
                    });
            @SuppressWarnings("unchecked")
            Event<ReadingSaved> event = (Event<ReadingSaved>) Proxy.newProxyInstance(
                    Event.class.getClassLoader(), new Class<?>[] {Event.class},
                    (proxy, method, args) -> {
                        if ("fire".equals(method.getName())) {
                            broadcast.add((ReadingSaved) args[0]);
                            return null;
                        }
                        throw new UnsupportedOperationException(method.getName());
                    });
            inject(readingService, "repository", repository);
            inject(readingService, "readingSavedEvent", event);
            inject(listener, "readingService", readingService);
        }

        /**
         * redelivery documente le cas testé : une redistribution QoS 1 porte les mêmes octets ; le drapeau
         * DUP n'est pas lu par l'application (MqttListener ne s'y fie pas), seul l'identifiant compte.
         */
        void receive(String topic, String payload, boolean redelivery) {
            MqttMessage message = new MqttMessage(payload.getBytes(StandardCharsets.UTF_8));
            message.setQos(1);
            listener.messageArrived(topic, message);
        }
    }

    private static void inject(Object target, String field, Object value) throws Exception {
        Class<?> type = target.getClass();
        while (type != null) {
            try {
                Field f = type.getDeclaredField(field);
                f.setAccessible(true);
                f.set(target, value);
                return;
            } catch (NoSuchFieldException e) {
                type = type.getSuperclass();
            }
        }
        throw new NoSuchFieldException(field);
    }

    private static final String GAS_301 = "smartbuilding/bld-01/room-301/GAS";

    private static String gas(String edgeId, double value, Long timestamp) {
        return "{" + (edgeId != null ? "\"edgeId\":\"" + edgeId + "\"," : "")
                + "\"sensorId\":\"gas-301\",\"type\":\"GAS\",\"value\":" + value + ",\"unit\":\"ppm\""
                + (timestamp != null ? ",\"timestamp\":" + timestamp : "") + "}";
    }

    private List<SensorReading> stored() {
        List<SensorReading> list = new ArrayList<>(collection.values());
        list.sort(Comparator.comparingLong(SensorReading::getTimestamp));
        return list;
    }

    // ---------- Déduplication ----------

    @Test
    void identicalRetransmission_isStoredAndBroadcastOnce() throws Exception {
        Backend backend = new Backend();
        backend.receive(GAS_301, gas("pi-etage-3", 412.5, 1000L), false);
        backend.receive(GAS_301, gas("pi-etage-3", 412.5, 1000L), true);

        assertEquals(1, collection.size());
        assertEquals(1, backend.broadcast.size());
    }

    @Test
    void successiveLegitimateReadings_areAllKept() throws Exception {
        Backend backend = new Backend();
        for (long t = 1000; t <= 5000; t += 1000) {
            backend.receive(GAS_301, gas("pi-etage-3", 412.5, t), false); // même valeur, horodatages différents
        }
        assertEquals(5, collection.size());
        assertEquals(5, backend.broadcast.size());
    }

    @Test
    void sameTimestamp_differentValues_areTwoReadings_noneIsDropped() throws Exception {
        Backend backend = new Backend();
        backend.receive(GAS_301, gas("pi-etage-3", 412.5, 1000L), false);
        backend.receive(GAS_301, gas("pi-etage-3", 980.0, 1000L), false);

        assertEquals(2, collection.size(), "une valeur différente au même horodatage n'est pas une redistribution");
        assertEquals(List.of(412.5, 980.0), stored().stream().map(SensorReading::getValue).sorted().toList());
    }

    @Test
    void outOfOrderArrival_keepsEveryReading_withItsOwnTimestamp() throws Exception {
        Backend backend = new Backend();
        backend.receive(GAS_301, gas("pi-etage-3", 3.0, 3000L), false);
        backend.receive(GAS_301, gas("pi-etage-3", 1.0, 1000L), false);
        backend.receive(GAS_301, gas("pi-etage-3", 2.0, 2000L), false);
        backend.receive(GAS_301, gas("pi-etage-3", 1.0, 1000L), true); // ancienne redistribuée en retard

        assertEquals(List.of(1000L, 2000L, 3000L), stored().stream().map(SensorReading::getTimestamp).toList());
        assertEquals(3, backend.broadcast.size());
    }

    @Test
    void reconnectionWithPendingPublications_deliversEverything_andDropsOnlyTheRedelivery() throws Exception {
        Backend backend = new Backend();
        backend.receive(GAS_301, gas("pi-etage-3", 400.0, 1000L), false);
        // Coupure : le broker garde la session persistante ; à la reconnexion il livre la file d'attente
        // (2000..5000) et redistribue la dernière publication non acquittée avant la coupure (1000).
        backend.receive(GAS_301, gas("pi-etage-3", 400.0, 1000L), true);
        for (long t = 2000; t <= 5000; t += 1000) {
            backend.receive(GAS_301, gas("pi-etage-3", 400.0 + t / 1000.0, t), false);
        }
        assertEquals(List.of(1000L, 2000L, 3000L, 4000L, 5000L),
                stored().stream().map(SensorReading::getTimestamp).toList());
    }

    @Test
    void readingsWithoutTimestamp_areNeverDeduplicated_noLegitimateLoss() throws Exception {
        Backend backend = new Backend();
        backend.receive(GAS_301, gas(null, 20.0, null), false);
        Thread.sleep(3);
        backend.receive(GAS_301, gas(null, 20.0, null), false); // ancien Edge : charge utile identique
        assertEquals(2, collection.size());
    }

    @Test
    void sameReadingFromTwoEdges_isKeptTwice() throws Exception {
        Backend backend = new Backend();
        backend.receive("smartbuilding/bld-01/room-301/GAS", gas("pi-etage-3", 400.0, 1000L), false);
        backend.receive("smartbuilding/bld-01/room-301/GAS", gas(null, 400.0, 1000L), false);
        assertEquals(2, collection.size());
    }

    @Test
    void twoBackendInstances_storeOneDocument_eachBroadcastsToItsOwnClientsOnce() throws Exception {
        Backend a = new Backend();
        Backend b = new Backend();
        // Abonnements non partagés : chaque instance reçoit le message.
        a.receive(GAS_301, gas("pi-etage-3", 412.5, 1000L), false);
        b.receive(GAS_301, gas("pi-etage-3", 412.5, 1000L), false);
        assertEquals(1, collection.size());
        assertEquals(1, a.broadcast.size());
        assertEquals(0, b.broadcast.size(), "l'instance B voit le document déjà enregistré");

        // Course : les deux instances passent findById avant l'écriture de l'autre ; même _id -> upsert.
        SensorReading raceA = readingLike(a, 2000L);
        SensorReading raceB = readingLike(b, 2000L);
        a.readingService.save(raceA);
        b.readingService.save(raceB);
        assertEquals(2, collection.size(), "toujours un seul document par mesure");
    }

    private static SensorReading readingLike(Backend backend, long timestamp) {
        SensorReading r = new SensorReading();
        r.setEdgeId("pi-etage-3");
        r.setBuildingId("bld-01");
        r.setRoomId("room-301");
        r.setSensorId("gas-301");
        r.setType("GAS");
        r.setValue(412.5);
        r.setUnit("ppm");
        r.setTimestamp(timestamp);
        r.setId(MqttListener.readingId(r));
        return r;
    }

    // ---------- edgeId déclaré ----------

    private SensorReading single() {
        assertEquals(1, collection.size());
        return collection.values().iterator().next();
    }

    @Test
    void registeredEdge_onItsOwnRoom_isKept() throws Exception {
        new Backend().receive(GAS_301, gas("pi-etage-3", 400.0, 1000L), false);
        assertEquals("pi-etage-3", single().getEdgeId());
    }

    @Test
    void registeredEdge_claimedForAnotherRoom_isDropped_readingKept() throws Exception {
        new Backend().receive(GAS_301, gas("pi-etage-1", 400.0, 1000L), false);
        SensorReading r = single();
        assertNull(r.getEdgeId(), "pi-etage-1 ne peut pas publier room-301 : usurpation");
        assertEquals(400.0, r.getValue());
    }

    @Test
    void caseVariantOfARegisteredEdge_isNormalised_orDropped() throws Exception {
        Backend backend = new Backend();
        backend.receive(GAS_301, gas("PI-ETAGE-3", 400.0, 1000L), false);
        backend.receive(GAS_301, gas("Pi-Etage-1", 401.0, 2000L), false);
        assertEquals("pi-etage-3", stored().get(0).getEdgeId());
        assertNull(stored().get(1).getEdgeId());
    }

    // ---------- Bâtiment du topic (K1) ----------

    private Backend withReferenceRooms() throws Exception {
        Backend backend = new Backend();
        Map<String, com.smartbuilding.entities.Room> rooms = Map.of(
                "room-101", new com.smartbuilding.entities.Room("room-101", "bld-01", "101", 1, 5, 10, 40, 35, "A"),
                "room-201", new com.smartbuilding.entities.Room("room-201", "bld-01", "201", 2, 5, 10, 40, 35, "A"));
        Object repository = Proxy.newProxyInstance(
                com.smartbuilding.repositories.RoomRepository.class.getClassLoader(),
                new Class<?>[] {com.smartbuilding.repositories.RoomRepository.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "findById" -> Optional.ofNullable(rooms.get((String) args[0]));
                    case "toString" -> "salles de test";
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        inject(backend.listener, "roomRepository", repository);
        return backend;
    }

    @Test
    void knownRoomPublishedUnderAnotherBuilding_isRefused_legitimateReadingsKept() throws Exception {
        Backend backend = withReferenceRooms();
        backend.receive("smartbuilding/bld-02/room-201/GAS",
                "{\"edgeId\":\"pi-etage-2\",\"sensorId\":\"gas-201\",\"value\":900,\"timestamp\":1000}", false);
        backend.receive("smartbuilding/bld-01/room-201/GAS",
                "{\"edgeId\":\"pi-etage-2\",\"sensorId\":\"gas-201\",\"value\":400,\"timestamp\":1000}", false);
        backend.receive("smartbuilding/bld-02/room-999/GAS",
                "{\"sensorId\":\"gas-999\",\"value\":10,\"timestamp\":1000}", false); // salle inconnue : acceptée

        assertEquals(2, collection.size());
        assertEquals(2, backend.broadcast.size(), "rien n'est diffusé ni détecté pour le message incohérent");
        assertEquals(List.of("bld-01", "bld-02"),
                collection.values().stream().map(SensorReading::getBuildingId).sorted().toList());
        assertEquals("pi-etage-2", collection.values().stream()
                .filter(r -> "room-201".equals(r.getRoomId())).findFirst().orElseThrow().getEdgeId());
    }

    @Test
    void unregisteredReservedName_isDropped_unregisteredOtherName_isKeptAsDeclared() throws Exception {
        Backend backend = new Backend();
        backend.receive(GAS_301, gas("pi-etage-9", 400.0, 1000L), false);
        backend.receive("smartbuilding/bld-01/room-102/TEMPERATURE",
                "{\"edgeId\":\"nodered-demo\",\"sensorId\":\"temp-102\",\"value\":22.5,\"timestamp\":2000}", false);
        assertNull(stored().get(0).getEdgeId());
        assertEquals("nodered-demo", stored().get(1).getEdgeId());
    }
}
