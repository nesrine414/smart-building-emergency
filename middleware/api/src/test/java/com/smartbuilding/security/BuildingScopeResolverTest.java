package com.smartbuilding.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.smartbuilding.entities.User;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class BuildingScopeResolverTest {

    private final Map<String, User> users = new HashMap<>();
    private final AtomicInteger lookups = new AtomicInteger();
    private final AtomicLong now = new AtomicLong(1_000_000);
    private final BuildingScopeResolver resolver = new BuildingScopeResolver();

    {
        resolver.init(u -> { lookups.incrementAndGet(); return Optional.ofNullable(users.get(u)); }, now::get);
    }

    private void user(String name, String role, List<String> buildings) {
        User u = new User("id-" + name, name, "hash", role, name);
        u.setBuildingIds(buildings);
        users.put(name, u);
    }

    @Test
    void admin_seesAllBuildings_withoutLookingUpTheAccount() {
        BuildingScope scope = resolver.resolve("admin", "ADMIN");
        assertTrue(scope.isAll());
        assertTrue(scope.allows("building-2"));
        assertEquals(0, lookups.get());
    }

    @Test
    void occupantWithBuildings_isLimitedToThem() {
        user("alice", "OCCUPANT", List.of("building-1"));
        BuildingScope scope = resolver.resolve("alice", "OCCUPANT");
        assertTrue(scope.allows("building-1"));
        assertFalse(scope.allows("building-2"));
        assertFalse(scope.allows(null), "mesure sans bâtiment : jamais pour un OCCUPANT");
    }

    @Test
    void occupantWithoutBuilding_unknownUser_orMissingRole_seeNothing() {
        user("bob", "OCCUPANT", null);
        user("carol", "OCCUPANT", List.of());
        user("dave", "OCCUPANT", Arrays.asList(" ", null));
        for (String name : List.of("bob", "carol", "dave", "inconnu")) {
            BuildingScope scope = resolver.resolve(name, "OCCUPANT");
            assertFalse(scope.isAll(), name);
            assertEquals(Set.of(), scope.buildingIds(), name);
            assertFalse(scope.allows("building-1"), name);
        }
        assertFalse(resolver.resolve(null, null).allows("building-1"));
    }

    /** Contexte qui n'est PAS un ScopedSecurityContext : comme le mandataire injecté par RESTEasy. */
    private static jakarta.ws.rs.core.SecurityContext wrapped(String username, String role) {
        return (jakarta.ws.rs.core.SecurityContext) java.lang.reflect.Proxy.newProxyInstance(
                jakarta.ws.rs.core.SecurityContext.class.getClassLoader(),
                new Class<?>[] {jakarta.ws.rs.core.SecurityContext.class},
                (p, m, a) -> switch (m.getName()) {
                    case "getUserPrincipal" -> username == null ? null : (java.security.Principal) () -> username;
                    case "isUserInRole" -> role != null && role.equalsIgnoreCase((String) a[0]);
                    default -> null;
                });
    }

    @Test
    void wrappedContextOfRestEasy_isResolvedFromIdentityAndRole() {
        user("alice", "OCCUPANT", List.of("building-1"));
        assertTrue(resolver.scopeOf(wrapped("admin", "ADMIN")).isAll(), "ADMIN via le mandataire : tous");
        BuildingScope alice = resolver.scopeOf(wrapped("alice", "OCCUPANT"));
        assertTrue(alice.allows("building-1"));
        assertFalse(alice.allows("building-2"));
        assertFalse(resolver.scopeOf(wrapped(null, null)).allows("building-1"), "non authentifié : aucun");
        assertFalse(resolver.scopeOf(null).allows("building-1"));
    }

    @Test
    void unreadableDatabase_deniesAndIsNotCached() {
        BuildingScopeResolver failing = new BuildingScopeResolver();
        AtomicInteger calls = new AtomicInteger();
        failing.init(u -> { calls.incrementAndGet(); throw new IllegalStateException("MongoDB indisponible"); }, now::get);
        assertFalse(failing.resolve("alice", "OCCUPANT").allows("building-1"));
        failing.resolve("alice", "OCCUPANT");
        assertEquals(2, calls.get(), "refus non mis en cache : nouvelle lecture à la requête suivante");
    }

    @Test
    void cache_oneLookupPerMinute_thenAssignmentChangesApply() {
        user("alice", "OCCUPANT", List.of("building-1"));
        resolver.resolve("alice", "OCCUPANT");
        resolver.resolve("alice", "OCCUPANT");
        assertEquals(1, lookups.get());
        users.get("alice").setBuildingIds(List.of("building-2"));
        now.addAndGet(BuildingScopeResolver.CACHE_MILLIS + 1);
        assertTrue(resolver.resolve("alice", "OCCUPANT").allows("building-2"));
        assertFalse(resolver.resolve("alice", "OCCUPANT").allows("building-1"));
    }
}
