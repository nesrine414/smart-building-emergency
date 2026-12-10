package com.smartbuilding.mqtt;

import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.logging.Logger;

/**
 * Edge connus et emplacements (bâtiment/salle) que leur compte MQTT a le droit de publier.
 *
 * <p>Miroir de {@code EDGE_ACCOUNTS} dans {@code infra/mqtt/gen_credentials.py} (RBAC HiveMQ :
 * {@code pi-etage-N} ne peut publier que {@code smartbuilding/building-1/room-N01/...}). Le test
 * {@code EdgeRegistryTest} échoue si les deux listes divergent.
 *
 * <p>L'edgeId du message est déclaratif : le backend ne connaît pas le compte MQTT de l'émetteur.
 * Ce registre empêche seulement qu'un client se présente comme un Edge enregistré à un emplacement que
 * ce compte ne peut pas publier (usurpation détectable). La séparation réelle des Edge repose sur le
 * RBAC du broker (topic autorisé par compte).
 */
final class EdgeRegistry {

    private static final Logger LOG = Logger.getLogger(EdgeRegistry.class.getName());

    /** Préfixe réservé aux Edge physiques : un identifiant non enregistré avec ce préfixe est refusé. */
    static final String RESERVED_PREFIX = "pi-etage-";

    /** edgeId -> emplacements autorisés, au format « bâtiment/salle ». */
    static final Map<String, Set<String>> LOCATIONS_BY_EDGE = Map.of(
            "pi-etage-1", Set.of("building-1/101"),
            "pi-etage-2", Set.of("building-1/201"),
            "pi-etage-3", Set.of("building-1/301"));

    private EdgeRegistry() {
    }

    /**
     * edgeId à enregistrer pour une mesure reçue sur {@code buildingId}/{@code roomId} :
     * <ul>
     *   <li>null si absent ;</li>
     *   <li>l'identifiant canonique d'un Edge enregistré si l'emplacement fait partie des siens ;</li>
     *   <li>null (journalisé) si l'identifiant désigne un Edge enregistré, à la casse près, pour un autre
     *       bâtiment ou une autre salle, ou s'il utilise le préfixe réservé sans être enregistré ;</li>
     *   <li>l'identifiant tel quel sinon (source déclarative non enregistrée, par exemple une passerelle de démonstration).</li>
     * </ul>
     * La mesure elle-même est toujours conservée.
     */
    static String verified(String edgeId, String buildingId, String roomId, String topic) {
        if (edgeId == null) {
            return null;
        }
        String lower = edgeId.toLowerCase(Locale.ROOT);
        Set<String> locations = LOCATIONS_BY_EDGE.get(lower);
        if (locations != null) {
            if (locations.contains(buildingId + "/" + roomId)) {
                return lower;
            }
            LOG.warning("edgeId " + lower + " non autorise pour " + buildingId + "/" + roomId
                    + " (emplacements du compte : " + locations + ") : ignore sur " + topic
                    + ", mesure conservee sans edgeId");
            return null;
        }
        if (lower.startsWith(RESERVED_PREFIX)) {
            LOG.warning("edgeId reserve non enregistre (" + edgeId + ") ignore sur " + topic
                    + ", mesure conservee sans edgeId");
            return null;
        }
        return edgeId;
    }
}
