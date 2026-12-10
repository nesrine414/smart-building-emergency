package com.smartbuilding.entities;

import jakarta.nosql.Column;
import jakarta.nosql.Entity;
import jakarta.nosql.Id;

@Entity
public class User {

    @Id
    private String id;

    @Column
    private String username;

    @Column
    private String passwordHash;

    @Column
    private String role; // "ADMIN" ou "OCCUPANT"

    @Column
    private String name;

    /**
     * Bâtiments accessibles à un OCCUPANT (identifiants, ex. « building-1 »). Absent ou vide : aucun bâtiment.
     * Ignoré pour un ADMIN (tous les bâtiments). Champ facultatif : les comptes existants n'en ont pas.
     */
    @Column
    private java.util.List<String> buildingIds;

    public User() {}

    public User(String id, String username, String passwordHash, String role, String name) {
        this.id = id;
        this.username = username;
        this.passwordHash = passwordHash;
        this.role = role;
        this.name = name;
    }

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }

    public String getUsername() { return username; }
    public void setUsername(String username) { this.username = username; }

    public String getPasswordHash() { return passwordHash; }
    public void setPasswordHash(String passwordHash) { this.passwordHash = passwordHash; }

    public String getRole() { return role; }
    public void setRole(String role) { this.role = role; }

    public String getName() { return name; }
    public void setName(String name) { this.name = name; }

    public java.util.List<String> getBuildingIds() { return buildingIds; }
    public void setBuildingIds(java.util.List<String> buildingIds) { this.buildingIds = buildingIds; }
}