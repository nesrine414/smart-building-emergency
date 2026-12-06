
package com.smartbuilding.services;

import com.smartbuilding.entities.Incident;
import com.smartbuilding.events.IncidentChanged;
import com.smartbuilding.events.IncidentDetected;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Event;
import jakarta.inject.Inject;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import com.mongodb.ErrorCategory;
import com.mongodb.MongoException;
import com.mongodb.client.model.FindOneAndUpdateOptions;
import com.mongodb.client.model.IndexOptions;
import com.mongodb.client.model.Indexes;
import com.mongodb.client.model.ReturnDocument;

import org.bson.Document;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

import static com.mongodb.client.model.Filters.and;
import static com.mongodb.client.model.Filters.eq;
import static com.mongodb.client.model.Filters.exists;
import static com.mongodb.client.model.Filters.ne;
import static com.mongodb.client.model.Sorts.descending;

@ApplicationScoped
public class IncidentService {

    private static final Logger LOG = Logger.getLogger(IncidentService.class.getName());

    /** Champ « salle|type » des incidents détectés non résolus (index unique active_detection). */
    static final String DETECTION_KEY = "activeDetectionKey";

    private MongoClient mongoClient;
    private MongoCollection<Document> collection;

    @Inject
    private Event<IncidentChanged> incidentChangedEvent;
    @Inject
    private Event<IncidentDetected> incidentDetectedEvent;
    @PostConstruct
    public void init() {
        String uri = System.getenv("MONGODB_URI");

        if (uri == null || uri.isBlank()) {
            uri = "mongodb://localhost:27017";
        }

        mongoClient = MongoClients.create(uri);

        MongoDatabase database =
                mongoClient.getDatabase("smartbuilding");

        collection = database.getCollection("incidents");
        ensureIndexes();
    }

    /** Pour les tests : collection et événements fournis sans conteneur CDI. */
    void init(MongoCollection<Document> collection,
              Event<IncidentChanged> changed,
              Event<IncidentDetected> detected) {
        this.collection = collection;
        this.incidentChangedEvent = changed;
        this.incidentDetectedEvent = detected;
        ensureIndexes();
    }

    /**
     * Index unique partiel sur la clé de détection active (salle|type), présente seulement sur
     * les incidents détectés non résolus : au plus un incident détecté actif par salle et par type,
     * garanti par MongoDB même avec plusieurs instances de l'application.
     * Les documents antérieurs n'ont pas cette clé : l'index se construit sans conflit.
     * createIndex est idempotent ; en cas d'échec (droits), l'exclusivité ne repose plus que sur
     * le verrou de IncidentDetectionService (une seule instance).
     */
    private void ensureIndexes() {
        try {
            collection.createIndex(Indexes.ascending(DETECTION_KEY), new IndexOptions()
                    .name("active_detection")
                    .unique(true)
                    .partialFilterExpression(exists(DETECTION_KEY)));
        } catch (MongoException e) {
            LOG.log(Level.SEVERE, "Index unique active_detection non créé : doublons possibles"
                    + " entre plusieurs instances", e);
        }
    }

    private static String detectionKey(Incident incident) {
        return incident.getRoomId() + "|" + incident.getType();
    }

    private static RuntimeException duplicateOrRethrow(MongoException e, Incident incident) {
        if (ErrorCategory.fromErrorCode(e.getCode()) == ErrorCategory.DUPLICATE_KEY) {
            return new DuplicateActiveIncidentException(detectionKey(incident), e);
        }
        return e;
    }

    /** Incidents non résolus (OPEN, ACKNOWLEDGED) d'une salle pour un type, du plus récent au plus ancien. */
    public List<Incident> findUnresolved(String roomId, String type) {
        List<Incident> incidents = new ArrayList<>();
        for (Document document : collection.find(and(eq("roomId", roomId), eq("type", type),
                ne("status", "RESOLVED"))).sort(descending("timestamp"))) {
            incidents.add(fromDocument(document));
        }
        return incidents;
    }

    @PreDestroy
    public void close() {
        if (mongoClient != null) {
            mongoClient.close();
        }
    }

