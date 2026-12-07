package com.smartbuilding.mqtt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class EdgeRegistryTest {

    /** Le registre du backend et les comptes RBAC générés pour HiveMQ ne doivent pas diverger. */
    @Test
    void registry_matchesTheRbacAccountsOfGenCredentials() throws Exception {
        Path script = Path.of("..", "..", "infra", "mqtt", "gen_credentials.py");
        assertTrue(Files.exists(script), "introuvable : " + script.toAbsolutePath());
        String source = Files.readString(script, StandardCharsets.UTF_8);
        int start = source.indexOf("EDGE_ACCOUNTS = {");
        // Les comptes Raspberry Pi (travail d'Inès) ne sont pas encore commités dans gen_credentials.py :
        // comparaison impossible, test ignoré (et non réussi) jusqu'à leur intégration.
        org.junit.jupiter.api.Assumptions.assumeTrue(start >= 0,
                "EDGE_ACCOUNTS absent de gen_credentials.py (comptes Edge d'Inès non commités) : comparaison ignorée");
        String block = source.substring(start, source.indexOf('}', start));
        // "pi-etage-1": ("edge_etage_1", "MQTT_PI_ETAGE_1_PASSWORD", "room-101", "bld-01"),
        Matcher m = Pattern.compile("\"([^\"]+)\"\\s*:\\s*\\(\\s*\"[^\"]*\"\\s*,\\s*\"[^\"]*\"\\s*,\\s*\"([^\"]+)\"\\s*,"
                + "\\s*\"([^\"]+)\"\\s*\\)").matcher(block);
        Map<String, Set<String>> rbac = new TreeMap<>();
        while (m.find()) {
            rbac.put(m.group(1), Set.of(m.group(3) + "/" + m.group(2)));
        }
        assertEquals(3, rbac.size(), "trois comptes Edge (salle et bâtiment) attendus dans gen_credentials.py");
        assertEquals(rbac, new TreeMap<>(EdgeRegistry.LOCATIONS_BY_EDGE));
    }

    @Test
    void verified_rules() {
        assertNull(EdgeRegistry.verified(null, "bld-01", "room-101", "t"));
        assertEquals("pi-etage-1", EdgeRegistry.verified("pi-etage-1", "bld-01", "room-101", "t"));
        assertNull(EdgeRegistry.verified("pi-etage-1", "bld-01", "room-102", "t"), "autre salle");
        assertNull(EdgeRegistry.verified("pi-etage-1", "bld-02", "room-101", "t"), "autre bâtiment");
        assertNull(EdgeRegistry.verified("pi-etage-2", "bld-01", "room-101", "t"));
        assertEquals("pi-etage-2", EdgeRegistry.verified("PI-ETAGE-2", "bld-01", "room-201", "t"));
        assertNull(EdgeRegistry.verified("pi-etage-4", "bld-01", "room-401", "t"));
        assertEquals("gateway-lab", EdgeRegistry.verified("gateway-lab", "bld-01", "room-102", "t"));
    }
}
