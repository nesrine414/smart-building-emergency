package com.smartbuilding.mqtt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class RoomLocationCheckTest {

    private final Map<String, String> rooms = new HashMap<>(Map.of("101", "building-1", "301", "building-1"));
    private final AtomicInteger lookups = new AtomicInteger();
    private final AtomicLong now = new AtomicLong(1_000_000);
    private final RoomLocationCheck check = new RoomLocationCheck(id -> {
        lookups.incrementAndGet();
        return Optional.ofNullable(rooms.get(id));
    }, now::get);

    @Test
    void knownRoom_inItsBuilding_isAccepted_inAnotherBuilding_isRefused() {
        assertTrue(check.consistent("building-1", "101"));
        assertFalse(check.consistent("building-2", "101"));
        assertFalse(check.consistent("building-3", "301"));
    }

    @Test
    void unknownRoom_isNotVerifiable_andStaysAccepted() {
        assertTrue(check.consistent("building-2", "999"));
    }

    @Test
    void cache_oneLookupPerRoomPerMinute_thenRefreshed() {
        for (int i = 0; i < 50; i++) {
            check.consistent("building-1", "101");
        }
        assertEquals(1, lookups.get());
        rooms.put("101", "building-2"); // salle déplacée par un administrateur
        now.addAndGet(RoomLocationCheck.CACHE_MILLIS + 1);
        assertTrue(check.consistent("building-2", "101"));
        assertEquals(2, lookups.get());
    }

    @Test
    void unreadableDatabase_doesNotRefuse() {
        RoomLocationCheck failing = new RoomLocationCheck(id -> {
            throw new IllegalStateException("MongoDB indisponible");
        }, now::get);
        assertTrue(failing.consistent("building-2", "101"));
    }
}
