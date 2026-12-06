
package com.smartbuilding.resources;

/**
 * Données autorisées pour un signalement manuel.
 *
 * L'identifiant, le bâtiment, le statut, la sévérité,
 * les informations du capteur et les recommandations
 * sont déterminés côté serveur.
 */
public class IncidentReportRequest {

    private String roomId;
    private String type;
    private String description;

    public IncidentReportRequest() {
    }

    public String getRoomId() {
        return roomId;
    }

    public void setRoomId(String roomId) {
        this.roomId = roomId;
    }

    public String getType() {
        return type;
    }

    public void setType(String type) {
        this.type = type;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }
}
