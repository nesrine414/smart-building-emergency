package com.smartbuilding.services;

import com.smartbuilding.detection.Detection;
import com.smartbuilding.entities.Incident;
import com.smartbuilding.entities.Room;
import com.smartbuilding.events.IncidentChanged;
import com.smartbuilding.mqtt.ActuatorCommand;
import com.smartbuilding.mqtt.MqttListener;
import com.smartbuilding.repositories.BuildingRepository;
import com.smartbuilding.repositories.RoomRepository;
import jakarta.annotation.PreDestroy;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import jakarta.json.bind.Jsonb;
import jakarta.json.bind.JsonbBuilder;
import java.util.logging.Level;
import java.util.logging.Logger;
import com.smartbuilding.events.IncidentDetected;
/**
 * Commande des actionneurs par MQTT (contrat 9).
 *
 * - Commande manuelle : send(roomId, actuator, action), appelée par POST /api/rooms/{roomId}/actuators.
 * - Réactions automatiques à la création d'un incident :
 *     GAS_LEAK -> VENTILATION ON + GAS_VALVE CLOSE
 *     FIRE     -> SIREN ON + EMERGENCY_EXIT OPEN
 *
 * La commande est publiée sur smartbuilding/{buildingId}/{roomId}/cmd. L'appareil (ou le simulateur)
 * confirme sur .../actuator : c'est cette confirmation, reçue par MqttListener, qui met à jour
 * ActuatorStateService et lance ActuatorChanged (WebSocket). Une commande identique à l'état déjà
 * confirmé n'est pas renvoyée.
 */
@ApplicationScoped
public class MqttActuatorService implements ActuatorService {

    private static final Logger LOG = Logger.getLogger(MqttActuatorService.class.getName());

    @Inject
    private MqttListener mqtt;

    @Inject
    private ActuatorStateService states;

    @Inject
    private RoomRepository roomRepository;

    @Inject
    private BuildingRepository buildingRepository;

    private final Jsonb jsonb = JsonbBuilder.create();

    @Override
    public void send(String roomId, String actuator, String action) {
        send(roomId, actuator, action, null);
    }

    @Override
    public void send(String roomId, String actuator, String action, String incidentId) {
        // Commande manuelle (POST /api/rooms/{roomId}/actuators) : le bâtiment vient de la salle.
        send(null, roomId, actuator, action, incidentId);
    }

    /**
     * Publie une commande sur smartbuilding/{bâtiment}/{salle}/cmd.
     *
     * @param knownBuildingId bâtiment déjà connu (incident détecté : celui du topic où l'Edge a
     *                        publié sa mesure), ou null pour le déduire de la salle.
     */
    void send(String knownBuildingId, String roomId, String actuator, String action, String incidentId) {
        if (roomId == null || roomId.isBlank()) {
            throw new IllegalArgumentException("roomId manquant");
        }
        if (!ActuatorService.isValid(actuator, action)) {
            throw new IllegalArgumentException("Commande invalide : " + actuator + " " + action
                    + " (SIREN/VENTILATION : ON|OFF, GAS_VALVE/EMERGENCY_EXIT : OPEN|CLOSE)");
        }
        String buildingId = resolveBuilding(knownBuildingId, roomId);
        // Commande manuelle déjà appliquée (état confirmé par l'équipement) : non renvoyée.
        // Réaction à un NOUVEL incident (incidentId) : toujours envoyée. L'état connu peut dater d'un incident
        // précédent alors que l'équipement a redémarré (constaté en local le 2026-12-06 : nouvel incendie sans
        // aucune commande). Les actions sont idempotentes et l'unicité de l'incident empêche toute répétition.
        if (incidentId == null && action.equals(states.getState(roomId, actuator))) {
            LOG.info("Commande ignoree, deja dans cet etat : " + roomId + " " + actuator + " " + action);
            return;
        }
        String topic = "smartbuilding/" + buildingId + "/" + roomId + "/cmd";
        String payload = jsonb.toJson(new ActuatorCommand(actuator, action, incidentId));
        mqtt.publish(topic, payload);
        LOG.info("Commande envoyee : " + roomId + " " + actuator + " " + action
                + (incidentId != null ? " (incident " + incidentId + ")" : " (manuelle)"));
    }


