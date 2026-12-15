# Audit final d'intégration — Frontends Angular PWA (Personne 3)

**Auteur du travail :** Rihem Ben Souissi — Front Office, Back Office, intégration OAuth/API/WebSocket, affichage Multi-Edge, audit SSL
**Date :** 2026-12-05 (contrôles en ligne entre 19:51 et 20:10 UTC)
**Dépôt :** `main` @ `4fd527ba` — modifications **non commitées, non poussées, non déployées**
**Rapport précédent :** `docs/RIHEM_FRONTEND_WILDFLY_42_0_1_AUDIT.md` (même jour, phase 1)
**Preuves :** `docs/evidence-2026-12-05/` · `docs/ssl-labs-2026-12-05/` · `docs/propositions/`

Statuts : **PASS** (exécuté, réussi) · **FAIL** (exécuté, échoué) · **WARN** (fonctionne avec réserve) · **NON TESTÉ** (impossible ici, raison donnée)

---

## A. Résumé exécutif

### Ce que Rihem a réalisé (phase 1 + phase finale)

1. **Production débloquée côté code** : les deux PWA appelaient `/api` et `/api/ws/events` en relatif ; sous Undertow, `www`/`admin` ne routent pas l'API (constaté : `index.html` en 404). Les builds de production utilisent désormais `https://api.sbe-team.me/api`, `wss://api.sbe-team.me/api/ws/events` et l'IAM `https://iam.sbe-team.me/iam/api` (vérifiés en ligne : 401 JSON, handshake 101, CORS exact).
2. **Temps réel fiabilisé** : un seul composant de connexion, `ReconnectingSocket`, partagé par les deux PWA et testé (reconnexion exponentielle, aucun doublon de connexion, jeton relu à chaque tentative, messages mal formés ignorés sans couper la connexion, aucun jeton dans les journaux) ; resynchronisation REST après chaque reconnexion ; fusions qui ne laissent jamais une donnée plus ancienne (REST tardif, événement en retard) remplacer une plus récente.
3. **Multi-Edge** : mesures isolées par `bâtiment | salle | capteur` (et non plus `sensorId` seul) ; Front Office : bâtiment, étage, salle, capteur, valeur, unité, date, ancienneté et fraîcheur ; Back Office : bâtiments et salles réels de l'API, plan dessiné depuis les coordonnées réelles, sélection bâtiment/étage, colonne « Location », isolation par bâtiment.
4. **OAuth client** : logique PKCE/JWT extraite dans `oidc-utils.ts` et testée (vecteur RFC 7636, transaction, signatures RS256 réelles, rôles) ; ajout au Back Office du contrôle « même sujet » ID token / access token ; révocation `/revoke` à la déconnexion ; suppression des journaux de diagnostic qui affichaient l'URL du callback (code d'autorisation et `state`).
5. **Données fictives supprimées** : la page « Safety status » affichait 8 états figés (dont **« Gas Detection : ALERT » permanent**, sprinklers, sonorisation, ascenseurs sans source) ; elle affiche maintenant des états calculés à partir des mesures, incidents et de la connexion réelle.
6. **Build statique garanti** : suppression vérifiée (copie isolée puis dépôt) des restes SSR du Back Office ; `npm ci` reproductible ; 66/66 contrôles de build ; aucun secret dans les fichiers livrés.
7. **Undertow** : comportement de la configuration de Nesrine reproduit sur un WildFly 42.0.0 local avec les builds de production ; correctif de fallback SPA (statut 200) et de type MIME du manifeste **prouvé** localement et livré comme proposition (non appliquée).
8. **Audit SSL** : Qualys **A+** sur `www` et `admin`, TLS 1.2/1.3 seulement, chaîne valide, HSTS 2 ans + `includeSubDomains` + `preload` ; domaine **éligible mais non inscrit** à la liste HSTS Preload.

### Ce qui fonctionne réellement (prouvé)

- Builds de production des deux PWA : 0 erreur TypeScript/Angular, 0 avertissement, 66/66 contrôles statiques.
- 103 tests automatisés (50 Front Office + 53 Back Office) : 103 PASS.
- En ligne, sans compte : API (`/td` 200, `/buildings` 401), IAM (découverte conforme), CORS des deux origines vers API/IAM/revoke, WSS (101 puis refus 1003 sans jeton ou jeton invalide), HSTS sur 5 hôtes, certificats, TLS, broker MQTT TLS 8883 joignable.

