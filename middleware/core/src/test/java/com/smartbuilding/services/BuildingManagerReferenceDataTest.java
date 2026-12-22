package com.smartbuilding.services;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.smartbuilding.entities.Building;
import com.smartbuilding.entities.Room;
import com.smartbuilding.entities.Sensor;
import com.smartbuilding.repositories.BuildingRepository;
import com.smartbuilding.repositories.RoomRepository;
import com.smartbuilding.repositories.SensorRepository;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

/**
 * Données de référence de BuildingManager : ajout par identifiant, idempotent, sans doublon, sans
 * remplacer une salle, un capteur ou un bâtiment existant, sur base vide comme sur base déjà initialisée.
 */
class BuildingManagerReferenceDataTest {

    /** Dépôt en mémoire : stockage par identifiant (comme MongoDB, _id unique) et journal des save(). */
    static final class Store<T> {
        final Map<String, T> byId = new LinkedHashMap<>();
        final List<String> saves = new ArrayList<>();
        final Function<T, String> id;

        Store(Function<T, String> id) {
            this.id = id;
        }

        @SuppressWarnings("unchecked")
        <R> R repository(Class<R> type) {
            return (R) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "findAll" -> new ArrayList<>(byId.values()).stream();
                        case "findById" -> Optional.ofNullable(byId.get((String) args[0]));
                        case "save" -> {
                            T entity = (T) args[0];
                            saves.add(id.apply(entity));
                            byId.put(id.apply(entity), entity);
                            yield entity;
                        }
                        case "toString" -> "dépôt de test " + type.getSimpleName();
                        default -> throw new UnsupportedOperationException(method.getName());
                    });
        }
    }

    private final Store<Building> buildings = new Store<>(Building::getId);
    private final Store<Room> rooms = new Store<>(Room::getId);
    private final Store<Sensor> sensors = new Store<>(Sensor::getId);

    private BuildingManager manager() throws Exception {
        BuildingManager manager = new BuildingManager();
        inject(manager, "buildingRepository", buildings.repository(BuildingRepository.class));
        inject(manager, "roomRepository", rooms.repository(RoomRepository.class));
        inject(manager, "sensorRepository", sensors.repository(SensorRepository.class));
        return manager;
    }

    private static void inject(Object target, String field, Object value) throws Exception {
        Field f = target.getClass().getDeclaredField(field);
        f.setAccessible(true);
        f.set(target, value);
    }

    private static final Set<String> REFERENCE_ROOM_IDS = Set.of("101", "201", "301");

    private static Set<String> referenceSensorIds() {
        Set<String> ids = new TreeSet<>();
        for (String num : List.of("101", "201", "301")) {
            for (String prefix : List.of("gas", "smoke", "temp", "hum", "motion")) {
                ids.add(prefix + "-" + num);
            }
        }
        return ids;
    }

    @Test
    void emptyDatabase_receivesAllReferenceData_withTheReferenceIdentifiers() throws Exception {
        manager().init();

        assertEquals(Set.of("building-1", "building-2", "building-3"), buildings.byId.keySet());
        assertEquals(REFERENCE_ROOM_IDS, rooms.byId.keySet());
        assertEquals(referenceSensorIds(), new TreeSet<>(sensors.byId.keySet()));
        Room r301 = rooms.byId.get("301");
        assertEquals("building-1", r301.getBuildingId());
        assertEquals(3, r301.getFloor());
        assertEquals("301", sensors.byId.get("gas-301").getRoomId());
        assertEquals("GAS", sensors.byId.get("gas-301").getType());
        assertEquals("MOTION", sensors.byId.get("motion-301").getType());
    }

    @Test
    void secondStartup_writesNothing_andCreatesNoDuplicate() throws Exception {
        manager().init();
        int buildingSaves = buildings.saves.size();
        int roomSaves = rooms.saves.size();
        int sensorSaves = sensors.saves.size();

        manager().init();
        manager().init();

        assertEquals(buildingSaves, buildings.saves.size(), "aucune écriture de bâtiment au redémarrage");
        assertEquals(roomSaves, rooms.saves.size(), "aucune écriture de salle au redémarrage");
        assertEquals(sensorSaves, sensors.saves.size(), "aucune écriture de capteur au redémarrage");
        assertEquals(3, buildings.byId.size());
        assertEquals(3, rooms.byId.size());
        assertEquals(15, sensors.byId.size());
        assertEquals(rooms.saves.size(), new TreeSet<>(rooms.saves).size(), "chaque salle écrite une seule fois");
        assertEquals(sensors.saves.size(), new TreeSet<>(sensors.saves).size(), "chaque capteur écrit une seule fois");
    }

    @Test
    void existingDatabase_initialisedByThePreviousVersion_getsOnlyTheMissingFloor3_andKeepsItsConfiguration()
            throws Exception {
        // Base de production type : seedée par l'ancienne version (3 salles, 15 capteurs), puis modifiée.
        buildings.byId.put("building-1", new Building("building-1", "Tour principale (renommée)", "Adresse modifiée", 12));
        rooms.byId.put("101", new Room("101", "building-1", "101", 1, 5, 10, 40, 35, "Sortie modifiée"));
        rooms.byId.put("201", new Room("201", "building-1", "201", 2, 5, 10, 40, 35, "Escalier A"));
        rooms.byId.put("999", new Room("999", "building-1", "999", 9, 0, 0, 10, 10, "Salle ajoutée par un admin"));
        for (String num : List.of("101", "201")) {
            sensors.byId.put("gas-" + num, new Sensor("gas-" + num, num, "GAS", "ACTIVE"));
            sensors.byId.put("smoke-" + num, new Sensor("smoke-" + num, num, "SMOKE", "ACTIVE"));
            sensors.byId.put("temp-" + num, new Sensor("temp-" + num, num, "TEMPERATURE", "ACTIVE"));
            sensors.byId.put("hum-" + num, new Sensor("hum-" + num, num, "HUMIDITY", "ACTIVE"));
            sensors.byId.put("motion-" + num, new Sensor("motion-" + num, num, "MOTION", "ACTIVE"));
        }
        sensors.byId.get("gas-101").setStatus("MAINTENANCE");
        // Un capteur de référence du 3e étage déjà créé à la main, rattaché ailleurs : il n'est pas déplacé.
        sensors.byId.put("gas-301", new Sensor("gas-301", "999", "GAS", "INACTIVE"));

        manager().init();

        assertEquals(List.of(), buildings.saves, "bâtiments existants : aucune écriture");
        assertEquals(List.of("301"), rooms.saves, "seule la salle manquante est ajoutée");
        assertEquals(List.of("smoke-301", "temp-301", "hum-301", "motion-301"), sensors.saves,
                "seuls les capteurs manquants sont ajoutés");
        assertEquals("Tour principale (renommée)", buildings.byId.get("building-1").getName());
        assertEquals("Sortie modifiée", rooms.byId.get("101").getExit());
        assertTrue(rooms.byId.containsKey("999"), "salle hors référence conservée");
        assertEquals("MAINTENANCE", sensors.byId.get("gas-101").getStatus());
        assertEquals("999", sensors.byId.get("gas-301").getRoomId());
        assertEquals("INACTIVE", sensors.byId.get("gas-301").getStatus());
        assertEquals(4, rooms.byId.size());
        assertEquals(15, sensors.byId.size());
    }

    @Test
    void databaseSeededBeforeTheIdHarmonisation_getsBuilding1_andKeepsTheOldBuildings() throws Exception {
        // Base de production du 6 décembre : bâtiments bld-01..03 (avant le passage à building-1).
        buildings.byId.put("bld-01", new Building("bld-01", "Main Tower", "Avenue Habib Bourguiba", 12));
        buildings.byId.put("bld-02", new Building("bld-02", "Innovation Center", "Technopole Ghazela", 5));
        buildings.byId.put("bld-03", new Building("bld-03", "Warehouse A", "Zone Industrielle", 2));

        manager().init();

        assertEquals(List.of("building-1"), buildings.saves, "seul le bâtiment de référence manquant est ajouté");
        assertEquals(Set.of("bld-01", "bld-02", "bld-03", "building-1"), buildings.byId.keySet(),
                "anciens bâtiments conservés (aucune suppression)");
        assertEquals("building-1", rooms.byId.get("201").getBuildingId());

        manager().init();
        assertEquals(List.of("building-1"), buildings.saves, "idempotent");
    }

    @Test
    void referenceRooms_keepTheirContractIdentifiersAndLayout() {
        Map<String, Room> byId = new LinkedHashMap<>();
        BuildingManager.REFERENCE_ROOMS.forEach(r -> byId.put(r.getId(), r));
        assertEquals(REFERENCE_ROOM_IDS, byId.keySet());
        assertEquals(1, byId.get("101").getFloor());
        assertEquals(2, byId.get("201").getFloor());
        assertEquals(3, byId.get("301").getFloor());
        BuildingManager.REFERENCE_ROOMS.forEach(r -> assertEquals("building-1", r.getBuildingId(), r.getId()));
    }
}
