package com.smartbuilding.services;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.mongodb.MongoClientSettings;
import com.mongodb.MongoCredential;
import java.util.Map;
import org.junit.jupiter.api.Test;

class MongoConnectionTest {

    @Test
    void production_jnosqlCredentialsAreUsed() {
        MongoClientSettings s = MongoConnection.settings(Map.of(
                "JNOSQL_MONGODB_USER", "app", "JNOSQL_MONGODB_PASSWORD", "pw",
                "JNOSQL_MONGODB_AUTHENTICATION_SOURCE", "admin"));
        MongoCredential c = s.getCredential();
        assertEquals("app", c.getUserName());
        assertEquals("admin", c.getSource());
        assertArrayEquals("pw".toCharArray(), c.getPassword());
        assertEquals("localhost:27017", s.getClusterSettings().getHosts().get(0).toString());
    }

    @Test
    void jnosqlHostAndDefaultAuthenticationSource() {
        MongoClientSettings s = MongoConnection.settings(Map.of(
                "JNOSQL_MONGODB_HOST", "db.local:27018", "JNOSQL_MONGODB_USER", "app", "JNOSQL_MONGODB_PASSWORD", "pw"));
        assertEquals("admin", s.getCredential().getSource());
        assertEquals("db.local:27018", s.getClusterSettings().getHosts().get(0).toString());
    }

    @Test
    void mongodbUriTakesPrecedence() {
        MongoClientSettings s = MongoConnection.settings(Map.of(
                "MONGODB_URI", "mongodb://other:27019", "JNOSQL_MONGODB_USER", "app"));
        assertNull(s.getCredential());
        assertEquals("other:27019", s.getClusterSettings().getHosts().get(0).toString());
    }

    @Test
    void nothingDefined_localWithoutAuthentication() {
        MongoClientSettings s = MongoConnection.settings(Map.of());
        assertNull(s.getCredential());
        assertEquals("localhost:27017", s.getClusterSettings().getHosts().get(0).toString());
    }
}