### Ce qui ne fonctionne pas encore en ligne

- **Les PWA actuellement servies (build du 2026-12-04) n'utilisent pas les corrections** : elles ne peuvent pas joindre l'API ni le WebSocket. Il faut commit + CI/CD (autorisation de Rihem requise).
- Fallback SPA en 404 et MIME du manifeste (configuration Undertow de Nesrine).
- Flux réel Edge → interfaces non observable : aucun compte de test disponible ici et Edge arrêtés (voir F).

---

## B. Front Office (`frontends/frontoffice`, projet `client-pwa`)

### Architecture
Angular 21.2.25, composants autonomes, signals, `@angular/build:application`, sortie `dist/client-pwa/browser`. `Shell` (zone protégée) ouvre le WebSocket ; services racine `AuthService`, `RealtimeService`, `ReadingService`, `IncidentService`, `AlertService` (dérivé des incidents), `BuildingService`.

### Fonctionnalités vérifiées dans le code
| Écran | Source de données | État |
|---|---|---|
| Connexion / callback | IAM (PKCE S256) | testé hors ligne (§ H) |
| Tableau de bord | REST + WebSocket | mesures multi-sources, fraîcheur, date |
| Carte interactive | `/api/buildings` + `/rooms`, incidents | bâtiment/étage réels par défaut (plus de `building-1` codé en dur) |
| Alertes, incidents | `/api/incidents` + événements `incident` | fusion versionnée (`updatedAt`) |
| Safety status | mesures, incidents, connexion | **corrigé** : plus aucun état fictif |
| Notifications, profil, assistant IA | services existants | non modifiés |

### OAuth
Client `sbe-front`, rôle `OCCUPANT` exigé dans l'access token (audience `sbe-api`), callback `https://www.sbe-team.me/callback`, issuer `https://iam.sbe-team.me/iam/api/oauth2`, scope `openid profile`. Transaction PKCE à usage unique (retirée avant validation), expirant à 5 min ; nonce vérifié ; ID token et access token du même `sub` ; renouvellement 60 s avant expiration avec rotation du refresh token ; révocation à la déconnexion. Jetons en mémoire uniquement.

### WebSocket
`wss://api.sbe-team.me/api/ws/events?token=<JWT>` (contrat `EventsWebSocket.java`). `ReconnectingSocket` : 1 s → 30 s. `reconnected$` déclenche le rechargement REST des mesures, incidents et bâtiments.

### Multi-Edge
Clé `buildingId|roomId|sensorId`. Carte « mesure » : `Bâtiment · Floor N · Room X`, valeur + unité, date `dd/MM HH:mm:ss`, « Updated … ago », badge **No recent data** au-delà de **60 s**. Seuil justifié par le système : le backend n'exploite une mesure que 30 s pour la détection (`DetectionEngine.FIRE_WINDOW_MS`), les Edge publient toutes les 2 s → 2 × 30 s = 30 publications manquées.

### PWA
Manifeste « SafeBuilding », `standalone`, 8 icônes (192 et 512 présentes), SW Angular (précache index/JS/CSS/manifeste, aucune donnée API en cache), bandeau de mise à jour (`VERSION_READY`) sans rechargement forcé. Entrée obsolète `/index.csr.html` retirée de `ngsw-config.json`.

### Tests
50 tests (`npm run test:realtime`) — détail § H.

---

## C. Back Office (`frontends/backoffice`, projet `admin-pwa`)

### Architecture
Angular 21.2.25, `outputMode: "static"`, sortie `dist/admin-pwa/browser`. **Restes SSR supprimés** (`server.ts`, `main.server.ts`, `app.config.server.ts`, `app.routes.server.ts`, script `serve:ssr:admin-pwa`, dépendances `express`, `@angular/ssr`, `@angular/platform-server`, `@types/express`) après preuve : aucune cible serveur dans `angular.json`, aucun appel dans `deploy/` ni `.github/`, essai complet sur copie isolée (`npm ci`, build, tests OK). Lockfile : 0 version modifiée, 0 paquet ajouté, 15 retirés. Taille initiale inchangée (282 kB).

