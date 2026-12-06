package com.smartbuilding.services;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.smartbuilding.entities.SensorReading;
import com.smartbuilding.events.ReadingSaved;
import com.smartbuilding.repositories.SensorReadingRepository;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** saveIfNew : une mesure redistribuée par le broker n'est ni réenregistrée ni rediffusée. */
class ReadingServiceDedupTest {

    private static void inject(Object target, String field, Object value) throws Exception {
        Field f = target.getClass().getDeclaredField(field);
        f.setAccessible(true);
        f.set(target, value);
    }

    @Test
    void duplicateDelivery_isIgnored_firstDelivery_isSavedAndBroadcast() throws Exception {
        Map<String, SensorReading> store = new LinkedHashMap<>();
        SensorReadingRepository repository = (SensorReadingRepository) Proxy.newProxyInstance(
                SensorReadingRepository.class.getClassLoader(), new Class<?>[] {SensorReadingRepository.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "findById" -> Optional.ofNullable(store.get((String) args[0]));
                    case "save" -> { SensorReading r = (SensorReading) args[0]; store.put(r.getId(), r); yield r; }
                    case "toString" -> "dépôt de test";
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        RecordingEvent<ReadingSaved> saved = new RecordingEvent<>();
        ReadingService service = new ReadingService();
        inject(service, "repository", repository);
        inject(service, "readingSavedEvent", saved);

        SensorReading first = new SensorReading();
        first.setId("id-fixe");
        first.setSensorId("gas-301");
        first.setTimestamp(1000);
        SensorReading redelivered = new SensorReading();
        redelivered.setId("id-fixe");
        redelivered.setSensorId("gas-301");
        redelivered.setTimestamp(1000);

        assertNotNull(service.saveIfNew(first));
        assertNull(service.saveIfNew(redelivered));
        assertEquals(1, store.size());
        assertEquals(1, saved.fired.size(), "diffusé une seule fois (WebSocket, détection)");
    }
}
