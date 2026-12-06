package com.smartbuilding.services;

import com.mongodb.MongoException;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.Accumulators;
import com.mongodb.client.model.Aggregates;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Indexes;
import com.mongodb.client.model.Sorts;
import com.smartbuilding.entities.SensorReading;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import jakarta.enterprise.context.ApplicationScoped;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bson.Document;

/**
 * Dernière mesure de chaque capteur, par source : (bâtiment, salle, capteur, Edge).
 *
 * Utilisé par les PWA au chargement et après une reconnexion WebSocket : contrairement à
 * GET /api/readings?limit=N (N mesures les plus récentes, tous capteurs confondus), aucun capteur
 * n'est évincé par un Edge plus bavard, et un Edge silencieux garde sa dernière valeur.
 * Calcul côté MongoDB (tri + regroupement) sur une fenêtre bornée (maxAgeHours).
 */
@ApplicationScoped
public class LatestReadingsService {

    private static final Logger LOG = Logger.getLogger(LatestReadingsService.class.getName());

    private MongoClient mongoClient;
    private MongoCollection<Document> collection;

    @PostConstruct
    public void init() {
        String uri = System.getenv("MONGODB_URI");
        if (uri == null || uri.isBlank()) {
            uri = "mongodb://localhost:27017";
        }
        mongoClient = MongoClients.create(uri);
        // Même base et même collection que SensorReading (Jakarta NoSQL : @Entity("readings")).
        init(mongoClient.getDatabase("smartbuilding").getCollection("readings"));
    }

    /** Pour les tests : collection fournie sans conteneur CDI. */
    void init(MongoCollection<Document> collection) {
        this.collection = collection;
        try {
            collection.createIndex(Indexes.descending("timestamp"));
        } catch (MongoException e) {
            LOG.log(Level.WARNING, "Index readings.timestamp non créé (lecture plus lente)", e);
        }
    }

    @PreDestroy
    public void close() {
        if (mongoClient != null) {
            mongoClient.close();
        }
    }

    /**
     * @param maxAgeHours fenêtre en heures (1 à 168) : un capteur muet depuis plus longtemps n'est pas renvoyé
     * @param now         instant de référence (ms)
     */
    public List<SensorReading> latestPerSensor(int maxAgeHours, long now) {
        int hours = Math.max(1, Math.min(168, maxAgeHours));
        long since = now - hours * 3_600_000L;

        Document groupKey = new Document("buildingId", "$buildingId")
                .append("roomId", "$roomId")
                .append("sensorId", "$sensorId")
                .append("edgeId", new Document("$ifNull", java.util.Arrays.asList("$edgeId", null)));

        List<SensorReading> result = new ArrayList<>();
        for (Document group : collection.aggregate(List.of(
                Aggregates.match(Filters.gte("timestamp", since)),
                Aggregates.sort(Sorts.descending("timestamp")),
                Aggregates.group(groupKey, Accumulators.first("latest", "$$ROOT")),
                Aggregates.replaceRoot("$latest"),
                Aggregates.sort(Sorts.orderBy(Sorts.ascending("buildingId", "roomId", "sensorId"))))
        ).allowDiskUse(true)) {
            result.add(fromDocument(group));
        }
        return result;
    }

    private static SensorReading fromDocument(Document d) {
        SensorReading r = new SensorReading();
        Object id = d.get("_id");
        r.setId(id == null ? null : id.toString());
        r.setBuildingId(d.getString("buildingId"));
        r.setRoomId(d.getString("roomId"));
        r.setSensorId(d.getString("sensorId"));
        r.setType(d.getString("type"));
        r.setUnit(d.getString("unit"));
        r.setEdgeId(d.getString("edgeId"));
        Number ts = d.get("timestamp", Number.class);
        r.setTimestamp(ts == null ? 0 : ts.longValue());
        Number value = d.get("value", Number.class);
        r.setValue(value == null ? 0 : value.doubleValue());
        return r;
    }
}
