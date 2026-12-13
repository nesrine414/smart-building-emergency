package com.smartbuilding.iam;

import static org.junit.jupiter.api.Assertions.assertEquals;
import com.smartbuilding.iam.boundaries.OAuth2Resource;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import org.junit.jupiter.api.Test;

/** URI de retour de développement local : opt-in explicite, exactes, boucle locale uniquement. */
class OAuth2DevRedirectUrisTest {

    @Test
    void absentOrBlank_meansProductionOnly() {
        assertTrue(OAuth2Resource.devRedirectUris(null).isEmpty());
        assertTrue(OAuth2Resource.devRedirectUris("  ").isEmpty());
    }

    @Test
    void localCallbacks_perClient_exactEntries() {
        assertEquals(Set.of("sbe-front=http://127.0.0.1:4200/callback", "sbe-admin=http://127.0.0.1:4201/callback"),
                OAuth2Resource.devRedirectUris(
                        "sbe-front=http://127.0.0.1:4200/callback, sbe-admin=http://127.0.0.1:4201/callback"));
    }

    @Test
    void httpsLoopback_ofTheAngularDevServer_isAccepted() {
        assertEquals(Set.of("sbe-front=https://127.0.0.1:4200/callback", "sbe-admin=https://localhost:4201/callback"),
                OAuth2Resource.devRedirectUris(
                        "sbe-front=https://127.0.0.1:4200/callback,sbe-admin=https://localhost:4201/callback"));
    }

    @Test
    void publicDomains_wildcards_unknownClients_andMalformedEntries_areIgnored() {
        assertTrue(OAuth2Resource.devRedirectUris(String.join(",",
                "sbe-front=https://attaquant.example/callback",
                "sbe-front=http://evil.example/callback",
                "sbe-front=http://127.0.0.1:4200/*",
                "sbe-front=http://127.0.0.1:4200/autre",
                "client-inconnu=http://127.0.0.1:4200/callback",
                "=http://127.0.0.1:4200/callback",
                "sbe-admin=",
                "sans-egal")).isEmpty());
    }
}