    /**
     * Réactions automatiques uniquement pour les incidents
     * provenant du moteur de détection.
     */
    public void onIncidentDetected(@Observes IncidentDetected event) {

        if (event == null || event.incident() == null) {
            return;
        }

        Incident incident = event.incident();
        // Bâtiment de l'incident : celui du topic MQTT de la détection (contrôlé contre la salle).
        String buildingId = incident.getBuildingId();

        try {
            if (Detection.GAS_LEAK.equals(incident.getType())) {

                send(
                        buildingId,
                        incident.getRoomId(),
                        VENTILATION,
                        "ON",
                        incident.getId()
                );

                send(
                        buildingId,
                        incident.getRoomId(),
                        GAS_VALVE,
                        "CLOSE",
                        incident.getId()
                );

            } else if (Detection.FIRE.equals(incident.getType())) {

                send(
                        buildingId,
                        incident.getRoomId(),
                        SIREN,
                        "ON",
                        incident.getId()
                );

                send(
                        buildingId,
                        incident.getRoomId(),
                        EMERGENCY_EXIT,
                        "OPEN",
                        incident.getId()
                );
            }

        } catch (RuntimeException e) {
            LOG.log(
                    Level.WARNING,
                    "Réaction automatique impossible pour l'incident "
                    + incident.getId(),
                    e
            );
        }
    }


    /**
     * Bâtiment de destination d'une commande. Jamais de bâtiment par défaut : une commande envoyée
     * au mauvais bâtiment ouvrirait une issue ou fermerait une vanne ailleurs.
     *
     * 1. Salle connue : son bâtiment ; si l'incident en indique un autre, refus (incohérence).
     * 2. Salle absente des données de référence : le bâtiment de l'incident, s'il existe. C'est le
     *    topic smartbuilding/{bâtiment}/{salle}/... sur lequel l'Edge a publié (droits RBAC limités
     *    à sa salle) : la commande repart vers ce même Edge.
     * 3. Sinon (bâtiment inconnu, ou ni salle ni bâtiment d'incident) : refus.
     */
    String resolveBuilding(String knownBuildingId, String roomId) {

        if (roomId == null || roomId.isBlank()) {
            throw new IllegalArgumentException("roomId manquant");
        }

        String requested = (knownBuildingId == null || knownBuildingId.isBlank())
                ? null : knownBuildingId.trim();

        try {
            Room room = roomRepository.findById(roomId).orElse(null);

            if (room != null) {
                String buildingId = room.getBuildingId();
                if (buildingId == null || buildingId.isBlank()) {
                    if (requested != null && buildingExists(requested)) {
                        return requested;
                    }
                    throw new IllegalStateException(
                            "Bâtiment non renseigné pour la salle " + roomId
                    );
                }
                if (requested != null && !requested.equals(buildingId)) {
                    throw new IllegalStateException("Incohérence : la salle " + roomId
                            + " appartient à " + buildingId + ", l'incident indique " + requested);
                }
                return buildingId;
            }

            if (requested == null) {
                throw new IllegalArgumentException("Salle introuvable : " + roomId
                        + " (et aucun bâtiment fourni par l'incident)");
            }
            if (!buildingExists(requested)) {
                throw new IllegalArgumentException("Salle " + roomId + " et bâtiment "
                        + requested + " introuvables");
            }
            LOG.warning("Salle " + roomId + " absente des données de référence : commande envoyée"
                    + " au bâtiment " + requested + " indiqué par l'incident");
            return requested;

        } catch (RuntimeException e) {
            LOG.log(
                    Level.SEVERE,
                    "Impossible de déterminer le bâtiment de la salle "
                    + roomId,
                    e
            );

            throw e;
        }
    }


    private boolean buildingExists(String buildingId) {
        return buildingRepository.findById(buildingId).isPresent();
    }

    @PreDestroy
    void close() {
        try {
            jsonb.close();
        } catch (Exception ignored) {
            // rien à faire
        }
    }
}
