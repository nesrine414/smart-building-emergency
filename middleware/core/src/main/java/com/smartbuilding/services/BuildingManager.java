package com.smartbuilding.services;

import com.smartbuilding.entities.Building;
import com.smartbuilding.entities.Room;
import com.smartbuilding.entities.Sensor;
import com.smartbuilding.repositories.BuildingRepository;
import com.smartbuilding.repositories.RoomRepository;
import com.smartbuilding.repositories.SensorRepository;
import jakarta.annotation.PostConstruct;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.List;

@ApplicationScoped
public class BuildingManager {

    @Inject
    private BuildingRepository buildingRepository;

    @Inject
    private RoomRepository roomRepository;

    @Inject
    private SensorRepository sensorRepository;

    @PostConstruct
    public void init() {
        // Initialiser building-1 s'il n'existe pas
        try (var stream = buildingRepository.findAll()) {
            if (stream.findAny().isEmpty()) {
                buildingRepository.save(new Building("building-1", "Main Tower", "Avenue Habib Bourguiba", 12));
                buildingRepository.save(new Building("building-2", "Innovation Center", "Technopole Ghazela", 5));
                buildingRepository.save(new Building("building-3", "Warehouse A", "Zone Industrielle", 2));
            }
        }
        // Base initialisée avant l'harmonisation des identifiants (bld-01, bld-02, bld-03) : le bâtiment
        // de référence building-1 (salles 101/201/301, Edge pi-etage-1/2/3) manque. Il est ajouté par
        // identifiant ; les anciens bâtiments ne sont ni modifiés ni supprimés.
        if (buildingRepository.findById("building-1").isEmpty()) {
            buildingRepository.save(new Building("building-1", "Main Tower", "Avenue Habib Bourguiba", 12));
        }

        // Salles de référence (contrats 3 & 7), dont 301 : salle de l'Edge pi-etage-3 (3e étage,
        // droits RBAC limités à 301). Chaque salle absente est ajoutée par identifiant : une base
        // déjà initialisée reçoit aussi les nouvelles salles ; une salle existante n'est jamais modifiée.
        for (Room room : REFERENCE_ROOMS) {
            if (roomRepository.findById(room.getId()).isEmpty()) {
                roomRepository.save(room);
            }
        }

        // Capteurs de référence (5 par salle : gas, smoke, temp, hum, motion), même règle.
        String[] types = {"GAS", "SMOKE", "TEMPERATURE", "HUMIDITY", "MOTION"};
        String[] prefixes = {"gas", "smoke", "temp", "hum", "motion"};

        for (Room room : REFERENCE_ROOMS) {
            String num = room.getId();
            for (int i = 0; i < types.length; i++) {
                String sId = prefixes[i] + "-" + num;
                if (sensorRepository.findById(sId).isEmpty()) {
                    sensorRepository.save(new Sensor(sId, room.getId(), types[i], "ACTIVE"));
                }
            }
        }
    }

    /** Salles de référence. Disposition de 301 calquée sur 101 / 201 (même colonne). */
    static final List<Room> REFERENCE_ROOMS = List.of(
            new Room("101", "building-1", "101", 1, 5, 10, 40, 35, "Escalier A"),
            new Room("201", "building-1", "201", 2, 5, 10, 40, 35, "Escalier A"),
            new Room("301", "building-1", "301", 3, 5, 10, 40, 35, "Escalier A")
    );

    public List<Building> getAllBuildings() {
        try (var stream = buildingRepository.findAll()) {
            return stream.toList();
        }
    }

    public List<Room> getRoomsByBuilding(String buildingId) {
        return roomRepository.findByBuildingId(buildingId);
    }

    public List<Sensor> getSensors(String roomId) {
        if (roomId != null && !roomId.isBlank()) {
            return sensorRepository.findByRoomId(roomId);
        }
        try (var stream = sensorRepository.findAll()) {
            return stream.toList();
        }
    }
}