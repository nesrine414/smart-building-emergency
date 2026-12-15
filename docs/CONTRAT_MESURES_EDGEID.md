# Contrat des mesures Multi-Edge (edgeId) — version du 2026-12-06

Complète le contrat 3 (mesures MQTT). Seul ajout : le champ facultatif `edgeId`. Les champs et topics
existants sont inchangés ; un Edge qui n'envoie pas `edgeId` reste accepté.

## 1. Publication MQTT par un Edge

Topic : `smartbuilding/{buildingId}/{roomId}/{TYPE}` (TYPE : GAS, SMOKE, TEMPERATURE, HUMIDITY, MOTION),
QoS 1, MQTT TLS 8883, un compte HiveMQ par Edge (RBAC limité à sa salle).

```json
{
  "edgeId": "pi-etage-1",
  "sensorId": "gas-101",
  "type": "GAS",
  "value": 412.5,
  "unit": "ppm",
  "timestamp": 1796563190861
}
```

| Champ | Obligatoire | Règle |
|---|---|---|
| `edgeId` | non | `[A-Za-z0-9._-]{1,64}` ; source déclarée (`pi-etage-1`, `pi-etage-2`, `pi-etage-3`). Valeur invalide : ignorée (journalisée), la mesure est conservée sans edgeId. Voir § 1 bis. |
| `sensorId`, `value` | oui | inchangé |
| `type`, `unit` | non | inchangé (type déduit du topic si absent) |
| `timestamp` | non | millisecondes epoch ; heure de réception si absent |

`buildingId` et `roomId` ne sont pas dans le message : ils viennent du topic (contrôlé par le RBAC du broker).

Edge et salles : `pi-etage-1` → room-101 (étage 1), `pi-etage-2` → room-201 (étage 2), `pi-etage-3` → room-301 (étage 3).
Simulateur : `edgeId` = compte `pi-etage-N` par défaut, ou `--edge-id`. Node-RED : passerelles étage 1 et 2
(MQTT TLS 8883, comptes `pi-etage-1` pour room-101 et `pi-etage-2` pour room-201 ; le flux room-102 est
désactivé tant que son Edge n'est pas décidé : `docs/NODE_RED_MQTT_TLS.md`).

## 1 bis. Confiance et contrôles (edgeId n'est pas une preuve d'identité)

- **Identité réelle : le compte MQTT.** HiveMQ File RBAC (`infra/mqtt/gen_credentials.py`) limite `pi-etage-N`
  à `smartbuilding/building-1/room-N01/{GAS,SMOKE,TEMPERATURE,HUMIDITY,MOTION,actuator}` (publication, non retenue)
  et `smartbuilding/building-1/room-N01/cmd` (abonnement), sans joker sur le bâtiment ni la salle. Testé contre un vrai broker :
  `iot/simulator/tests/test_rbac_edges.sh`.
- **Le broker ne contrôle pas le contenu du message** : un compte autorisé sur sa salle peut y écrire n'importe
  quel edgeId. Le backend ne connaît pas le compte émetteur.
- **Contrôle du backend** (`EdgeRegistry`, miroir de `EDGE_ACCOUNTS`, divergence détectée par `EdgeRegistryTest`) :
  un edgeId `pi-etage-N` n'est conservé que sur le bâtiment et la salle de ce compte ; ailleurs, ou un `pi-etage-*` non
  enregistré, il est ignoré (journalisé) et la mesure est conservée sans edgeId. Un autre identifiant
  (passerelle de démonstration) reste déclaratif.
- **Cohérence du topic** (`RoomLocationCheck`) : un message (mesure ou confirmation d'actionneur) qui place une
  salle connue dans un autre bâtiment que le sien est refusé et journalisé ; une salle inconnue reste acceptée.
- **Compte partagé `sbe-device`** (démonstrations, contrôle `check_mqtt_security.py`) : droits historiques par
  défaut ; `MQTT_DEVICE_SCOPE=building-1/room-101,...` dans `.env` le limite à des salles précises (sans joker).
- **Limite connue** : pas de portée par bâtiment dans l'IAM (les routes
  `/api/readings*` et le WebSocket exigent un jeton valide, sans filtrage par bâtiment).

## 2. Stockage MongoDB (`smartbuilding.readings`)

Champs : `_id`, `buildingId`, `roomId`, `sensorId`, `type`, `value`, `unit`, `timestamp`, `edgeId`.
`_id` d'une mesure MQTT = UUID déterministe de (edgeId, buildingId, roomId, sensorId, type, value, unit,
timestamp) : une redistribution QoS 1 du même message n'est ni réenregistrée ni rediffusée ; deux valeurs
différentes au même horodatage restent deux mesures. Sans `timestamp`, l'heure de réception est utilisée et
rien n'est écarté.
Mesures antérieures : pas de champ `edgeId` (lu comme `null`). Aucune reprise de données, aucune
attribution déduite.

## 3. Diffusion (WebSocket `/api/ws/events`) et REST

- WebSocket : `{"kind": "reading", "data": { ...mesure, "edgeId": "pi-etage-1" | null }}`.
- `GET /api/readings?limit=N` : inchangé, avec `edgeId`.
- `GET /api/readings/latest?maxAgeHours=24` (nouveau, 1 à 168 h) : dernière mesure de chaque
  (bâtiment, salle, capteur, edgeId). Utilisé par les PWA au démarrage et après une reconnexion.

## 4. Affichage (Front Office, Back Office)

- Identité d'une mesure : bâtiment | salle | capteur | edgeId (deux Edge ne se remplacent jamais).
- Une mesure sans edgeId est affichée « Source not declared » (aucune identité déduite) ; elle est masquée dès qu'une
  mesure plus récente du même capteur arrive d'un Edge identifié.
- Filtres : Edge (dont « source inconnue »), bâtiment, salle, capteur. Capteur muet depuis plus de 60 s :
  signalé, dernière valeur et alerte conservées.