### Fonctionnalités
| Élément | État |
|---|---|
| Bâtiments / étages / salles | réels (`/api/buildings`, `/rooms`), sélecteur de bâtiment si plusieurs, premier étage contenant des salles |
| Plan | dessiné depuis `Room.x/y/width/height` (repère 100 × 60), sortie réelle `Room.exit`, grille de repli |
| Incidents | par bâtiment affiché ; rechargés sur événement `incident` et après reconnexion |
| Mesures | polling 5 s **résistant aux erreurs** (`pollWithRecovery`) + événements `reading` instantanés ; historique 50 sans doublon ; colonne **Location** ; alertes gaz avec leur salle |
| Actionneurs | ciblent les salles réelles (`/api/rooms/{roomId}/actuators`) ; aucun actionneur déclenché pendant les tests |

### OAuth
Client `sbe-admin`, rôle `ADMIN` exigé, callback `https://admin.sbe-team.me/callback`. **Corrigé** : contrôle `sub` ID token = access token (absent auparavant) ; contrôle d'origine inutile retiré du renouvellement.

### WebSocket, Multi-Edge, PWA
Même `ReconnectingSocket` (3 s → 30 s) ; isolation par bâtiment dans `isRoomAffected`/`getRoomIncidents`. Manifeste « SafeBuilding Admin » ; titre `AdminPwa` conservé (contrôlé par `deploy-app.sh`).

### Tests
53 tests (50 communs + 3 polling) — § H.

---

## D. Intégration Undertow

### Chemins de déploiement (relus le 2026-12-05)
| Source | Front Office | Back Office |
|---|---|---|
| `deploy/server/deploy-app.sh` (`front_dest`, `--hosts`) | `/var/opt/wildfly/www/root` | `/var/opt/wildfly/www/admin` |
| `deploy/server/bootstrap.sh` | `www/root` | `www/admin` |
| `*-prod.properties` sur `main` (commit `4fd527ba`, Nesrine, 12-04 19:02) | **`/var/opt/wildfly/frontoffice`** | **`/var/opt/wildfly/backoffice`** |
| `*-prod.properties` au commit précédent `329e8fed` | `www/root` | `www/admin` |
| `*-prod.properties` sur `origin/fix/deploy-app-restauration` (Inès) | `www/root` | `www/admin` |

