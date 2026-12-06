package com.smartbuilding.services;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.smartbuilding.detection.Detection;
import com.smartbuilding.entities.Building;
import com.smartbuilding.entities.Incident;
import com.smartbuilding.entities.Room;
import com.smartbuilding.events.IncidentDetected;
import com.smartbuilding.mqtt.MqttListener;
import com.smartbuilding.repositories.BuildingRepository;
import com.smartbuilding.repositories.RoomRepository;
import jakarta.json.bind.Jsonb;
import jakarta.json.bind.JsonbBuilder;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Commandes MQTT réellement publiées par MqttActuatorService (topic + JSON sérialisé par JSON-B,
 * comme sur WildFly). Données de référence : BuildingManager.REFERENCE_ROOMS (dont room-301).
 */
class MqttActuatorServiceTest {

    /** Client MQTT de test : enregistre les publications au lieu de les envoyer au broker. */
    static final class CapturingMqtt extends MqttListener {
        final List<String[]> published = new CopyOnWriteArrayList<>();

        @Override
        public void publish(String topic, String payload) {
            published.add(new String[] {topic, payload});
        }
    }

    record Command(String topic, String actuator, String action, String incidentId) {}

    private final Jsonb jsonb = JsonbBuilder.create();
    private CapturingMqtt mqtt;
    private MqttActuatorService actuators;
    private ActuatorStateService states;
    private final Map<String, Room> rooms = new HashMap<>();
    private final Map<String, Building> buildings = new HashMap<>();

    static void inject(Object target, String field, Object value) throws Exception {
        Field f = target.getClass().getDeclaredField(field);
        f.setAccessible(true);
        f.set(target, value);
    }