    public List<Incident> findAll(String status) {
        List<Incident> incidents = new ArrayList<>();

        var filter = (status != null && !status.isBlank())
                ? eq("status", status)
                : new Document();

        for (Document document :
                collection.find(filter).sort(descending("timestamp"))) {
            incidents.add(fromDocument(document));
        }

        return incidents;
    }

    public Optional<Incident> findById(String id) {
        if (id == null || id.isBlank()) {
            return Optional.empty();
        }

        Document document = collection.find(eq("_id", id)).first();

        return Optional.ofNullable(
                document == null ? null : fromDocument(document)
        );
    }


    /**
     * Sauvegarde un incident issu du moteur de détection.
     *
     * IncidentDetected (réactions physiques) est émis exactement une fois par incident, à sa
     * première détection par capteur :
     * - à la création d'un incident par le moteur de détection ;
     * - ou quand un capteur confirme pour la première fois un signalement manuel (detectedAt nul).
     * Les mises à jour suivantes (sévérité, occupation) n'émettent que IncidentChanged.
     */
    public Incident saveDetected(Incident incident) {
        if (incident == null) {
            throw new IllegalArgumentException("Incident obligatoire");
        }

        boolean isNew = incident.getId() == null
                || incident.getId().isBlank();

        long now = System.currentTimeMillis();

        if (!isNew) {
            return updateDetected(incident, now);
        }

        incident.setId(UUID.randomUUID().toString());
        incident.setTimestamp(now);
        incident.setStatus("OPEN");
        incident.setUpdatedAt(now);
        incident.setDetectedAt(now);

        // La clé de détection active rend l'insertion exclusive (index unique) : si une autre
        // instance vient d'ouvrir l'incident de cette salle pour ce type, l'insertion est refusée.
        try {
            collection.insertOne(toDocument(incident)
                    .append(DETECTION_KEY, detectionKey(incident)));
        } catch (MongoException e) {
            throw duplicateOrRethrow(e, incident);
        }

        incidentChangedEvent.fire(new IncidentChanged(incident, "CREATED"));
        incidentDetectedEvent.fire(new IncidentDetected(incident));

        return incident;
    }

    /**
     * Mise à jour d'un incident existant par le moteur de détection.
     *
     * Seuls les champs issus de la détection sont écrits ($set) : le statut n'est jamais réécrit,
     * pour ne pas annuler un acquittement ou une résolution faits entre-temps par un administrateur.
     * Un incident résolu entre-temps n'est pas modifié (la lecture suivante ouvrira un nouvel incident).
     *
     * La première confirmation par capteur d'un signalement manuel est réservée par une mise à jour
     * conditionnelle atomique (detectedAt et sensorId nuls) : une seule détection peut la gagner,
     * même en cas d'appels concurrents, donc IncidentDetected n'est émis qu'une fois.
     */
    private Incident updateDetected(Incident incident, long now) {
        String id = incident.getId();
        Document fields = new Document("severity", incident.getSeverity())
                .append("occupied", incident.isOccupied())
                .append("sensorId", incident.getSensorId())
                .append("description", incident.getDescription())
                .append("detectionDescription", incident.getDetectionDescription())
                .append("affectedRoomIds", incident.getAffectedRoomIds())
                .append("recommendation", incident.getRecommendation())
                .append("updatedAt", now);
        FindOneAndUpdateOptions returnAfter =
                new FindOneAndUpdateOptions().returnDocument(ReturnDocument.AFTER);

        Document updated = null;
        boolean firstDetection = false;

        if (incident.getDetectedAt() == null) {
            // Le signalement humain (texte, heure) est écrit tel qu'il a été lu : pour un document
            // antérieur à ces champs, fromDocument l'a reconstitué depuis description/timestamp.
            Document claim = new Document(fields)
                    .append("detectedAt", now)
                    .append("reportedDescription", incident.getReportedDescription())
                    .append("reportedAt", incident.getReportedAt())
                    .append(DETECTION_KEY, detectionKey(incident));
            try {
                updated = collection.findOneAndUpdate(
                        and(eq("_id", id), ne("status", "RESOLVED"),
                                eq("detectedAt", null), eq("sensorId", null)),
                        new Document("$set", claim),
                        returnAfter);
            } catch (MongoException e) {
                throw duplicateOrRethrow(e, incident);
            }
            firstDetection = updated != null;
        }

        if (updated == null) {
            updated = collection.findOneAndUpdate(
                    and(eq("_id", id), ne("status", "RESOLVED")),
                    new Document("$set", fields),
                    returnAfter);
        }

        if (updated == null) {
            Incident current = findById(id).orElseThrow(() -> new IllegalStateException(
                    "Incident introuvable lors de sa mise à jour : " + id));
            LOG.info("Incident " + id + " résolu entre-temps : détection non appliquée");
            return current;
        }

        Incident saved = fromDocument(updated);

        incidentChangedEvent.fire(new IncidentChanged(saved, "UPDATED"));

        if (firstDetection) {
            incidentDetectedEvent.fire(new IncidentDetected(saved));
        }

        return saved;
    }

