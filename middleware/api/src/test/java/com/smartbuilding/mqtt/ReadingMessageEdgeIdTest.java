package com.smartbuilding.mqtt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import jakarta.json.bind.Jsonb;
import jakarta.json.bind.JsonbBuilder;
import org.junit.jupiter.api.Test;

/** Contrat MQTT des mesures : edgeId facultatif, validé, jamais inventé. */
class ReadingMessageEdgeIdTest {

    private final Jsonb jsonb = JsonbBuilder.create();
    private static final String TOPIC = "smartbuilding/bld-01/room-301/GAS";

    @Test
    void newEdgePayload_carriesEdgeId() {
        ReadingMessage msg = jsonb.fromJson(
                "{\"edgeId\":\"pi-etage-3\",\"sensorId\":\"gas-301\",\"type\":\"GAS\",\"value\":412.5,\"unit\":\"ppm\",\"timestamp\":1762354800000}",
                ReadingMessage.class);
        assertEquals("pi-etage-3", MqttListener.edgeIdOf(msg.edgeId(), TOPIC));
        assertEquals("gas-301", msg.sensorId());
        assertEquals(412.5, msg.value());
    }

    @Test
    void legacyPayloadWithoutEdgeId_isStillAccepted_withNullEdge() {
        ReadingMessage msg = jsonb.fromJson(
                "{\"sensorId\":\"gas-101\",\"type\":\"GAS\",\"value\":412.5,\"unit\":\"ppm\",\"timestamp\":1762354800000}",
                ReadingMessage.class);
        assertNull(msg.edgeId());
        assertNull(MqttListener.edgeIdOf(msg.edgeId(), TOPIC));
        assertEquals("gas-101", msg.sensorId());
    }

    @Test
    void invalidEdgeIds_areDropped_notTruncatedOrGuessed() {
        assertNull(MqttListener.edgeIdOf("   ", TOPIC));
        assertNull(MqttListener.edgeIdOf("pi etage 1", TOPIC));
        assertNull(MqttListener.edgeIdOf("<script>", TOPIC));
        assertNull(MqttListener.edgeIdOf("x".repeat(65), TOPIC));
        assertEquals("pi-etage-1", MqttListener.edgeIdOf("  pi-etage-1 ", TOPIC));
    }
}