**Incohérence toujours présente**, introduite par le dernier commit de `main`. Valeur cohérente : **`/var/opt/wildfly/www/root` et `/var/opt/wildfly/www/admin`** (script de déploiement, bootstrap, branche d'Inès). La fusion de la branche d'Inès entrera en conflit sur ces deux fichiers : garder `www/…`. Non modifié par Rihem.

### Fichiers statiques
`build-artifacts.sh` copie l'unique `dist/<projet>/browser` ; aucun serveur Node : `start` = `ng serve` (développement uniquement), aucun script `node …server`, aucune référence dans `deploy/` ou `.github/` (contrôle automatisé, § H).

### Routes Angular et MIME — mesuré
| Mesure | Production (2026-12-05) | Réplique locale de `add-host.cli` | Proposition appliquée localement |
|---|---|---|---|
| `/login`, `/callback`, `/dashboard`, `/alerts`, `/incidents`, `/building-map` | index.html, **404** | index.html, **404** | index.html, **200** |
| `/` | 200 | 200 | 200 |
| fichier existant (icônes, `ngsw.json`, worker) | 200 | 200 | 200 |
| JS manquant `/chunk-inexistant.js` | — | **index.html** (404) | vrai 404, pas de HTML Angular |
| `/api/*`, `/iam/*`, `/ws/*` sur `www`/`admin` | index.html 404 | index.html 404 | vrai 404, pas de HTML Angular |
| `manifest.webmanifest` | `application/octet-stream` | `application/octet-stream` | **`application/manifest+json`** |

Banc local : copie temporaire de `C:\wildfly-42.0.0.Final` avec le `standalone.xml` d'origine (archive officielle), ports +1000, builds de production dans une arborescence `www/root`, `www/admin` ; installation locale existante non modifiée ; serveur arrêté après le test. Preuve : `docs/evidence-2026-12-05/undertow-local-test.md`. Constat technique : `mime-mapping` du servlet-container **n'a pas d'effet** sur le handler `file` ; seul un filtre `response-header` fonctionne. Version locale 42.0.0 (cible 42.0.1 : correctif mineur, même Undertow à valider).

Proposition prête : **`docs/propositions/undertow-spa-fallback.cli`** (non appliquée, à valider par Nesrine).

---

## E. Intégration avec Nesrine

**Vérifié :** HTTPS 443 servi sans en-tête Nginx et avec les filtres de ses scripts ; TLS 1.2/1.3 seulement ; HSTS identique sur `www`, `admin`, `api`, `iam`, apex ; découverte OIDC (issuer, S256, RS256, `revocation_endpoint`) ; redirect URIs exactes ; CORS de l'API et de l'IAM (dont `/token` et `/revoke`) pour les deux origines ; API `/td` 200, `/buildings` 401 JSON, 404 API sans `index.html` ; WebSocket : handshake 101 puis fermeture 1003 sans jeton / jeton invalide.

**Non vérifiable :** version WildFly installée (pas d'en-tête `Server`), arrêt effectif de Nginx sur l'instance, connexion réelle (aucun compte de test fourni), émission réelle d'événements WebSocket authentifiés.

**Interventions demandées :** voir § I (tâches N1 à N5).

**Limite de contrat backend :** `/api/rooms/{roomId}/actuators` ne porte pas le `buildingId` : ambigu si deux bâtiments partagent un identifiant de salle (pas le cas des données actuelles, `building-1` seul).

---

## F. Intégration avec Inès

**Travail examiné (lecture seule) :** branche **`origin/fix/deploy-app-restauration`** (commits `403e8e3d`, `cddf9282` du 2026-12-05), **non fusionnée dans `main`**.

| Élément | Constat |
|---|---|
| Comptes Edge | `pi-etage-1/2/3` (RBAC HiveMQ), client IDs `sbe-edge-etage-1/2/3` |
| Périmètre RBAC | chaque Edge ne peut publier que sur `smartbuilding/+/room-101` (resp. 201, 301) |
| Journal d'exécution (`logs/multi-edge/*.log`) | connexion TLS à `mqtt.sbe-team.me:8883`, ≈ 4 070 cycles de 2 s par Edge (≈ 2 h 15), salles 101/201/301 de `building-1`, types GAS, SMOKE, TEMPERATURE… |
| Fin d'exécution | les trois Edge se sont arrêtés **au même moment** sur `Message publish failed: The client is not currently connected` (perte de connexion broker ou réseau, sans reconnexion côté simulateur) |
| Broker aujourd'hui | négociation TLS 1.3 réussie sur 8883 ; certificat de la CA privée du projet, SAN incluant `mqtt.sbe-team.me` ; aucun message publié par Rihem |
| Simulateur | anomalie : dans `parse_args()`, `return args` est désormais indenté dans `if args.password is None:` → avec `--password` explicite, la fonction renvoie `None` (plantage) |

**Identité Edge :** le contrat MQTT (`ReadingMessage`) et l'entité `SensorReading` ne contiennent **aucun** identifiant d'Edge. Le RBAC garantit « pi-etage-1 → room-101 », **pas** l'inverse (d'autres comptes, p. ex. `sbe-device` ou le service ML, peuvent publier dans `room-101`). Les interfaces distinguent donc les sources par **bâtiment / étage / salle / capteur**, sans afficher d'identité Edge non prouvée. Contrat nécessaire : champ `edgeId` (ou `source`) dans le JSON MQTT, persisté dans `SensorReading` → diffusé automatiquement par `EventBroadcaster`. L'affichage côté interface est trivial dès que le champ existe.

**Flux temps réel :** chaîne MQTT TLS → backend → MongoDB → WebSocket → PWA **NON TESTÉE de bout en bout** : Edge arrêtés, lecture des mesures (`/api/readings`) et WebSocket authentifié impossibles sans compte. Preuves partielles : publication MQTT réelle (journaux d'Inès), broker joignable, WSS opérationnel et protégé, logique d'affichage multi-Edge testée sur fixtures.

---

## G. Audit SSL

| Contrôle | www.sbe-team.me | admin.sbe-team.me | Preuve |
|---|---|---|---|
| Qualys SSL Labs | **A+** (sans avertissement) | **A+** | `docs/ssl-labs-2026-12-05/*.json` (19:29 et 19:30 UTC) |
| TLS 1.3 / 1.2 | acceptés (AES-256-GCM, ECDHE-ECDSA) | idem | Qualys + `production-check` |
| TLS 1.1 / 1.0 | refusés (alerte `protocol_version`) | idem | `production-check` (client autorisé à les tenter) |
| Certificat | Let's Encrypt YE1, `CN=sbe-team.me`, SAN : `admin`, `api`, `iam`, apex, `www` ; expire le 2027-02-27 (83 j) | identique | `production-check`, Qualys |
| Chaîne | de confiance, 0 problème (YE1 → Root YE → ISRG Root X2 → X1) | idem | Qualys |
| HSTS | `max-age=63072000; includeSubDomains; preload` | idem (+ api, iam, apex) | `production-check` |
| HTTP → HTTPS | 302 (301 recommandé) | 302 | `production-check` |
| Liste HSTS Preload | **non inscrit** (`status: unknown`) ; **éligible** (0 erreur, 0 avertissement) ; Chrome/Edge/Firefox : absent | — | hstspreload.org API, Qualys |

Les trois niveaux sont distincts : 1) HSTS présent : **oui** ; 2) directive `preload` : **oui** ; 3) inscription effective : **non**. Aucune soumission n'a été faite : elle engage tous les sous-domaines de `sbe-team.me` en HTTPS de façon durable et exige une **validation humaine** (Nesrine + équipe).