    /**
     * Sauvegarde un signalement manuel.
     *
     * Les informations sensibles sont déterminées côté serveur.
     * Aucun événement IncidentDetected n'est émis.
     */
    public Incident saveReported(
            String buildingId,
            String roomId,
            String type,
            String description) {

        long now = System.currentTimeMillis();

        Incident incident = new Incident();

        incident.setId(UUID.randomUUID().toString());
        incident.setBuildingId(buildingId);
        incident.setRoomId(roomId);
        incident.setSensorId(null);
        incident.setType(type);
        incident.setSeverity("MEDIUM");
        incident.setStatus("OPEN");
        incident.setDescription(description);
        incident.setReportedDescription(description);
        incident.setReportedAt(now);
        incident.setOccupied(false);
        incident.setTimestamp(now);
        incident.setUpdatedAt(now);
        incident.setAffectedRoomIds(List.of(roomId));
        incident.setRecommendation(
                "Signalement manuel : suivre les consignes de sécurité "
                + "du bâtiment et contacter le personnel responsable."
        );

        persistIncident(incident, true);

        incidentChangedEvent.fire(
                new IncidentChanged(incident, "CREATED")
        );

        return incident;
    }

    /**
     * Persistance MongoDB.
     * Un nouvel incident est inséré.
     * Un incident existant est remplacé uniquement s'il existe déjà.
     */
    private void persistIncident(Incident incident, boolean isNew) {
        Document document = toDocument(incident);

        if (isNew) {
            collection.insertOne(document);
            return;
        }

        var result = collection.replaceOne(
                eq("_id", incident.getId()),
                document
        );

        if (result.getMatchedCount() != 1) {
            throw new IllegalStateException(
                    "Incident introuvable lors de sa mise à jour : "
                    + incident.getId()
            );
        }
    }



    public Optional<Incident> updateStatus(String id, String newStatus) {

        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("Identifiant manquant");
        }

        if (!"ACKNOWLEDGED".equals(newStatus)
                && !"RESOLVED".equals(newStatus)) {

            throw new IllegalArgumentException(
                    "Statut invalide : " + newStatus
            );
        }

        Optional<Incident> optional = findById(id);

        if (optional.isEmpty()) {
            return Optional.empty();
        }

        Incident incident = optional.get();

        String currentStatus = incident.getStatus();

        boolean validTransition =
                ("OPEN".equals(currentStatus)
                        && ("ACKNOWLEDGED".equals(newStatus)
                            || "RESOLVED".equals(newStatus)))
                ||
                ("ACKNOWLEDGED".equals(currentStatus)
                        && "RESOLVED".equals(newStatus));

        if (!validTransition) {
            throw new IllegalStateException(
                    "Transition de statut interdite : "
                    + currentStatus + " -> " + newStatus
            );
        }

        long now = System.currentTimeMillis();

        // Mise à jour conditionnée au statut lu : deux administrateurs (ou un acquittement et une
        // résolution) simultanés ne peuvent pas ramener un incident RESOLVED à ACKNOWLEDGED.
        // La résolution libère la clé de détection active (index unique active_detection).
        Document update = new Document("$set", new Document("status", newStatus)
                .append("updatedAt", now));
        if ("RESOLVED".equals(newStatus)) {
            update.append("$unset", new Document(DETECTION_KEY, ""));
        }

        var result = collection.updateOne(
                and(eq("_id", id), eq("status", currentStatus)),
                update
        );

        if (result.getMatchedCount() != 1) {
            if (findById(id).isEmpty()) {
                return Optional.empty();
            }
            throw new IllegalStateException(
                    "Statut modifié entre-temps : transition " + currentStatus + " -> "
                    + newStatus + " refusée"
            );
        }

