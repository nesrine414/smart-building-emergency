package com.smartbuilding.mqtt;

/**
 * Message JSON reçu par MQTT (contrat 3 du plan) :
 * {"edgeId": "pi-etage-1", "sensorId": "gas-101", "type": "GAS", "value": 412.5, "unit": "ppm", "timestamp": 1762354800000}
 *
 * Le bâtiment et la salle viennent du topic smartbuilding/{buildingId}/{roomId}/{TYPE}.
 * edgeId (facultatif) : identifiant de l'Edge émetteur (pi-etage-1, pi-etage-2, pi-etage-3).
 * Absent dans les messages des anciens Edge : la mesure est alors enregistrée sans edgeId.
 *
 * Types objets (Double, Long) pour détecter un champ absent.
 */
public record ReadingMessage(String sensorId, String type, Double value, String unit, Long timestamp, String edgeId) {
}