---

## H. Tableau des tests

Commandes lancées depuis `frontends/` sauf mention. Preuves dans `docs/evidence-2026-12-05/`.

### H.1 Locaux

| # | Test | Commande | Résultat | Statut | Ce que cela démontre |
|---|---|---|---|---|---|
| 1 | Installation reproductible FO | `cd frontoffice && npm ci` | 515 paquets | PASS | lockfile cohérent |
| 2 | Installation reproductible BO | `cd backoffice && npm ci` | 516 paquets | PASS | lockfile régénéré sans dérive |
| 3 | Vérification de types FO / BO | `npx tsc -p tsconfig.app.json --noEmit` | code 0 / code 0 | PASS | aucune erreur TypeScript |
| 4 | Build production FO | `npm run build -- --configuration production` | 306,80 kB initial, 0 erreur, 0 avertissement | PASS | compilation AOT Angular |
| 5 | Build production BO | idem | 282,37 kB, 0 erreur, 0 avertissement | PASS | idem, sans SSR |
| 6 | Contrôle des builds | `node tools/verify-build.mjs ../docs/evidence-2026-12-05` | **66 PASS, 0 FAIL** | PASS | JSON valides, `fileReplacements`, build statique, fichiers dist, manifeste installable, SW, 5 URL de production, client_id et callback propres à chaque PWA, aucun `/api` relatif, aucun `ws://`/`http://`, aucune URL de dev, **aucun secret** (PEM, JWT, AWS, client_secret, mot de passe, VAPID, MQTT) |
| 7 | Tests FO | `npm run test:realtime` | **50/50** | PASS | voir H.2 |
| 8 | Tests BO | `npm run test:realtime` | **53/53** | PASS | H.2 + polling |
| 9 | Suppression SSR (copie isolée) | `npm install`, `npm ci`, build, tests | OK | PASS | le build statique ne dépend pas des éléments retirés |
| 10 | Undertow local avant/après | WildFly 42.0.0 copié, `jboss-cli`, `undertow-probe.mjs` | tableau § D | PASS | comportement actuel reproduit, correctif prouvé |

### H.2 Détail des tests automatisés (tous PASS)

| Domaine | Cas couverts |
|---|---|
| URL WebSocket | wss de production conservée ; relatif → ws/wss ; jamais `ws://` depuis HTTPS ; `https://` → `wss://` ; jeton encodé |
| Messages | `reading`/`incident`/`actuator` valides ; **11 messages mal formés** ignorés sans exception |
| Multi-Edge (fixtures déclarées) | même `sensorId` dans 2 bâtiments ; 2 bâtiments × 2 étages ; **3 Edge parallèles** (`pi-etage-1/2/3`, 900 événements quasi simultanés, ordre mélangé, 18 capteurs, aucun doublon ni mélange, < 1 s) ; mesure ancienne après récente ; REST tardif après WebSocket ; secondes/millisecondes |
| Incidents | copie REST ancienne ne remplace pas la version WebSocket ; événement dupliqué sans doublon |
| Fraîcheur | seuil 60 s ; état par famille de capteurs |
| Reconnexion (socket simulée) | connexion, message mal formé sans fermeture ; pas de double connexion ; perte → 1 s, 2 s, 4 s, remise à zéro ; plafond 30 s ; **jeton renouvelé utilisé** ; sans jeton aucune tentative ; déconnexion volontaire sans reconnexion ; refus 1003 → nouvelle tentative ; fabrique en erreur |
| Erreur REST (BO) | 500 et erreur réseau ignorées, polling poursuivi ; **reproduction du bug d'origine** (flux terminé) ; requête lente annulée sans accumulation |
| PKCE | **vecteur officiel RFC 7636 annexe B** ; verifier conforme, state/nonce aléatoires |
| Transaction | absente, illisible, incomplète, state différent/absent, expirée (> 5 min), datée du futur : refusées |
| Réponse token | id_token exigé à la connexion seulement ; incomplète/invalide refusée ; délai de renouvellement |
| JWT RS256 (clé RSA générée pour le test) | valide accepté ; aud en tableau ; charge modifiée refusée ; autre clé même kid refusée ; iss/aud/exp/nbf invalides refusés ; `alg: none`, HS256, kid absent refusés ; kid inconnu / clé `enc` refusés |
| Rôles | OCCUPANT exigé (FO) ; **occupant refusé par le BO** ; sujets différents refusés ; identité incomplète refusée |
| Journalisation | analyse statique de tous les `console.*` : aucun jeton, code, verifier, claims ou URL de callback |

