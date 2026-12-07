package com.smartbuilding.services;

import com.smartbuilding.detection.Detection;
import com.smartbuilding.detection.DetectionEngine;
import com.smartbuilding.entities.Incident;
import com.smartbuilding.entities.Room;
import com.smartbuilding.repositories.RoomRepository;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.logging.Logger;

@ApplicationScoped
public class IncidentDetectionService {

    private static final Logger LOG =
            Logger.getLogger(IncidentDetectionService.class.getName());

    @Inject
    private IncidentService incidentService;

    @Inject
    private RoomRepository roomRepository;

    /** Tentatives si une autre instance ouvre ou confirme l'incident en même temps (index unique). */
    private static final int MAX_ATTEMPTS = 3;

    /**
     * Applique une détection : ouvre l'incident, confirme un signalement manuel ou met à jour
     * l'incident détecté actif. Le verrou couvre les détections concurrentes de cette instance ;
     * entre instances, l'index unique active_detection de IncidentService refuse la seconde
     * écriture et la détection est rejouée sur l'incident désormais existant (aucune perte).
     */
    public synchronized Incident openOrUpdate(Detection d) {
        for (int attempt = 1; ; attempt++) {
            try {
                return applyDetection(d);
            } catch (DuplicateActiveIncidentException e) {
                if (attempt >= MAX_ATTEMPTS) {
                    throw e;
                }
                LOG.info("Incident " + d.type() + " " + d.roomId()
                        + " ouvert par un autre traitement : détection rejouée");
            }
        }
    }

    private Incident applyDetection(Detection d) {
        // Incident actif de la salle pour ce type (OPEN ou ACKNOWLEDGED). Si un signalement manuel
        // et un incident déjà détecté coexistent, l'incident détecté est préféré : ses réactions
        // ont déjà été déclenchées, les relancer via le signalement serait une répétition.
        Optional<Incident> active =
                incidentService.findUnresolved(d.roomId(), d.type()).stream()
                        .max(Comparator
                                .comparing((Incident i) -> i.getDetectedAt() != null)
                                .thenComparingLong(Incident::getTimestamp));

        Room origin = findRoom(d.roomId());

        if (active.isEmpty()) {
            Incident incident = new Incident();
            incident.setBuildingId(d.buildingId());
            incident.setRoomId(d.roomId());
            incident.setSensorId(d.sensorId());
            incident.setType(d.type());
            incident.setSeverity(d.severity());
            incident.setStatus("OPEN");
            incident.setOccupied(d.occupied());
            incident.setDescription(IncidentAdvisor.description(d, origin));
            incident.setDetectionDescription(incident.getDescription());
            incident.setAffectedRoomIds(
                    IncidentAdvisor.affectedRoomIds(d.roomId(), origin, allRooms()));
            incident.setRecommendation(
                    IncidentAdvisor.recommendation(d.type(), d.roomId(), origin));

            Incident saved = incidentService.saveDetected(incident);

            LOG.info("Incident créé : " + saved.getType()
                    + " " + saved.getSeverity()
                    + " " + saved.getRoomId());

            return saved;
        }

        Incident incident = active.get();

        // Signalement manuel jamais confirmé par un capteur : cette détection est la première,
        // elle doit déclencher les réactions automatiques (IncidentService.saveDetected).
        boolean firstSensorConfirmation = incident.getDetectedAt() == null;

        boolean moreSevere =
                DetectionEngine.compareSeverity(
                        d.severity(), incident.getSeverity()) > 0;

        boolean nowOccupied =
                d.occupied() && !incident.isOccupied();

        if (!firstSensorConfirmation && !moreSevere && !nowOccupied) {
            return incident;
        }

        if (moreSevere) {
            incident.setSeverity(d.severity());
        }

        incident.setOccupied(incident.isOccupied() || d.occupied());
        incident.setSensorId(d.sensorId());

        if (firstSensorConfirmation) {
            // Mêmes salles touchées et consignes qu'un incident ouvert par le moteur de détection.
            incident.setAffectedRoomIds(
                    IncidentAdvisor.affectedRoomIds(d.roomId(), origin, allRooms()));
            incident.setRecommendation(
                    IncidentAdvisor.recommendation(d.type(), d.roomId(), origin));
        }

        incident.setDescription(IncidentAdvisor.description(
                new Detection(
                        d.buildingId(),
                        d.roomId(),
                        d.sensorId(),
                        d.type(),
                        incident.getSeverity(),
                        incident.isOccupied(),
                        d.measured(),
                        d.timestamp()
                ),
                origin
        ));
        // description = résumé courant (détection) ; le texte de l'occupant reste dans
        // reportedDescription, jamais réécrit.
        incident.setDetectionDescription(incident.getDescription());

        Incident saved = incidentService.saveDetected(incident);

        LOG.info("Incident mis à jour : " + saved.getType()
                + " " + saved.getSeverity()
                + " " + saved.getRoomId());

        return saved;
    }

    private Room findRoom(String roomId) {
        try {
            return roomRepository.findById(roomId).orElse(null);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private List<Room> allRooms() {
        try (var stream = roomRepository.findAll()) {
            return stream.toList();
        } catch (RuntimeException e) {
            LOG.severe("Impossible de récupérer les salles : " + e.getMessage());
            return List.of();
        }
    }
}
