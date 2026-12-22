
package com.smartbuilding.services;

import com.smartbuilding.entities.Incident;
import com.smartbuilding.entities.PushSubscription;
import com.smartbuilding.events.IncidentChanged;
import com.smartbuilding.repositories.PushSubscriptionRepository;

import jakarta.annotation.PostConstruct;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import jakarta.json.bind.Jsonb;
import jakarta.json.bind.JsonbBuilder;

import org.eclipse.microprofile.config.inject.ConfigProperty;

import nl.martijndwars.webpush.Notification;

import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Stream;

@ApplicationScoped
public class PushService {

    private static final Logger LOG =
            Logger.getLogger(PushService.class.getName());

    @Inject
    @ConfigProperty(name = "vapid.public.key", defaultValue = "")
    private String publicKey;

    @Inject
    @ConfigProperty(name = "vapid.private.key", defaultValue = "")
    private String privateKey;

    @Inject
    @ConfigProperty(
        name = "vapid.subject",
        defaultValue = "mailto:admin@smartbuilding.com"
    )
    private String subject;

    @Inject
    private PushSubscriptionRepository repository;

    private nl.martijndwars.webpush.PushService webPush;

    private Jsonb jsonb;

    @PostConstruct
    public void initialize() {
        jsonb = JsonbBuilder.create();

        try {
            if (publicKey == null || publicKey.isBlank()
                    || privateKey == null || privateKey.isBlank()) {
                LOG.severe("Clés VAPID absentes : envoi Push désactivé.");
                return;
            }

            webPush = new nl.martijndwars.webpush.PushService(
                    publicKey.trim(),
                    privateKey.trim(),
                    subject
            );

            LOG.info("Service Web Push initialisé avec succès.");

        } catch (Exception e) {
            LOG.log(Level.SEVERE,
                    "Erreur lors de l'initialisation Web Push.", e);
        }
    }

    public String getPublicKey() {
        return publicKey;
    }

    public void saveSubscription(PushSubscription subscription) {
        if (subscription == null
                || subscription.getEndpoint() == null
                || subscription.getEndpoint().isBlank()
                || subscription.getP256dh() == null
                || subscription.getP256dh().isBlank()
                || subscription.getAuth() == null
                || subscription.getAuth().isBlank()) {

            throw new IllegalArgumentException(
                    "Abonnement Push incomplet."
            );
        }

        repository.save(subscription);

        LOG.info("Abonnement Push enregistré pour la salle : "
                + subscription.getRoomId());
    }

    public void deleteSubscription(String endpoint) {
        if (endpoint != null && !endpoint.isBlank()) {
            repository.deleteById(endpoint);
            LOG.info("Abonnement Push supprimé.");
        }
    }

    /** Page ouverte par un clic sur une alerte (Front Office : liste des alertes). */
    static final String ALERTS_URL = "/alerts";

    /**
     * Notification de DÉMONSTRATION envoyée au seul abonnement indiqué (celui du navigateur appelant), par le
     * mécanisme réel (VAPID, chiffrement, service Push du navigateur), sans créer d'incident.
     *
     * @return code HTTP du service Push (2xx : accepté), 0 si l'abonnement est inconnu, -1 si l'envoi a échoué
     */
    public int sendTest(String endpoint) {
        if (endpoint == null || endpoint.isBlank()) {
            return 0;
        }
        return repository.findById(endpoint)
                .map(subscription -> sendPush(subscription,
                        "TEST — Smart Building Emergency",
                        "Notification de démonstration : aucun incident n'est en cours.",
                        ALERTS_URL))
                .orElse(0);
    }

    /**
     * Charge utile du service worker Angular (ngsw) : « notification » avec, dans data, la page à ouvrir.
     * onActionClick.default ouvre (ou ramène au premier plan) la PWA sur cette page même si elle est fermée ;
     * url sert à la PWA ouverte (SwPush.notificationClicks).
     */
    static Map<String, Object> notificationPayload(String title, String body, String url) {
        return Map.of("notification", Map.of(
                "title", title,
                "body", body,
                "data", Map.of(
                        "url", url,
                        "onActionClick", Map.of("default", Map.of(
                                "operation", "navigateLastFocusedOrOpen",
                                "url", url)))));
    }

    public void onIncidentChanged(
            @Observes IncidentChanged event) {

        if (event == null || event.incident() == null) {
            return;
        }

        if (!"CREATED".equalsIgnoreCase(event.change())) {
            return;
        }

        Incident incident = event.incident();

        if ("RESOLVED".equalsIgnoreCase(incident.getStatus())) {
            return;
        }

        if (webPush == null) {
            LOG.severe(
                    "Envoi impossible : service Web Push non initialisé."
            );
            return;
        }

        try (Stream<PushSubscription> subscriptions =
                     repository.findAll()) {

            subscriptions.forEach(subscription -> {
                String title;
                String body;

                if (incident.getRoomId() != null
                        && incident.getRoomId().equals(
                                subscription.getRoomId())) {

                    title = "DANGER IMMEDIAT : " + incident.getType();

                    body = incident.getRecommendation() != null
                            ? incident.getRecommendation()
                            : "Evacuation immediate de la salle !";

                } else if (incident.getBuildingId() != null
                        && incident.getBuildingId().equals(
                                subscription.getBuildingId())) {

                    title = "ALERTE : " + incident.getType()
                            + " dans le bâtiment";

                    body = "Incident détecté dans la salle "
                            + incident.getRoomId()
                            + ". Restez vigilants.";

                } else {
                    return;
                }

                sendPush(
                        subscription,
                        title,
                        body,
                        ALERTS_URL
                );
            });

        } catch (Exception e) {
            LOG.log(Level.SEVERE,
                    "Erreur lors de la récupération des abonnements.", e);
        }
    }

    private int sendPush(
            PushSubscription subscription,
            String title,
            String body,
            String url) {

        try {
            if (webPush == null) {
                LOG.warning("Service Web Push indisponible.");
                return -1;
            }

            String payload = jsonb.toJson(notificationPayload(title, body, url));

            Notification pushNotification = new Notification(
                    subscription.getEndpoint(),
                    subscription.getP256dh(),
                    subscription.getAuth(),
                    payload
            );

            var response = webPush.send(pushNotification);

            int status = response.getStatusLine().getStatusCode();

            if (status >= 200 && status < 300) {
                LOG.info("Notification Push envoyée. HTTP " + status);

            } else {
                LOG.warning("Échec notification Push. HTTP " + status);

                if (status == 404 || status == 410) {
                    // Abonnement définitivement invalide (expiré, désabonné, ou remplacé après une rotation
                    // de la clé VAPID) : il ne recevra plus jamais rien, il est supprimé.
                    repository.deleteById(subscription.getEndpoint());
                    LOG.warning("Abonnement Push expiré ou invalide (HTTP " + status + ") : supprimé.");
                } else if (status == 401 || status == 403) {
                    // Abonnement créé avec une autre clé VAPID (rotation) ou refus temporaire : conservé ; la PWA
                    // le remplace à sa prochaine ouverture, l'ancien endpoint répond alors 404/410 et est supprimé.
                    LOG.warning("Abonnement Push refusé (HTTP " + status + ", clé VAPID différente ?) : conservé.");
                }
            }
            return status;

        } catch (Exception e) {
            LOG.log(Level.SEVERE,
                    "Erreur lors de l'envoi de la notification Push.", e);
            return -1;
        }
    }
}