### H.3 En ligne (lecture seule, sans compte) — `node tools/check-production.mjs ../docs/evidence-2026-12-05`

Résultat global : **34 PASS, 13 WARN, 3 FAIL, 1 INFO** (19:53 UTC).

| Contrôle | Résultat | Statut |
|---|---|---|
| `/` des deux PWA | 200, application servie | PASS |
| 9 routes internes | application servie, statut 404 | WARN (Undertow, § D) |
| Manifeste FO | JSON valide, type `application/octet-stream` | WARN |
| Manifeste BO | 404 (build corrigé non déployé) | FAIL attendu |
| URL API dans les PWA en ligne (2) | chemins relatifs `/api` (build du 2026-12-04) | FAIL attendu (non déployé) |
| `ngsw.json`, `ngsw-worker.js` (×2) | 200 | PASS |
| API `/td`, `/buildings` sans jeton, route inexistante | 200, 401, 404 sans HTML | PASS |
| IAM découverte | conforme | PASS |
| CORS (6 cas) | origine exacte | PASS |
| WSS sans jeton / jeton invalide | 101 puis 1003, 0 message | PASS |
| HSTS (5 hôtes), TLS (8 cas), certificats (2) | conformes | PASS |
| Redirection HTTP (3) | 302 | WARN |
| HSTS Preload | non inscrit, éligible | INFO |
| MQTT 8883 | TLS 1.3, aucun message envoyé | PASS |

### H.4 Non testés

| Test | Raison | Pour l'exécuter |
|---|---|---|
| Connexion réelle FO/BO, callback, refus de rôle réel, renouvellement, `/revoke` réel | aucun compte de test fourni ; PWA corrigées non déployées | § I, étape manuelle R3 |
| Réception d'événements WebSocket authentifiés et mise à jour des écrans | idem + Edge arrêtés | idem, avec `demo/multi-edge.ps1` lancé par Inès |
| Chaîne MQTT → backend → MongoDB → WebSocket → PWA | idem ; accès MongoDB hors périmètre | idem |
| Installation PWA mobile | aucun appareil | démonstration |
| Version WildFly réelle, arrêt de Nginx | aucun accès serveur | Nesrine / Inès |

---

## I. Tâches restantes

