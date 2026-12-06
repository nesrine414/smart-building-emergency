
package com.smartbuilding.events;

import com.smartbuilding.entities.Incident;

/**
 * Événement réservé aux incidents créés par le moteur
 * de détection automatique.
 *
 * Cet événement peut déclencher les réactions physiques MQTT.
 */
public record IncidentDetected(Incident incident) {
}
