# Passerelle Node-RED : MQTT TLS 8883 et comptes par étage (2026-12-06)

## Configuration (`nodered/`)

| Élément | Valeur |
|---|---|
| Transport | MQTT 5 sur TLS, port 8883 (`usetls: true`), plus de 1883 en clair |
| Broker | `${MQTT_BROKER_HOST}` (Compose : `hivemq`, présent dans le SAN du certificat du broker) |
| Certificat | nœud `tls-sbe-ca` : CA `${MQTT_CA_FILE}` (CA du projet, `infra/mqtt/certs/ca.pem`), `verifyservercert: true`, `servername` = hôte du broker. Aucun `rejectUnauthorized=false`. |
| Comptes | une connexion par étage : `pi-etage-1` (onglet Étage 1), `pi-etage-2` (onglet Étage 2) ; droits RBAC limités à `smartbuilding/building-1/room-N01/...` |
| Identifiants | `flows_cred.template.json` (versionné) : références `${MQTT_PI_ETAGE_1_PASSWORD}`, `${MQTT_PI_ETAGE_2_PASSWORD}` seulement. `settings.js` le recopie au démarrage dans `flows_cred.json` (ignoré par Git), `credentialSecret: false`. Ne jamais saisir de mot de passe dans l'éditeur. |
| edgeId | `pi-etage-1` sur room-101, `pi-etage-2` sur room-201 (identique au compte) |
| room-102 | nœud d'injection **désactivé** (`d: true`), rien n'est supprimé : voir ci-dessous |

Lancement local : `docker compose -f docker-compose.yml -f docker-compose.secure.yml up -d` (le fichier
`docker-compose.secure.yml` fournit à Node-RED l'hôte, la CA et les deux mots de passe du `.env`).

Vérifié par `iot/simulator/tests/test_rbac_edges.sh` (phase C) : Node-RED 5.0.10, broker HiveMQ en configuration
de production (`config-tls-only.xml`) avec File RBAC ; messages reçus avec le bon compte et le bon edgeId ;
contre-épreuve avec une CA étrangère : aucune connexion.

## room-102 : affectation à décider (aucune n'est appliquée)

Faits : room-102 est au 1er étage (`BuildingManager`, plan du Front Office, sortie « Escalier B ») ; le compte
`pi-etage-1` n'a le droit de publier que `building-1/room-101` (broker, `gen_credentials.py`, simulateur).

| Option | Changement | Conséquence |
|---|---|---|
| A. Le Raspberry Pi de l'étage 1 couvre aussi room-102 | `gen_credentials.py` : `pi-etage-1` → salles room-101 et room-102 ; `EdgeRegistry` ; simulateur `EDGE_ACCOUNT_ROOMS` ; réactiver le flux avec `edgeId: 'pi-etage-1'` | Un Edge par étage, conforme au nom « pi-etage-N » ; le RBAC s'élargit d'une salle |
| B. Un équipement distinct pour room-102 | nouveau compte (ex. `pi-salle-102`) limité à `building-1/room-102`, son mot de passe, son entrée dans `EdgeRegistry`, broker Node-RED dédié | Isolation maximale ; un équipement et un secret de plus à gérer |
| C. room-102 n'a pas d'Edge physique (démonstration) | laisser le flux désactivé, ou le publier sans edgeId avec le compte de démonstration `sbe-device` (portée MQTT_DEVICE_SCOPE incluant room-102) | Pas de nouvel Edge ; la mesure apparaît « source inconnue » |

Informations physiques nécessaires pour choisir :
1. Y a-t-il un capteur réel dans room-102, et sur quel équipement est-il câblé (GPIO, Wi-Fi, bus) ?
2. Quel Raspberry Pi exécute Node-RED pour l'étage 1, et peut-il joindre les capteurs de room-102 (portée, câblage) ?
3. Combien de Raspberry Pi seront réellement installés (un par étage ou un par salle) ?
4. Qui détient les secrets de chaque équipement (Inès) ?
