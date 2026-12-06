package com.smartbuilding.services;

/**
 * Un autre traitement (autre thread ou autre instance de l'application) détient déjà l'incident
 * actif détecté pour cette salle et ce type : l'index unique « active_detection » a refusé l'écriture.
 * L'appelant doit relire les incidents actifs et appliquer sa détection à l'incident existant.
 */
public class DuplicateActiveIncidentException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public DuplicateActiveIncidentException(String detectionKey, Throwable cause) {
        super("Incident détecté déjà actif pour " + detectionKey, cause);
    }
}
