# Commandes d'actionneurs : exécution unique et limites (2026-12-06)

## Ce qui garantit l'unicité aujourd'hui

Les commandes automatiques (sirène, issue de secours, ventilation, vanne de gaz) sont publiées par
`MqttActuatorService.onIncidentDetected`, appelé uniquement quand `IncidentService` émet `IncidentDetected`.
Cet événement n'est émis qu'après une **transition d'état atomique persistée dans MongoDB** :

- création d'un incident : `insertOne` avec la clé `activeDetectionKey` (bâtiment|salle|type), protégée par
  l'index unique partiel `active_detection` ; une seconde insertion concurrente est refusée ;
- première confirmation par capteur d'un signalement manuel : `findOneAndUpdate` conditionnel
  (`detectedAt` nul et `sensorId` nul) ; une seule mise à jour peut réussir.

L'incident joue donc le rôle d'identifiant d'événement : une paire de commandes par incident, portant son
`incidentId`. La déduplication des mesures (`readingId`) n'intervient pas dans cette garantie.

Vérifié sur MongoDB réel (`ActuatorMultiInstanceTest`, 3 instances × 8 fils, répété) : concurrence sur la
première détection, sur la confirmation d'un signalement, répétitions et redistributions après reconnexion,
réouverture après résolution. Contre-épreuve : sans l'index unique ni la condition, les commandes sont
publiées 3 fois (12 échecs sur 12).

## Limites (non couvertes, configuration actuelle : une seule instance WildFly)

| Cas | Effet | Gravité |
|---|---|---|
| Arrêt du backend entre la transition MongoDB et la publication MQTT | commande perdue (au plus une fois) | l'incident reste visible et l'admin peut commander à la main |
| Broker indisponible au moment de la publication | commande perdue, journalisée (`Publication impossible`) | idem |
| Redistribution QoS 1 de la commande à l'Edge | l'Edge peut l'appliquer deux fois | sans effet : actions idempotentes (ON, OPEN, CLOSE) |
| Commande manuelle (REST) répétée | republiée | voulu (action explicite de l'administrateur) |

## Évolution proposée si plusieurs instances ou une garantie « au moins une fois » sont requises

Boîte d'envoi persistée (non implémentée : la configuration actuelle n'en a pas besoin) :
1. `commandId` déterministe = UUID(incidentId|actionneur|action), ajouté au message `cmd` (champ additionnel,
   ignoré par les anciens Edge) ;
2. collection `actuator_commands`, `_id` = commandId (unique), état `PENDING` écrit dans la même étape que la
   transition de l'incident, puis `SENT` après publication, `CONFIRMED` à réception de `.../actuator` ;
3. tâche de reprise : republie les `PENDING`/`SENT` non confirmés après N secondes (une seule instance la
   gagne par mise à jour conditionnelle) ;
4. côté Edge : mémoriser les derniers `commandId` appliqués et ignorer un doublon.
