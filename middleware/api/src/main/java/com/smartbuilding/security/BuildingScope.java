package com.smartbuilding.security;

import jakarta.ws.rs.core.SecurityContext;
import java.util.Set;

/**
 * Périmètre de bâtiments d'un utilisateur authentifié.
 * ADMIN : tous les bâtiments. OCCUPANT : les bâtiments de son compte (User.buildingIds) ; aucun s'il n'en a pas.
 * Appliqué côté serveur (REST et WebSocket) : modifier un paramètre HTTP ne donne accès à rien de plus.
 */
public final class BuildingScope {

    /** Clé de la session WebSocket (userProperties) qui porte le périmètre. */
    public static final String SESSION_PROPERTY = "sbe.buildingScope";

    private static final BuildingScope ALL = new BuildingScope(true, Set.of());
    private static final BuildingScope NONE = new BuildingScope(false, Set.of());

    private final boolean all;
    private final Set<String> buildingIds;

    private BuildingScope(boolean all, Set<String> buildingIds) {
        this.all = all;
        this.buildingIds = buildingIds;
    }

    public static BuildingScope all() {
        return ALL;
    }

    public static BuildingScope none() {
        return NONE;
    }

    public static BuildingScope of(Set<String> buildingIds) {
        return buildingIds == null || buildingIds.isEmpty() ? NONE : new BuildingScope(false, Set.copyOf(buildingIds));
    }

    /** Périmètre porté par le contexte de sécurité de la requête ; sans contexte authentifié : aucun bâtiment. */
    public static BuildingScope of(SecurityContext context) {
        return context instanceof ScopedSecurityContext scoped ? scoped.buildingScope() : NONE;
    }

    public boolean isAll() {
        return all;
    }

    public Set<String> buildingIds() {
        return buildingIds;
    }

    /** true si le bâtiment est accessible ; un identifiant absent n'est accessible qu'à un ADMIN. */
    public boolean allows(String buildingId) {
        return all || (buildingId != null && buildingIds.contains(buildingId));
    }

    @Override
    public String toString() {
        return all ? "tous les bâtiments" : buildingIds.isEmpty() ? "aucun bâtiment" : "bâtiments " + buildingIds;
    }
}
