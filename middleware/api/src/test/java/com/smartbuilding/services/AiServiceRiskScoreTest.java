package com.smartbuilding.services;

import com.smartbuilding.ai.BuildingTools;
import com.smartbuilding.repositories.AiInteractionRepository;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AiServiceRiskScoreTest {

    @Test
    void riskScoreQuestionReturnsVerifiedScoreWithoutAskingTheLlm() throws Exception {
        AiService service = new AiService();
        StubBuildingTools tools = new StubBuildingTools();
        setField(service, "buildingTools", tools);
        setField(service, "repository", noOpRepository());

        String question = "Consulte le score de risque actuel de la salle 101 dans building-1. "
                + "Donne le score, son niveau et les elements disponibles qui l'expliquent. "
                + "N'invente pas de seuils.";

        Map<String, Object> response = service.askQuestion(question, null, "user-1", "ADMIN");

        String answer = (String) response.get("answer");
        assertEquals("101", tools.requestedRoomId);
        assertEquals("java-verified-risk-score", response.get("model"));
        assertEquals(List.of("getRiskScore"), response.get("toolsUsed"));
        assertTrue(answer.contains("valeur=0.4"));
        assertTrue(answer.contains("Niveau : indisponible"));
        assertTrue(answer.contains("Facteurs explicatifs : indisponibles"));
        assertFalse(answer.contains("MODERNE"));
    }

    @Test
    void sensorQuestionExtractsRoomFromQuestionAndReturnsRawMotionValue() throws Exception {
        AiService service = new AiService();
        StubBuildingTools tools = new StubBuildingTools();
        tools.readings = "type=MOTION | valeur=1.0 | unite=bool | capteur=motion-101 | timestamp=1797281430842";
        setField(service, "buildingTools", tools);
        setField(service, "repository", noOpRepository());

        String question = "Donne les dernieres mesures de la salle 101, avec le type, la valeur, "
                + "l'unite et le capteur. Ne deduis pas la composition chimique de GAS ou SMOKE.";

        Map<String, Object> response = service.askQuestion(question, null, "user-1", "ADMIN");

        String answer = (String) response.get("answer");
        assertEquals("101", tools.requestedRoomId);
        assertEquals("java-verified-readings", response.get("model"));
        assertEquals(List.of("getRecentReadings"), response.get("toolsUsed"));
        assertTrue(answer.contains("type=MOTION | valeur=1.0 | unite=bool | capteur=motion-101"));
        assertTrue(answer.contains("horodatage_utc="));
        assertFalse(answer.toLowerCase().contains("faible activite"));
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field field = AiService.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static AiInteractionRepository noOpRepository() {
        return (AiInteractionRepository) Proxy.newProxyInstance(
                AiInteractionRepository.class.getClassLoader(),
                new Class<?>[]{AiInteractionRepository.class},
                (proxy, method, args) -> {
                    if ("save".equals(method.getName())) {
                        return args[0];
                    }
                    if ("findById".equals(method.getName())) {
                        return Optional.empty();
                    }
                    if ("findAll".equals(method.getName())) {
                        return Stream.empty();
                    }
                    return null;
                });
    }

    private static final class StubBuildingTools extends BuildingTools {
        private String requestedRoomId;
        private String requestedTool;
        private String readings = "type=GAS | valeur=359.7 | unite=ppm | capteur=gas-101 | timestamp=1797281430842";

        @Override
        public void startTracking() {
        }

        @Override
        public String getRiskScore(String roomId) {
            requestedRoomId = roomId;
            requestedTool = "getRiskScore";
            return "Score ML RISK de " + roomId
                    + " : valeur=0.4 | unite=score | capteur=ml-101 | timestamp=1797281426915";
        }

        @Override
        public String getRecentReadings(String roomId) {
            requestedRoomId = roomId;
            requestedTool = "getRecentReadings";
            return readings;
        }

        @Override
        public List<String> getTrackedTools() {
            return List.of(requestedTool);
        }

        @Override
        public void stopTracking() {
        }
    }
}
