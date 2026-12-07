package com.smartbuilding.mqtt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.smartbuilding.entities.SensorReading;
import java.util.Map;
import org.eclipse.paho.client.mqttv3.MqttConnectOptions;
import org.junit.jupiter.api.Test;

/** Reconnexion du backend sans perte (session persistante) et sans doublon (identifiant déterministe). */
class MqttSessionAndDedupTest {

    @Test
    void persistentSession_keepsMessagesWhileTheBackendReconnects() throws Exception {
        MqttConnectOptions options = MqttSettings.from(Map.of(), key -> null).toConnectOptions();
        assertFalse(options.isCleanSession(), "session persistante attendue");
        assertTrue(options.isAutomaticReconnect());
    }

    @Test
    void clientId_isStable_configurable_andSanitized() {
        assertEquals("sbe-backend-ip-172-31-5-10", MqttSettings.clientId(Map.of(), () -> "ip-172-31-5-10"));
        assertEquals(MqttSettings.clientId(Map.of(), () -> "srv"), MqttSettings.clientId(Map.of(), () -> "srv"));
        assertEquals("sbe-backend-prod-1", MqttSettings.clientId(Map.of("MQTT_CLIENT_ID", "sbe-backend-prod-1"), () -> "x"));
        assertEquals("sbe-backend-my-host-name", MqttSettings.clientId(Map.of("MQTT_CLIENT_ID", "bad id!"), () -> "my host/name"));
        assertEquals("sbe-backend-local", MqttSettings.clientId(Map.of(), () -> null));
        assertTrue(MqttSettings.clientId(Map.of(), () -> "h".repeat(200)).length() <= 64);
    }

    private static SensorReading reading(String edgeId, String sensorId, long timestamp) {
        SensorReading r = new SensorReading();
        r.setEdgeId(edgeId);
        r.setBuildingId("bld-01");
        r.setRoomId("room-301");
        r.setSensorId(sensorId);
        r.setTimestamp(timestamp);
        return r;
    }

    @Test
    void readingId_isDeterministic_andDistinguishesSources() {
        assertEquals(MqttListener.readingId(reading("pi-etage-3", "gas-301", 1000)),
                MqttListener.readingId(reading("pi-etage-3", "gas-301", 1000)), "même message redistribué = même id");
        assertNotEquals(MqttListener.readingId(reading("pi-etage-3", "gas-301", 1000)),
                MqttListener.readingId(reading("pi-etage-3", "gas-301", 1001)));
        assertNotEquals(MqttListener.readingId(reading("pi-etage-3", "gas-301", 1000)),
                MqttListener.readingId(reading("pi-etage-1", "gas-301", 1000)), "deux Edge distincts");
        assertNotEquals(MqttListener.readingId(reading("pi-etage-3", "gas-301", 1000)),
                MqttListener.readingId(reading(null, "gas-301", 1000)));
    }
}