    @SuppressWarnings("unchecked")
    static <R> R repository(Class<R> type, Map<String, ?> data) {
        return (R) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type},
                (proxy, method, args) -> switch (method.getName()) {
                    case "findById" -> Optional.ofNullable(data.get((String) args[0]));
                    case "findAll" -> data.values().stream();
                    case "toString" -> "dépôt de test " + type.getSimpleName();
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    @BeforeEach
    void setUp() throws Exception {
        for (Room room : BuildingManager.REFERENCE_ROOMS) {
            rooms.put(room.getId(), room);
        }
        buildings.put("bld-01", new Building("bld-01", "Main Tower", "adresse", 12));
        buildings.put("bld-02", new Building("bld-02", "Innovation Center", "adresse", 5));
        mqtt = new CapturingMqtt();
        states = new ActuatorStateService();
        inject(states, "actuatorChanged", new RecordingEvent<>());
        actuators = new MqttActuatorService();
        inject(actuators, "mqtt", mqtt);
        inject(actuators, "states", states);
        inject(actuators, "roomRepository", repository(RoomRepository.class, rooms));
        inject(actuators, "buildingRepository", repository(BuildingRepository.class, buildings));
    }

    private List<Command> commands() {
        List<Command> list = new ArrayList<>();
        for (String[] p : mqtt.published) {
            Map<?, ?> body = jsonb.fromJson(p[1], Map.class);
            list.add(new Command(p[0], (String) body.get("actuator"), (String) body.get("action"),
                    (String) body.get("incidentId")));
        }
        return list;
    }

    private static Incident incident(String id, String buildingId, String roomId, String type, String severity) {
        Incident incident = new Incident();
        incident.setId(id);
        incident.setBuildingId(buildingId);
        incident.setRoomId(roomId);
        incident.setType(type);
        incident.setSeverity(severity);
        incident.setStatus("OPEN");
        return incident;
    }

    private void detected(Incident incident) {
        actuators.onIncidentDetected(new IncidentDetected(incident));
    }

    private void assertCommands(String topic, String incidentId, String... actuatorActions) {
        List<Command> got = commands();
        assertEquals(actuatorActions.length, got.size(), "commandes : " + got);
        for (int i = 0; i < actuatorActions.length; i++) {
            String[] aa = actuatorActions[i].split(" ");
            assertEquals(new Command(topic, aa[0], aa[1], incidentId), got.get(i));
        }
    }

    @Test
    void fireInRoom101_sirenOnAndEmergencyExitOpen() {
        detected(incident("i-1", "bld-01", "room-101", Detection.FIRE, "HIGH"));
        assertCommands("smartbuilding/bld-01/room-101/cmd", "i-1", "SIREN ON", "EMERGENCY_EXIT OPEN");
    }

    @Test
    void gasLeakInRoom101_ventilationOnAndGasValveClose() {
        detected(incident("i-2", "bld-01", "room-101", Detection.GAS_LEAK, "MEDIUM"));
        assertCommands("smartbuilding/bld-01/room-101/cmd", "i-2", "VENTILATION ON", "GAS_VALVE CLOSE");
    }

    @Test
    void fireInRoom201_secondFloor() {
        detected(incident("i-3", "bld-01", "room-201", Detection.FIRE, "HIGH"));
        assertCommands("smartbuilding/bld-01/room-201/cmd", "i-3", "SIREN ON", "EMERGENCY_EXIT OPEN");
    }

    @Test
    void gasLeakInRoom301_thirdFloorCritical() {
        detected(incident("i-4", "bld-01", "room-301", Detection.GAS_LEAK, "CRITICAL"));
        assertCommands("smartbuilding/bld-01/room-301/cmd", "i-4", "VENTILATION ON", "GAS_VALVE CLOSE");
    }

    @Test
    void roomMissingFromReferenceData_usesTheIncidentBuildingWhenItExists() {
        rooms.remove("room-301");
        detected(incident("i-5", "bld-01", "room-301", Detection.GAS_LEAK, "CRITICAL"));
        assertCommands("smartbuilding/bld-01/room-301/cmd", "i-5", "VENTILATION ON", "GAS_VALVE CLOSE");
    }

    @Test
    void unknownBuildingAndUnknownRoom_noCommand() {
        detected(incident("i-6", "bld-99", "room-999", Detection.FIRE, "CRITICAL"));
        assertTrue(mqtt.published.isEmpty());
    }

    @Test
    void unknownRoomWithoutIncidentBuilding_noCommand() {
        detected(incident("i-7", null, "room-999", Detection.FIRE, "CRITICAL"));
        assertTrue(mqtt.published.isEmpty());
    }

    @Test
    void incidentWithoutBuildingId_usesTheRoomBuilding() {
        detected(incident("i-8", null, "room-301", Detection.FIRE, "HIGH"));
        assertCommands("smartbuilding/bld-01/room-301/cmd", "i-8", "SIREN ON", "EMERGENCY_EXIT OPEN");
    }

    @Test
    void incidentBuildingContradictsTheRoom_noCommand() {
        detected(incident("i-9", "bld-02", "room-101", Detection.FIRE, "CRITICAL"));
        assertTrue(mqtt.published.isEmpty(), "jamais de commande vers un bâtiment incohérent");
    }

    @Test
    void manualCommand_usesTheRoomBuilding_andRefusesUnknownRoom() {
        actuators.send("room-301", "SIREN", "ON");
        assertCommands("smartbuilding/bld-01/room-301/cmd", null, "SIREN ON");
        assertThrows(IllegalArgumentException.class, () -> actuators.send("room-999", "SIREN", "ON"));
        assertEquals(1, mqtt.published.size());
    }

    @Test
    void newIncident_sendsAllItsCommands_evenIfAnEarlierStateWasConfirmed() {
        // État connu d'un incident précédent (ex. ventilation confirmée ON) : l'équipement a pu redémarrer
        // depuis (état perdu). Un NOUVEL incident renvoie toutes ses commandes, idempotentes ; l'unicité de
        // l'incident (transition MongoDB) empêche toute répétition à chaque mesure.
        states.confirm("bld-01", "room-301", "VENTILATION", "ON", 1L);
        detected(incident("i-10", "bld-01", "room-301", Detection.GAS_LEAK, "HIGH"));
        assertCommands("smartbuilding/bld-01/room-301/cmd", "i-10", "VENTILATION ON", "GAS_VALVE CLOSE");
    }

    @Test
    void manualCommandAlreadyConfirmedByTheDevice_isNotRepeated() {
        states.confirm("bld-01", "room-301", "VENTILATION", "ON", 1L);
        actuators.send("room-301", "VENTILATION", "ON");
        assertTrue(mqtt.published.isEmpty(), "commande manuelle déjà appliquée : non renvoyée");
    }
}