| Id | Priorité | Responsable | Fichier / composant | Action | Dépendance |
|---|---|---|---|---|---|
| R1 | **Bloquante** | Rihem | dépôt | Autoriser le commit des fichiers listés au § K avec la **séquence vérifiée du § K** (un `git add frontends/<dossier>` seul omet tous les nouveaux fichiers), puis le push | — |
| R2 | **Bloquante** | Rihem / Inès | pipeline `deploy.yml` | Laisser la CI construire et déployer ; relancer `node frontends/tools/check-production.mjs docs/evidence-<date>` : les 3 FAIL doivent passer | R1, N2 |
| R3 | Haute | Rihem | démonstration | Avec un compte OCCUPANT et un compte ADMIN de test : scénario § J.2 | R2 |
| R4 | Moyenne | Rihem | `frontends/backoffice/src/app/dashboard/dashboard.html` ligne 81 | Retirer le texte parasite `haw bech` (modification antérieure non commitée, **visible dans la barre latérale** ; non supprimée par respect de la règle) | — |
| N1 | Haute | Nesrine | `deploy/wildfly-config/default-host.cli`, `add-host.cli` | **Fait dans le dépôt (non appliqué au serveur)** : `default-host.cli`, `add-host.cli` corrigés et `migrate-spa-fallback.cli` validés sur WildFly 42.0.1 (54/54) ; reste à exécuter la migration sur le serveur — voir `docs/UNDERTOW_WILDFLY_42_0_1_FINAL.md` § 10 | — |
| N2 | **Bloquante** | Nesrine + Inès | `deploy/wildfly-config/default-host-prod.properties`, `admin-host-prod.properties` | `admin-host-prod.properties` **corrigé** (`/var/opt/wildfly/www/admin`) ; `default-host-prod.properties` **corrigé** avec autorisation (`/var/opt/wildfly/www/root`) ; reste à vérifier la racine réellement servie sur le serveur (`docs/UNDERTOW_WILDFLY_42_0_1_FINAL.md` § 10) | fusion de la branche d’Inès |
| N3 | Moyenne | Nesrine | serveur | Confirmer WildFly 42.0.1.Final installé et Nginx désactivé | — |
| N4 | Basse | Nesrine | `default-host.cli` (règle `http-to-https`) | 301 au lieu de 302 | — |
| N5 | Décision | Nesrine + équipe | hstspreload.org | Décider la soumission HSTS Preload (validation humaine) | — |
| I1 | **Bloquante** | Inès | branche `fix/deploy-app-restauration` | Fusionner dans `main` (résoudre le conflit des `*-prod.properties` en gardant `www/…`) | N2 |
| I2 | Haute | Inès | `iot/simulator/simulator.py`, `parse_args()` | Désindenter `return args` (plantage avec `--password`) ; ajouter une reconnexion (arrêt simultané des 3 Edge) | — |
| I3 | Haute | Inès | démonstration | Relancer `demo/multi-edge.ps1` pendant la démonstration | — |
| I4 | Moyenne | Inès + Nesrine | `ReadingMessage`, `SensorReading` | Ajouter `edgeId` au contrat si l'identité Edge doit apparaître | — |

---

## J. Verdict final

### **PRÊT SOUS RÉSERVE DE VALIDATIONS EXTERNES.**

**Pourquoi pas « PRÊT » :** la version en ligne est le build du 2026-12-04 ; elle ne peut joindre ni l'API ni le WebSocket (prouvé : `check-production` FAIL ×2, `www.sbe-team.me/api/*` → `index.html`). Aucune démonstration temps réel n'est possible tant que R1/R2 ne sont pas faits. Le flux Edge → interfaces n'a pas été observé (aucun compte, Edge arrêtés).

**Pourquoi pas « NON PRÊT » :** tout ce qui relève de Rihem est terminé et prouvé : 2 builds statiques sans erreur, 66/66 contrôles de build, 103/103 tests, URL de production vérifiées en ligne contre les vrais endpoints (API 401, WSS 101/1003, CORS exact, IAM conforme), correctif Undertow prouvé sur WildFly, SSL A+. Les réserves restantes sont externes et précisément listées : autorisation de commit/déploiement (Rihem), chemins et fallback Undertow (Nesrine), fusion et relance des Edge (Inès), comptes de test.

### J.1 Conditions pour passer à « PRÊT »
R1, R2, I1/N2 faits ; `check-production` sans FAIL ; scénario J.2 réussi.

### J.2 Scénario de démonstration (après déploiement)
1. `https://www.sbe-team.me/dashboard` sans session → `/login`.
2. Connexion OCCUPANT → `/callback` → `/dashboard` ; DevTools > Réseau > WS : `wss://api.sbe-team.me/api/ws/events` en 101.
3. Inès lance les 3 Edge : trois salles (Floor 1/2/3) s'actualisent sans rechargement ; `Safety status` passe de NO DATA à ONLINE.
4. Arrêter un Edge : après 60 s, sa carte affiche « No recent data » ; les autres restent à jour.
5. Couper le réseau 10 s : reconnexion automatique, données resynchronisées.
6. Même compte sur `https://admin.sbe-team.me` → refus « rôle ADMIN ».
7. Compte ADMIN : plan réel, sélection d'étage, colonne Location ; scénario `gas-leak` d'Inès → incident et notification.
8. Déconnexion → `POST …/oauth2/revoke` 200.

---

## K. Fichiers modifiés par Rihem (non commités)