        incident.setStatus(newStatus);
        incident.setUpdatedAt(now);

        incidentChangedEvent.fire(
                new IncidentChanged(incident, newStatus.equals("RESOLVED")
                        ? "RESOLVED" : "UPDATED")
        );

        return Optional.of(incident);
    }


    private Incident saveWithoutEvent(Incident incident) {
        collection.replaceOne(
                eq("_id", incident.getId()),
                toDocument(incident),
                new com.mongodb.client.model.ReplaceOptions().upsert(true)
        );

        return incident;
    }

    public Optional<Incident> findActiveIncident(
            String roomId, String type) {

        Document document = collection.find(
                new Document("roomId", roomId)
                        .append("type", type)
                        .append("status", "OPEN")
        ).sort(descending("timestamp")).first();

        return Optional.ofNullable(
                document == null ? null : fromDocument(document)
        );
    }

    private Document toDocument(Incident incident) {
        return new Document("_id", incident.getId())
                .append("buildingId", incident.getBuildingId())
                .append("roomId", incident.getRoomId())
                .append("sensorId", incident.getSensorId())
                .append("type", incident.getType())
                .append("severity", incident.getSeverity())
                .append("status", incident.getStatus())
                .append("description", incident.getDescription())
                .append("occupied", incident.isOccupied())
                .append("timestamp", incident.getTimestamp())
                .append("updatedAt", incident.getUpdatedAt())
                .append("affectedRoomIds", incident.getAffectedRoomIds())
                .append("recommendation", incident.getRecommendation())
                .append("detectedAt", incident.getDetectedAt())
                .append("reportedDescription", incident.getReportedDescription())
                .append("reportedAt", incident.getReportedAt())
                .append("detectionDescription", incident.getDetectionDescription());
    }

    private Incident fromDocument(Document document) {
        Incident incident = new Incident();

        incident.setId(document.getString("_id"));
        incident.setBuildingId(document.getString("buildingId"));
        incident.setRoomId(document.getString("roomId"));
        incident.setSensorId(document.getString("sensorId"));
        incident.setType(document.getString("type"));
        incident.setSeverity(document.getString("severity"));
        incident.setStatus(document.getString("status"));
        incident.setDescription(document.getString("description"));
        incident.setOccupied(
                Boolean.TRUE.equals(document.getBoolean("occupied"))
        );

        Number timestamp = document.get("timestamp", Number.class);
        Number updatedAt = document.get("updatedAt", Number.class);

        incident.setTimestamp(timestamp == null ? 0 : timestamp.longValue());
        incident.setUpdatedAt(updatedAt == null ? 0 : updatedAt.longValue());

        List<String> rooms = document.getList(
                "affectedRoomIds", String.class, new ArrayList<>()
        );

        incident.setAffectedRoomIds(rooms);
        incident.setRecommendation(document.getString("recommendation"));

        // Documents antérieurs à detectedAt : un incident portant un capteur vient du moteur de
        // détection, qui a déjà déclenché ses réactions à la création (ancien comportement).
        Number detectedAt = document.get("detectedAt", Number.class);
        if (detectedAt != null) {
            incident.setDetectedAt(detectedAt.longValue());
        } else if (incident.getSensorId() != null) {
            incident.setDetectedAt(incident.getTimestamp());
        }

        // Signalement humain et description de détection, avec reconstitution pour les documents
        // antérieurs : sans capteur ni detectedAt, description et timestamp sont ceux du signalement ;
        // avec un capteur, description est celle de la détection.
        Number reportedAt = document.get("reportedAt", Number.class);
        incident.setReportedAt(reportedAt == null ? null : reportedAt.longValue());
        incident.setReportedDescription(document.getString("reportedDescription"));
        incident.setDetectionDescription(document.getString("detectionDescription"));
        boolean legacy = !document.containsKey("reportedDescription")
                && !document.containsKey("detectionDescription");
        if (legacy && incident.getDetectedAt() == null) {
            incident.setReportedDescription(incident.getDescription());
            incident.setReportedAt(incident.getTimestamp());
        } else if (legacy) {
            incident.setDetectionDescription(incident.getDescription());
        }

        return incident;
    }
}
