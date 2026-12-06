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
        // Initialiser bld-01 s'il n'existe pas
        try (var stream = buildingRepository.findAll()) {
            if (stream.findAny().isEmpty()) {
                buildingRepository.save(new Building("bld-01", "Main Tower", "Avenue Habib Bourguiba", 12));
                buildingRepository.save(new Building("bld-02", "Innovation Center", "Technopole Ghazela", 5));
                buildingRepository.save(new Building("bld-03", "Warehouse A", "Zone Industrielle", 2));
            }
        }

        // Salles de référence (contrats 3 & 7), dont room-301 : salle de l'Edge pi-etage-3 (3e étage,
        // droits RBAC limités à room-301). Chaque salle absente est ajoutée par identifiant : une base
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
            String num = room.getId().replace("room-", "");
            for (int i = 0; i < types.length; i++) {
                String sId = prefixes[i] + "-" + num;
                if (sensorRepository.findById(sId).isEmpty()) {
                    sensorRepository.save(new Sensor(sId, room.getId(), types[i], "ACTIVE"));
                }
            }
        }
    }

    /** Salles de référence. Disposition de room-301 calquée sur room-101 / room-201 (même colonne). */
    static final List<Room> REFERENCE_ROOMS = List.of(
            new Room("room-101", "bld-01", "101", 1, 5, 10, 40, 35, "Escalier A"),
            new Room("room-102", "bld-01", "102", 1, 55, 10, 40, 35, "Escalier B"),
            new Room("room-201", "bld-01", "201", 2, 5, 10, 40, 35, "Escalier A"),
            new Room("room-301", "bld-01", "301", 3, 5, 10, 40, 35, "Escalier A")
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