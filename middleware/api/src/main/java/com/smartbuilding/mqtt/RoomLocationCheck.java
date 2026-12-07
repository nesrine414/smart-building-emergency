package com.smartbuilding.mqtt;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Cohérence du topic {@code smartbuilding/{bâtiment}/{salle}/...} avec les données de référence : une salle
 * connue appartient à un seul bâtiment (identifiant de salle unique). Un message qui place une salle connue
 * dans un autre bâtiment est incohérent et refusé ; une salle inconnue n'est pas vérifiable et reste acceptée
 * (comportement antérieur). Le bâtiment de chaque salle est mis en cache 60 s (une lecture MongoDB par salle
 * et par minute, pas par message).
 */
final class RoomLocationCheck {

    private static final Logger LOG = Logger.getLogger(RoomLocationCheck.class.getName());
    static final long CACHE_MILLIS = 60_000;

    private record Entry(Optional<String> buildingId, long at) {
    }

    private final Function<String, Optional<String>> buildingOfRoom;
    private final LongSupplier clock;
    private final Map<String, Entry> cache = new ConcurrentHashMap<>();

    RoomLocationCheck(Function<String, Optional<String>> buildingOfRoom, LongSupplier clock) {
        this.buildingOfRoom = buildingOfRoom;
        this.clock = clock;
    }

    /** Bâtiment de référence de la salle, vide si la salle est inconnue ou illisible. */
    Optional<String> knownBuilding(String roomId) {
        long now = clock.getAsLong();
        Entry entry = cache.get(roomId);
        if (entry == null || now - entry.at() > CACHE_MILLIS) {
            Optional<String> building;
            try {
                building = buildingOfRoom.apply(roomId).filter(b -> !b.isBlank());
            } catch (RuntimeException e) {
                // Base indisponible : pas de refus sur une hypothèse ; la mesure suit le chemin habituel.
                LOG.log(Level.WARNING, "Salle " + roomId + " non verifiable (lecture impossible)", e);
                return Optional.empty();
            }
            entry = new Entry(building, now);
            cache.put(roomId, entry);
        }
        return entry.buildingId();
    }

    /** false si la salle est connue et rattachée à un autre bâtiment que celui du topic. */
    boolean consistent(String buildingId, String roomId) {
        return knownBuilding(roomId).map(buildingId::equals).orElse(true);
    }
}
