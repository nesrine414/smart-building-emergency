package com.smartbuilding.security;

import jakarta.ws.rs.core.SecurityContext;
import java.security.Principal;

/** Contexte de sécurité d'une requête authentifiée : identité, rôle et périmètre de bâtiments. */
public final class ScopedSecurityContext implements SecurityContext {

    private final String username;
    private final String role;
    private final boolean secure;
    private final BuildingScope buildingScope;

    public ScopedSecurityContext(String username, String role, boolean secure, BuildingScope buildingScope) {
        this.username = username;
        this.role = role;
        this.secure = secure;
        this.buildingScope = buildingScope;
    }

    @Override
    public Principal getUserPrincipal() {
        return () -> username;
    }

    @Override
    public boolean isUserInRole(String r) {
        return role != null && role.equalsIgnoreCase(r);
    }

    @Override
    public boolean isSecure() {
        return secure;
    }

    @Override
    public String getAuthenticationScheme() {
        return "Bearer";
    }

    public BuildingScope buildingScope() {
        return buildingScope;
    }
}