**Front Office** — modifiés : `angular.json`, `ngsw-config.json`, `package.json`, `public/manifest.webmanifest`, `src/app/app.ts`, `core/auth/auth.service.ts`, `core/services/{alert,building,incident,reading,realtime}.service.ts`, `features/building-map/building-map.{ts,html}`, `features/dashboard/dashboard.{ts,html,scss}`, `features/safety-status/safety-status.{ts,html,scss}` ; nouveaux : `src/environments/environment.prod.ts`, `core/auth/oidc-utils.ts`, `core/realtime/{realtime-utils,reconnecting-socket}.ts`, `core/pwa/app-update.service.ts`, `tests/{realtime-utils,oidc-utils}.test.ts`, `tests/resolve-ts.mjs`.

**Back Office** — modifiés : `angular.json`, `ngsw-config.json`, `package.json`, `package-lock.json`, `src/index.html`, `src/app/app.{ts,html,scss}`, `core/auth/auth.service.ts`, `dashboard/dashboard.{ts,html}`, `models/building.model.ts`, `services/{building,reading,realtime}.service.ts` ; supprimés : `src/server.ts`, `src/main.server.ts`, `src/app/app.config.server.ts`, `src/app/app.routes.server.ts` ; nouveaux : `public/manifest.webmanifest`, `public/icons/*`, `src/environments/environment.prod.ts`, `core/auth/oidc-utils.ts`, `core/realtime/{realtime-utils,reconnecting-socket,polling}.ts`, `core/pwa/app-update.service.ts`, `tests/{realtime-utils,oidc-utils,polling}.test.ts`, `tests/resolve-ts.mjs`.

**Outils et documentation** — `frontends/tools/check-production.mjs`, `frontends/tools/verify-build.mjs`, `docs/RIHEM_FINAL_INTEGRATION_AUDIT.md`, `docs/RIHEM_FRONTEND_WILDFLY_42_0_1_AUDIT.md`, `docs/propositions/undertow-spa-fallback.cli`, `docs/evidence-2026-12-05/*`, `docs/ssl-labs-2026-12-05/*`.

**Non touchés :** fichiers Java, `deploy/`, `.github/`, `infra/`, `iot/`, `.env*`, certificats ; fichiers non suivis préexistants (`*.bak`, `*.backup-*`, `callback.html`, `src/app/auth/callback.ts` vide du Front Office, `auth.service.ts` vide à la racine) à exclure du commit s'ils ne sont pas voulus.

### Préparation du commit (après autorisation) — ATTENTION à la casse

Piège constaté le 2026-12-05 (Windows, `core.ignorecase=true`, dossier disque `Frontends/`, chemin suivi `frontends/`) :
`git add frontends/frontoffice` (pathspec de **dossier**) **n'ajoute aucun nouveau fichier** : seules les modifications de fichiers déjà suivis sont prises. Un commit fait ainsi omettrait `environment.prod.ts` et le build CI de production échouerait. De même, des chemins `frontends/…` mêlés à des chemins `docs/…` dans une même commande sont ignorés sans erreur. Séquence vérifiée en `--dry-run` (78 entrées : 38 modifications/suppressions suivies, 29 nouveaux fichiers frontend, 11 fichiers docs, 0 chemin `Frontends/`) :

```
# 0. Retirer d'abord « haw bech » (tâche R4) : -u indexe tout dashboard.html.
# 1. Modifications et suppressions des fichiers déjà suivis
git add -u -- frontends
# 2. Nouveaux fichiers, un par un, réécrits avec le chemin suivi en minuscules
git ls-files --others --exclude-standard -- Frontends \
  | grep -vE '\.bak|\.backup|callback\.html$|src/app/auth/callback\.ts$' \
  | sed 's#^Frontends/#frontends/#' | xargs -d '\n' git add --
# 3. Documentation (commande séparée)
git add -- docs/RIHEM_FINAL_INTEGRATION_AUDIT.md docs/RIHEM_FRONTEND_WILDFLY_42_0_1_AUDIT.md docs/UNDERTOW_WILDFLY_42_0_1_FINAL.md docs/propositions docs/evidence-2026-12-05 docs/ssl-labs-2026-12-05
# 3b. Configuration Undertow WildFly 42.0.1.Final (commande séparée)
git add -- deploy/wildfly-config/default-host.cli deploy/wildfly-config/add-host.cli deploy/wildfly-config/admin-host-prod.properties deploy/wildfly-config/default-host-prod.properties deploy/wildfly-config/migrate-spa-fallback.cli
# 4. Contrôles (séquence vérifiée en --dry-run : 92 entrées, 0 chemin Frontends/)
git diff --cached --name-only | grep -c '^Frontends/'        # doit afficher 0
git diff --cached --name-only | grep -c 'environment.prod.ts' # doit afficher 2
```
