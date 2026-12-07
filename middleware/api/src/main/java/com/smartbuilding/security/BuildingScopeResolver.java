package com.smartbuilding.security;

import com.smartbuilding.entities.User;
import com.smartbuilding.repositories.UserRepository;
import jakarta.annotation.PostConstruct;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Calcule le périmètre de bâtiments d'un utilisateur à partir de son rôle (jeton) et de son compte (MongoDB).
 * ADMIN : tous. Autre rôle : User.buildingIds ; compte introuvable, champ absent ou base illisible : aucun.
 * Résultat en cache 60 s par utilisateur (une lecture par minute, pas par requête).
 */
@ApplicationScoped
public class BuildingScopeResolver {

    private static final Logger LOG = Logger.getLogger(BuildingScopeResolver.class.getName());
    static final long CACHE_MILLIS = 60_000;

    private record Entry(BuildingScope scope, long at) {
    }

    @Inject
    UserRepository userRepository;

    private Function<String, Optional<User>> findUser;
    private LongSupplier clock = System::currentTimeMillis;
    private final Map<String, Entry> cache = new ConcurrentHashMap<>();

    @PostConstruct
    void init() {
        findUser = username -> userRepository.findByUsername(username);
    }

    /** Pour les tests : source des comptes et horloge fournies. */
    void init(Function<String, Optional<User>> findUser, LongSupplier clock) {
        this.findUser = findUser;
        this.clock = clock;
    }

    /**
     * Périmètre de la requête courante. RESTEasy injecte dans les ressources un mandataire du SecurityContext
     * (et non l'objet posé par SecurityFilter) : le périmètre est donc recalculé à partir de ce que le
     * mandataire délègue (identité et rôle ADMIN). Sans utilisateur authentifié : aucun bâtiment.
     */
    public BuildingScope scopeOf(jakarta.ws.rs.core.SecurityContext context) {
        if (context instanceof ScopedSecurityContext scoped) {
            return scoped.buildingScope();
        }
        if (context == null || context.getUserPrincipal() == null) {
            return BuildingScope.none();
        }
        if (context.isUserInRole("ADMIN")) {
            return BuildingScope.all();
        }
        return resolve(context.getUserPrincipal().getName(), "OCCUPANT");
    }

    public BuildingScope resolve(String username, String role) {
        if (role != null && role.equalsIgnoreCase("ADMIN")) {
            return BuildingScope.all();
        }
        if (username == null || username.isBlank()) {
            return BuildingScope.none();
        }
        long now = clock.getAsLong();
        Entry entry = cache.get(username);
        if (entry != null && now - entry.at() <= CACHE_MILLIS) {
            return entry.scope();
        }
        BuildingScope scope;
        try {
            scope = findUser.apply(username)
                    .map(User::getBuildingIds)
                    .map(ids -> {
                        Set<String> clean = new LinkedHashSet<>();
                        ids.stream().filter(id -> id != null && !id.isBlank()).map(String::trim).forEach(clean::add);
                        return BuildingScope.of(clean);
                    })
                    .orElse(BuildingScope.none());
        } catch (RuntimeException e) {
            // Refus par défaut si le périmètre ne peut pas être lu ; non mis en cache.
            LOG.log(Level.WARNING, "Perimetre de batiments illisible pour " + username + " : aucun batiment", e);
            return BuildingScope.none();
        }
        cache.put(username, new Entry(scope, now));
        return scope;
    }
}
