package com.smartbuilding.services;

import com.mongodb.ConnectionString;
import com.mongodb.MongoClientSettings;
import com.mongodb.MongoCredential;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import java.util.Map;

/**
 * Client MongoDB des services qui utilisent le pilote directement (incidents, dernières mesures), configuré
 * comme Jakarta NoSQL pour viser la même base avec les mêmes droits.
 *
 * <ul>
 *   <li>{@code MONGODB_URI} défini : utilisé tel quel (développement local) ;</li>
 *   <li>sinon {@code JNOSQL_MONGODB_HOST} (défaut {@code localhost:27017}) et, si {@code JNOSQL_MONGODB_USER}
 *       est défini, l'authentification {@code JNOSQL_MONGODB_USER} / {@code JNOSQL_MONGODB_PASSWORD} sur
 *       {@code JNOSQL_MONGODB_AUTHENTICATION_SOURCE} (défaut {@code admin}) : configuration de production.</li>
 * </ul>
 */
public final class MongoConnection {

    private MongoConnection() {
    }

    public static MongoClient create() {
        return MongoClients.create(settings(System.getenv()));
    }

    static MongoClientSettings settings(Map<String, String> env) {
        String uri = env.get("MONGODB_URI");
        if (!blank(uri)) {
            return MongoClientSettings.builder().applyConnectionString(new ConnectionString(uri)).build();
        }
        String host = blank(env.get("JNOSQL_MONGODB_HOST")) ? "localhost:27017" : env.get("JNOSQL_MONGODB_HOST").trim();
        MongoClientSettings.Builder builder = MongoClientSettings.builder()
                .applyConnectionString(new ConnectionString("mongodb://" + host));
        String user = env.get("JNOSQL_MONGODB_USER");
        if (!blank(user)) {
            String source = env.get("JNOSQL_MONGODB_AUTHENTICATION_SOURCE");
            String password = env.getOrDefault("JNOSQL_MONGODB_PASSWORD", "");
            builder.credential(MongoCredential.createCredential(user.trim(),
                    blank(source) ? "admin" : source.trim(), password.toCharArray()));
        }
        return builder.build();
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
