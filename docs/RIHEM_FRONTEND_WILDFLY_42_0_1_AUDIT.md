# Audit Frontends Angular PWA — WildFly 42.0.1.Final / Undertow

**Périmètre :** Rihem Ben Souissi — Personne 3 (Front Office, Back Office, intégration API / IAM / WebSocket, Multi-Edge côté interface, audit SSL)
**Date :** 2026-12-05
**Dépôt :** `smart-building-emergency`, branche `main` (HEAD `4fd527ba`), modifications **non commitées**

Légende des résultats : ✅ exécuté et réussi · ❌ exécuté et échoué · ⏳ en attente (autre membre / migration) · 🚫 non exécutable ici

---

## Résumé

| Constat principal | État |
|---|---|
| Les deux PWA en production appelaient `/api` et `/api/ws/events` **en relatif** : sur Undertow, `www` et `admin` ne servent que les fichiers statiques. **Toutes les requêtes API et le WebSocket aboutissaient à `index.html` (404)** — vérifié en ligne. | ✅ Corrigé (`environment.prod.ts` + `fileReplacements`) |
| URL de production réellement fonctionnelles, vérifiées en ligne : `https://api.sbe-team.me/api`, `wss://api.sbe-team.me/api/ws/events`, `https://iam.sbe-team.me/iam/api` ; CORS correct pour `www` et `admin`. | ✅ Vérifié |
| Mesures fusionnées par `sensorId` seul : deux Edge publiant le même `sensorId` (ex. `gas-101` dans deux bâtiments) s'écrasaient. | ✅ Corrigé (clé bâtiment + salle + capteur), testé |
| Back Office : bâtiment **codé en dur** (salles fictives `hallway-1`, `stairs-1`…) ; plan SVG figé sur `room-101..103` quel que soit l'étage ; actionneurs visant des salles fictives. | ✅ Corrigé (données réelles `/api/buildings/{id}/rooms`) |
| Back Office : chaque mesure WebSocket déclenchait un `GET /api/incidents` ; les mesures n'étaient mises à jour que par polling ; une seule erreur API arrêtait le polling définitivement. | ✅ Corrigé |
| Back Office sans `manifest.webmanifest` (404 en ligne) ; aucune gestion des mises à jour du Service Worker dans les deux PWA. | ✅ Corrigé |
| Déconnexion sans révocation du refresh token. | ✅ Corrigé (RFC 7009, best effort) |
| Qualys SSL Labs **A+** sur `www` et `admin` ; TLS 1.3 / 1.2 seuls, TLS 1.0/1.1 refusés, chaîne Let's Encrypt valide, HSTS `max-age=63072000; includeSubDomains; preload`. | ✅ Vérifié (voir § F) |
| Domaine **non inscrit** dans la liste HSTS Preload (éligible, jamais soumis). | ⏳ Nesrine |
| Les nouveaux fichiers doivent être ajoutés à Git en **minuscules** (`frontends/…`), sinon la CI Linux ne les voit pas. | ⚠️ Action avant commit (§ G) |

---

## A. État initial

### A.1 Structure

- Dossier sur disque : `Frontends/` ; chemin suivi par Git : `frontends/` (185 fichiers). `core.ignorecase=true`. Aucun renommage effectué.
- `frontends/frontoffice` — projet Angular `client-pwa` (occupants, `www.sbe-team.me`).
- `frontends/backoffice` — projet Angular `admin-pwa` (administrateurs, `admin.sbe-team.me`).
- Bruit suivi par Git, non modifié : `frontoffice/dist-push-test_retry_20261115_124810/` (ancien build commité), `frontoffice/Frontends/Front Office/…` (copie isolée), `backoffice/src/environments/environment.ts.backup-before-https`, `auth.service.ts` vide à la racine du dépôt, nombreux `*.bak` / `*.backup-*` non suivis.

### A.2 Versions (relevées par `npx ng version`)

| | Front Office | Back Office |
|---|---|---|
| Angular | 21.2.25 | 21.2.25 |
| Angular CLI / `@angular/build` | 21.2.29 | 21.2.29 |
| TypeScript | 5.9.3 | 5.9.3 |
| `@angular/service-worker` | 21.2.25 | 21.2.25 |
| Node.js / npm (poste) | 22.19.0 / 11.x | idem |
| Node.js (CI `deploy.yml`) | 22 | 22 |
| Builder | `@angular/build:application` | idem, `outputMode: "static"` |
| Sortie | `dist/client-pwa/browser` | `dist/admin-pwa/browser` |

Aucune mise à jour de dépendance n'a été faite ni n'est nécessaire.

### A.3 Configuration initiale

- Un seul `environment.ts` par application (`production: false`, `apiUrl: '/api'`, `wsUrl: '/api/ws/events'`), **aucun `fileReplacements`** : le build de production embarquait les chemins relatifs prévus pour le proxy de développement.
- `baseHref` : `/` (via `<base href="/">`), pas de `deployUrl` — correct pour un hôte virtuel par application.
- Service Worker activé en production dans les deux applications (`provideServiceWorker`, `enabled: !isDevMode()`), aucun `dataGroups` (aucune réponse API mise en cache : correct).
- Back Office : fichiers SSR résiduels (`server.ts`, `main.server.ts`, script `serve:ssr:admin-pwa`, dépendance `express`) ; non utilisés par le build (`outputMode: static`, pas d'option `server`) ni par le déploiement.
- Aucun test unitaire : pas de cible `test` dans `angular.json`, aucun `*.spec.ts`.

---

## B. Modifications effectuées

Toutes dans `frontends/` (mon périmètre). Aucun fichier de Nesrine ou d'Inès modifié.

### B.1 URL de production (bloquant)

| Fichier | Problème | Correction |
|---|---|---|
| `frontoffice/src/environments/environment.prod.ts` (nouveau) | Le build de production utilisait `/api` relatif : `https://www.sbe-team.me/api/*` renvoie `index.html` en 404 (vérifié). | `apiUrl: https://api.sbe-team.me/api`, `iamUrl: https://iam.sbe-team.me/iam/api`, `wsUrl: wss://api.sbe-team.me/api/ws/events`, `production: true`. OIDC inchangé. |
| `backoffice/src/environments/environment.prod.ts` (nouveau) | Idem pour `admin.sbe-team.me`. | Mêmes URL, client `sbe-admin`, redirect `https://admin.sbe-team.me/callback`. |
| `frontoffice/angular.json`, `backoffice/angular.json` | Pas de remplacement d'environnement. | `fileReplacements` dans la configuration `production` uniquement. `environment.ts` (développement + proxy) inchangé. |

Justification : ces hôtes sont ceux que `deploy-app.sh` contrôle après chaque déploiement (`https://api.${d}/api/td`, `https://iam.${d}/iam/...`), ceux qui répondent réellement, et les seuls où le CORS est configuré pour `www`/`admin`. Ils évitent aussi le fallback SPA de `www`/`admin` : une route API inexistante renvoie un vrai 404 de l'API (vérifié : `https://api.sbe-team.me/api/route-inexistante` → 404 vide), jamais `index.html`.

### B.2 WebSocket / temps réel

| Fichier | Problème | Correction |
|---|---|---|
| `*/src/app/core/realtime/realtime-utils.ts` (nouveau, identique dans les deux applications) | Logique dispersée et non testable. | Fonctions pures : `resolveWebSocketUrl` (URL absolue ou relative ; jamais `ws://` depuis une page HTTPS), `withAccessToken`, `parseRealtimeMessage` (validation du format `EventBroadcaster.java`), `readingKey`, `latestByKey`, `mergeReadings`, `isStale`. |
| `frontoffice/.../core/services/realtime.service.ts` | URL forcée sur `window.location.host` (impossible de viser `api.sbe-team.me`) ; `JSON.parse` dans le désérialiseur : un message mal formé **coupait la connexion** ; journaux mal encodés (`connectÃƒÆ’Ã‚Â©`) ; l'objet d'erreur journalisé contient l'URL avec le JWT. | URL via `resolveWebSocketUrl`, message invalide ignoré sans couper le flux, messages corrigés, plus aucun objet portant le token dans la console. Reconnexion exponentielle (1 s → 30 s) conservée. |
| `backoffice/.../services/realtime.service.ts` | URL relative passée à `new WebSocket()` ; erreur journalisée avec l'URL (JWT) ; `events$: Observable<any>`. | Même résolution d'URL, événements validés et typés (`ParsedRealtimeMessage`), indicateur `connected$`, journaux sans token. API publique `events$` conservée (`ActuatorControlComponent` inchangé). |
| `backoffice/.../dashboard/dashboard.ts` | Chaque événement (y compris chaque mesure) déclenchait `GET /api/incidents` ; mesures mises à jour seulement par polling 5 s. | `readings$` fusionne le polling et les événements `reading` (affichage immédiat, historique de 50 sans doublon) ; seuls les événements `incident` rechargent les incidents. |
| `backoffice/.../services/reading.service.ts` | `catchError` placé autour du flux entier : **la première erreur API arrêtait le polling pour toute la session**. | Erreur gérée par requête (`EMPTY`) ; le polling reprend au tick suivant. |
| `frontoffice/.../services/incident.service.ts`, `alert.service.ts` | `incident.type.replace` plantait si `type` absent. | Valeur par défaut `INCIDENT`. |

### B.3 Multi-Edge

| Fichier | Problème | Correction |
|---|---|---|
| `frontoffice/.../services/reading.service.ts` | Dédoublonnage par `sensorId` seul ; une réponse REST arrivant après un événement WebSocket écrasait une valeur plus récente. | Clé `buildingId|roomId|sensorId`, fusion en gardant la mesure la plus récente. |
| `frontoffice/.../features/dashboard/*` | `track reading.sensorId` (erreur de clé dupliquée possible) ; seule la salle brute était affichée. | `track readingKey(reading)` ; chaque carte affiche **bâtiment · étage · salle** (résolus depuis `/api/buildings/{id}/rooms`), l'âge de la dernière mesure, et un badge « No recent data » au-delà de 2 min **calculé uniquement à partir de l'horodatage reçu**. |
| `frontoffice/.../features/building-map/*` | Bâtiment sélectionné codé en dur (`'building-1'`) : carte vide si l'identifiant réel diffère. | Repli sur le premier bâtiment / étage réellement renvoyé par l'API. |
| `backoffice/.../services/building.service.ts`, `models/building.model.ts` | Bâtiment entièrement fictif ; carte et actionneurs ciblant des salles inexistantes. | `GET /api/buildings` + `GET /api/buildings/{id}/rooms`, salles regroupées par `Room.floor`. Données fictives conservées seulement si `useMock`. |
| `backoffice/.../dashboard/dashboard.html`, `dashboard.ts` | Plan SVG statique (Office 101-103, couloir, escalier, sortie) identique pour tous les étages. | Plan dessiné depuis les coordonnées réelles `Room.x/y/width/height` (repère 100 × 60, comme le Front Office), libellé de sortie réel `Room.exit`, grille de repli si les coordonnées manquent ; premier étage contenant des salles sélectionné ; légende ajustée. Comptage des capteurs par clé composite. |

**Identité Edge :** le backend ne la transmet pas. Une mesure contient `buildingId`, `roomId` (tirés du topic `smartbuilding/{buildingId}/{roomId}/{TYPE}`), `sensorId`, `type`, `value`, `unit`, `timestamp` — aucun champ `edgeId`, aucun `clientId` MQTT propagé. **Aucune identité Edge n'a été inventée côté interface** ; les sources sont distinguées par bâtiment / étage / salle. Voir § G pour la demande backend.

### B.4 PWA

| Fichier | Problème | Correction |
|---|---|---|
| `backoffice/public/manifest.webmanifest` (nouveau), `backoffice/public/icons/*` (copie des icônes SafeBuilding du Front Office), `backoffice/src/index.html`, `backoffice/ngsw-config.json` | Aucun manifeste (404 en ligne) : Back Office non installable. | Manifeste « SafeBuilding Admin », `standalone`, couleurs, 8 icônes ; `<link rel="manifest">`, `theme-color` ; manifeste précaché. **Le `<title>AdminPwa</title>` est conservé** : `deploy-app.sh` vérifie ce texte après déploiement. |
| `frontoffice/public/manifest.webmanifest` | Nom générique `client-pwa`, sans couleurs. | Nom « SafeBuilding », description, `theme_color`/`background_color` alignés sur `index.html`. |
| `*/src/app/core/pwa/app-update.service.ts` (nouveau), `frontoffice/src/app/app.ts`, `backoffice/src/app/app.{ts,html,scss}` | Aucune gestion de `SwUpdate` : nouvelle version appliquée sans prévenir, ou jamais si un onglet reste ouvert. | Détection `VERSION_READY` / `unrecoverable`, vérification toutes les 30 min, bandeau « Recharger / Plus tard ». **Pas de rechargement automatique** : les jetons étant en mémoire, recharger impose une reconnexion — l'utilisateur choisit le moment (pas de perte de session imposée). |

### B.5 OAuth

| Fichier | Problème | Correction |
|---|---|---|
| `frontoffice/.../core/auth/auth.service.ts`, `backoffice/.../core/auth/auth.service.ts` | Déconnexion locale seulement : le refresh token restait valide côté IAM jusqu'à expiration. | Appel best effort au `revocation_endpoint` annoncé par la découverte (`token`, `token_type_hint`, `client_id`, conforme à `OAuth2Resource#revokeToken`), après effacement de la session locale ; aucun token journalisé. |

Aucune autre modification OAuth : PKCE S256, `state`, `nonce`, vérification RS256 des JWT via JWKS, contrôle `iss`/`aud`/`exp`/`nbf`, contrôle du rôle (`OCCUPANT` / `ADMIN` dans l'access token) et rotation des refresh tokens étaient déjà corrects.

### B.6 Tests et scripts

| Fichier | Contenu |
|---|---|
| `*/tests/realtime-utils.test.ts` (nouveau) | 16 tests (Node `node:test`, sans dépendance ajoutée). Fixtures **explicitement marquées comme données de test**. |
| `*/package.json` | Script `test:realtime` (`node --test tests/realtime-utils.test.ts`, Node ≥ 22.18). Aucune dépendance ajoutée ou modifiée. |

### B.7 Non modifié volontairement

- `backoffice/src/app/dashboard/dashboard.html` contient une modification **non commitée antérieure à cet audit** : le texte parasite `haw bech` après `</nav>` (affiché dans la barre latérale). Elle n'a pas été supprimée (règle : ne pas effacer de modification existante) — **à retirer par Rihem**.
- Stockage des jetons : en mémoire (signals), PKCE seulement en `sessionStorage`, rien en `localStorage`. Choix sûr face au XSS ; conséquence : une actualisation de page renvoie vers la connexion. Non modifié (cf. § C.4).

---

## C. Tests effectués

### C.1 Builds (✅)

| Commande | Résultat |
|---|---|
| `cd frontends/frontoffice && npm run build` (avant modifications) | ✅ succès, 0 erreur, 0 avertissement — référence |
| `cd frontends/backoffice && npm run build` (avant modifications) | ✅ succès, 0 erreur, 0 avertissement — référence |
| `npm run build` Front Office (après) | ✅ succès, 0 erreur, 0 avertissement ; initial 309,86 kB (87,42 kB transférés) ; 33 fichiers |
| `npm run build` Back Office (après) | ✅ succès, 0 erreur, 0 avertissement ; initial 281,82 kB (78,27 kB transférés) ; 23 fichiers |
| Contrôle des bundles de production | ✅ `https://api.sbe-team.me/api` et `wss://api.sbe-team.me/api/ws/events` présents ; **aucun `/api` relatif restant** ; redirect URI `https://www.sbe-team.me/callback` / `https://admin.sbe-team.me/callback` ; `index.html`, `ngsw-worker.js`, `ngsw.json`, `safety-worker.js`, `manifest.webmanifest` (JSON valide, 8 icônes), `icons/` présents ; manifeste référencé dans `ngsw.json` |
| `ng build --configuration development` (Front Office) | ✅ le build de développement garde `wsUrl: "/api/ws/events"` (proxy intact) |

### C.2 Tests unitaires (✅)

`npm run test:realtime` dans chaque application → **16/16 réussis** (Front Office et Back Office).

Couverts : URL WSS de production conservée ; chemins relatifs résolus en `ws`/`wss` ; jamais de `ws://` depuis HTTPS ; encodage du token ; messages `reading`/`incident`/`actuator` valides ; **11 messages mal formés ignorés sans exception** ; même `sensorId` dans deux bâtiments non fusionné ; mesure en retard n'écrasant pas une plus récente ; REST tardif n'écrasant pas le WebSocket ; horodatages s/ms ; donnée ancienne ; **simulation 3 Edge (`pi-etage-1/2/3`) × 2 salles × 3 capteurs, 900 événements quasi simultanés en ordre mélangé : 18 capteurs, aucun doublon, aucune valeur mélangée entre étages, traitement < 1 s**.

Une première exécution a échoué (1/16) à cause d'une fixture d'horodatage irréaliste (`1e12`, frontière de l'heuristique secondes/millisecondes) : corrigé dans le test, pas dans le code.

### C.3 Vérifications en ligne (lecture seule, sans compte) (✅)

| Commande | Résultat |
|---|---|
| `curl -sSI https://{www,admin,api,iam}.sbe-team.me/` | www/admin 200, en-têtes Undertow (`Cache-Control: private,no-cache`, `X-Content-Type-Options: nosniff`, HSTS), aucun en-tête `Server: nginx` |
| `https://www.sbe-team.me/api/td`, `/api/buildings` | ❌ 404 + `index.html` → **cause du correctif B.1** |
| `https://admin.sbe-team.me/api/buildings` | ❌ 404 + `index.html` |
| `https://api.sbe-team.me/api/td` | ✅ 200 `application/td+json` |
| `https://api.sbe-team.me/api/buildings` sans token | ✅ 401 JSON (test négatif « token absent » REST) |
| `https://api.sbe-team.me/api/route-inexistante` | ✅ 404 vide (pas d'`index.html`) |
| Découverte OIDC `https://iam.sbe-team.me/iam/api/oauth2/.well-known/openid-configuration` | ✅ 200 ; `issuer` identique à la configuration Angular ; `S256`, `RS256`, `revocation_endpoint` annoncés |
| Pré-requêtes CORS `OPTIONS` vers `api` et `iam` depuis `www` et `admin` | ✅ 204, `Access-Control-Allow-Origin` = origine exacte, en-tête unique, `Authorization` autorisé |
| Handshake WebSocket `wss://api.sbe-team.me/api/ws/events` | ✅ `101 Switching Protocols` |
| Handshake WebSocket `wss://www.sbe-team.me/api/ws/events` | ❌ 404 (confirme B.1) |
| WebSocket **sans token** (client Node 22) | ✅ fermé par le serveur : code 1003 « Jeton JWT invalide ou manquant », 0 message reçu |
| WebSocket **token invalide** | ✅ même fermeture 1003, 0 message |
| `https://www.sbe-team.me/dashboard`, `/callback` (rechargement d'une route interne) | ⚠️ `index.html` servi (l'application démarre) **mais avec le code HTTP 404** — voir D.3 |
| `https://admin.sbe-team.me/manifest.webmanifest` | ❌ 404 avant correctif (version en ligne = build du 2026-12-04) |
| `ngsw.json` en ligne | build du 2026-12-04 ; `main-VKJBR5R5.js` en ligne = même empreinte que le build de référence du code actuel |

### C.4 Tests fonctionnels navigateur — non exécutés (🚫 / ⏳)

Non exécutés, **aucun résultat n'est revendiqué** :

- Connexion réelle, callback OAuth, contrôle des rôles OCCUPANT/ADMIN, occupant tentant d'ouvrir le Back Office, token expiré, réception d'événements authentifiés, mise à jour automatique des écrans, déconnexion + révocation : nécessitent des **comptes de test** et le **déploiement des builds corrigés** (les versions en ligne ne peuvent pas joindre l'API, cf. B.1). Aucun compte n'a été créé.
- Raisons de conception à garder en tête pendant ces tests :
  - après actualisation d'une page interne, l'utilisateur est renvoyé vers `/login` (jetons en mémoire) puis reconnecté via l'IAM ;
  - le serveur ne valide le JWT qu'à l'ouverture du WebSocket ; après une fermeture (1003, coupure réseau), le client se reconnecte avec le jeton courant (backoff 1-3 s → 30 s).

Scénario prêt à exécuter après déploiement (Front Office puis Back Office) : 1) ouvrir `https://www.sbe-team.me/dashboard` sans session → redirection `/login` ; 2) connexion compte OCCUPANT → `/callback` → `/dashboard` ; 3) DevTools > Network > WS : `wss://api.sbe-team.me/api/ws/events?token=…` en 101, trames `{"kind":"reading",…}` ; 4) publier une mesure depuis un Edge → la carte correspondante change sans rechargement, âge « Updated just now » ; 5) couper le Wi-Fi 10 s → reconnexion automatique ; 6) se déconnecter → requête `POST …/oauth2/revoke` 200 ; 7) même compte sur `https://admin.sbe-team.me` → refus « rôle ADMIN » ; 8) compte ADMIN → plan d'étage avec les salles réelles, sélection d'étage 1/2/3.

---

## D. Compatibilité WildFly 42.0.1.Final / Undertow

### D.1 Version

- `deploy/server/install-wildfly.sh` : `WILDFLY_VERSION=42.0.1.Final` par défaut (commit `8b974c5b`). Configuration Undertow : `deploy/wildfly-config/*.cli` (commits `329e8fed`, `4fd527ba`).
- **Version réellement installée non vérifiable depuis l'extérieur** (aucun en-tête `Server`, console d'administration non exposée). À confirmer par Nesrine/Inès (`/opt/wildfly/bin/standalone.sh --version`).
- Indices forts qu'Undertow est en frontal : en-têtes exactement conformes aux filtres de `default-host.cli`/`add-host.cli`, page d'erreur SPA, redirection HTTP→HTTPS 302 de la règle `http-to-https`, aucun en-tête Nginx. Ce n'est pas une preuve que Nginx est désinstallé (`bootstrap.sh` le désactive) : à confirmer côté serveur.

### D.2 Chemins des fichiers statiques — incohérence à corriger

| Source | Front Office | Back Office |
|---|---|---|
| `deploy/server/deploy-app.sh` (`front_dest`) et `bootstrap.sh` | `/var/opt/wildfly/www/root` | `/var/opt/wildfly/www/admin` |
| `deploy/wildfly-config/default-host-prod.properties` / `admin-host-prod.properties` | `/var/opt/wildfly/frontoffice` | `/var/opt/wildfly/backoffice` |

Le commentaire de `bootstrap.sh` affirme que les `*-prod.properties` utilisent `www/root` et `www/admin` : c'est faux dans le dépôt. Le serveur en ligne sert bien le build du 2026-12-04, donc sa configuration réelle diffère du dépôt. **Risque** : une réinstallation à partir du dépôt servirait un dossier que `deploy-app.sh` ne met jamais à jour. Correction attendue (Nesrine/Inès) : aligner les deux `*-prod.properties` sur `/var/opt/wildfly/www/root` et `/var/opt/wildfly/www/admin` (ou l'inverse dans `deploy-app.sh`/`bootstrap.sh`).

Les PWA sont compatibles avec les deux : `deploy/ci/build-artifacts.sh` copie `dist/<projet>/browser` (un seul dossier `browser` par projet, vérifié), avec `index.html` à la racine et `<base href="/">`.

### D.3 Routage Angular et fallback SPA

- Routes Front Office : `/login`, `/callback` (publiques), `/dashboard`, `/alerts`, `/incidents`, `/building-map`, `/safety-status`, `/ai-assistant`, `/notifications`, `/profile` (protégées par `authGuard` + rôle OCCUPANT), `**` → `/login`.
- Routes Back Office : `/login`, `/callback` (publiques), `/dashboard` (`adminGuard`, rôle ADMIN), `''` → `/dashboard`, `**` → `/login`.
- Aucune route paramétrée. Le callback est public et hors garde dans les deux applications (correct).
- Undertow (`add-host.cli` / `default-host.cli`) : filtre `error-page` 404 → `index.html`. **Constaté en ligne : le contenu est servi mais le statut reste 404.** Les navigateurs affichent la page et Angular démarre, donc la navigation fonctionne ; mais un 404 sur `/callback` ou `/dashboard` est incorrect (outils de supervision, robots, certains proxys/caches) et le premier chargement avant installation du Service Worker est concerné. Après installation, le Service Worker sert lui-même `index.html` pour les navigations.
- **Recommandation à Nesrine** (non appliquée, configuration Undertow) : remplacer le filtre `error-page` par une réécriture des seules routes Angular connues vers `/index.html` (statut 200), ou par un prédicat excluant les fichiers existants, par exemple un filtre `expression-filter` `path-prefix('/dashboard','/callback','/login',…) -> rewrite('/index.html')`. Ce filtre ne concerne que les hôtes `www`/`admin` ; l'API et l'IAM (`api`, `iam`) ne sont pas touchés (vérifié : 404 API sans `index.html`).

### D.4 Configuration des URL

| Valeur | Front Office | Back Office | Vérification |
|---|---|---|---|
| API | `https://api.sbe-team.me/api` | idem | ✅ 401 sans token, CORS OK |
| WebSocket | `wss://api.sbe-team.me/api/ws/events` | idem | ✅ 101, fermeture 1003 sans token |
| IAM / issuer | `https://iam.sbe-team.me/iam/api/oauth2` | idem | ✅ identique à la découverte |
| client_id | `sbe-front` | `sbe-admin` | ✅ autorisés par `OAuth2Resource` |
| redirect_uri | `https://www.sbe-team.me/callback` | `https://admin.sbe-team.me/callback` | ✅ correspondance exacte avec `isAllowedRedirectUri` |

### D.5 Points dépendant d'Undertow (Nesrine)

1. Statut 404 du fallback SPA (D.3).
2. `manifest.webmanifest` servi en `application/octet-stream` : ajouter le type MIME `application/manifest+json` (`/subsystem=undertow/servlet-container=default/mime-mapping=webmanifest:add(value=application/manifest+json)`).
3. `Cache-Control: private,no-cache` sur tous les fichiers, y compris les bundles à empreinte (`main-XXXX.js`) : fonctionnel (revalidation), optimisable par `max-age=31536000, immutable` sur `*.js|*.css` hachés. `index.html`, `ngsw.json`, `ngsw-worker.js` doivent rester `no-cache`.
4. Redirection HTTP→HTTPS en 302 : un 301 est préférable (accepté par hstspreload.org, qui ne signale aucune erreur).

---

## E. WebSocket et Multi-Edge

- **Services** : `frontoffice/src/app/core/services/realtime.service.ts` (RxJS `webSocket`, flux `readings$`, `incidents$`, `actuators$`, `connected$`), `backoffice/src/app/services/realtime.service.ts` (`WebSocket` natif, `events$`, `connected$`). Aucun service dupliqué créé.
- **Connexion** : ouverte par `Shell` (Front Office, toutes les pages protégées) et par `Dashboard` (Back Office) ; fermée à leur destruction et à la déconnexion. Reconnexion exponentielle.
- **URL** : `wss://api.sbe-team.me/api/ws/events?token=<JWT>` (le backend lit le paramètre `token`, `EventsWebSocket.java`).
- **Format** (source : `EventBroadcaster.java`, observé du code) :
  - `{"kind":"reading","data":{id,buildingId,roomId,sensorId,type,timestamp,value,unit}}`
  - `{"kind":"incident","change":…,"data":Incident}`
  - `{"kind":"actuator","data":{buildingId,roomId,actuator,state,timestamp}}`
- **Composants actualisés sans rechargement** : Front Office — tableau de bord (cartes de mesures), incidents, alertes, carte (états des salles via incidents) ; Back Office — compteurs de capteurs, tableau et graphiques des mesures, alertes gaz, incidents + notifications navigateur, carte, états des actionneurs.
- **Identification des sources** : bâtiment / étage / salle / capteur. Pas d'identité Edge disponible (B.3). Note : le service ML publie des mesures de type `RISK` (`iot/mlops/infer.py`), absent de l'union TypeScript `SensorReadingType` ; elles sont affichées telles quelles (type libellé brut).
- **Résultats** : logique validée par tests unitaires avec fixtures (C.2) ; handshake et refus sans token / token invalide validés en ligne (C.3). **Flux réel Edge → MQTT → backend → WebSocket → écran non observé** (⏳ comptes de test + déploiement + Edge actifs).

---

## F. Audit SSL

Mesures faites le 2026-12-05 depuis ce poste (`openssl s_client` 3.2.3, `curl`) et via Qualys SSL Labs (API v3, résultats non publiés).

| Contrôle | www.sbe-team.me | admin.sbe-team.me |
|---|---|---|
| Certificat | `CN=sbe-team.me`, Let's Encrypt `YE1` (ECDSA) | identique (même certificat) |
| SAN | `admin`, `api`, `iam`, `sbe-team.me`, `www` | idem |
| Validité | 2026-11-29 → 2027-02-27 | idem |
| Chaîne | YE1 → ISRG Root YE → ISRG Root X2 → ISRG Root X1 ; `Verify return code: 0 (ok)` | idem |
| TLS 1.3 | ✅ `TLS_AES_256_GCM_SHA384` | ✅ |
| TLS 1.2 | ✅ `ECDHE-ECDSA-AES256-GCM-SHA384` | ✅ |
| TLS 1.0 / 1.1 | ✅ refusés par le serveur (alerte 70 `protocol_version`, client autorisé à les tenter, témoin TLS 1.0 positif) | ✅ refusés |
| HSTS | `max-age=63072000; includeSubDomains; preload` (aussi sur `sbe-team.me`, `api`, `iam`) | idem |
| Redirection HTTP → HTTPS | 302 | 302 |
| Liste HSTS Preload | **non inscrit** (`hstspreload.org` : `status: unknown`) ; **éligible** (`preloadable` : 0 erreur, 0 avertissement) | (couvert par l'apex via `includeSubDomains`) |
| Qualys SSL Labs | **A+** (F.1) | **A+** (F.1) |

Distinction demandée : 1) HSTS activé dans la réponse : **oui** ; 2) directive `preload` présente : **oui** (`max-age` = 2 ans, conforme et supérieur au minimum `31536000`) ; 3) domaine inscrit dans la liste HSTS Preload des navigateurs : **non** — la soumission sur https://hstspreload.org/ relève de Nesrine (décision d'équipe : engagement difficile à annuler, tous les sous-domaines doivent rester en HTTPS).

### F.1 Qualys SSL Labs

Analyses neuves (`startNew=on`, API v3, moteur 2.4.3, critères 2009q, non publiées), terminées le 2026-12-05 à 19:29 UTC (www) et 19:30 UTC (admin). Rapports bruts : `docs/ssl-labs-2026-12-05/*.json`.

| Résultat Qualys | www.sbe-team.me | admin.sbe-team.me |
|---|---|---|
| **Overall Rating** | **A+** (sans avertissement, `isExceptional: true`) | **A+** (sans avertissement, `isExceptional: true`) |
| Note si la confiance est ignorée | A+ | A+ |
| Adresse testée | 13.62.97.65 | 13.62.97.65 |
| Protocoles | TLS 1.2, TLS 1.3 (TLS 1.0/1.1 et SSL : non) | idem |
| Suites TLS 1.3 | AES_256_GCM_SHA384, CHACHA20_POLY1305_SHA256, AES_128_GCM_SHA256 | idem |
| Suites TLS 1.2 | ECDHE-ECDSA AES-256-GCM, AES-128-GCM, CHACHA20-POLY1305 (toutes à confidentialité persistante) | idem |
| Chaîne | 4 certificats envoyés, 0 problème | idem |
| HSTS | présent, `max-age=63072000`, `includeSubDomains`, `preload` | idem |
| Listes de préchargement | Chrome / Edge / Firefox / IE : **absent** | idem |
| HTTP/2 (ALPN) | oui | oui |
| Heartbleed, POODLE, BEAST, RC4 | non vulnérable | non vulnérable |
| OCSP stapling | non (sans effet sur la note ; Let's Encrypt a arrêté OCSP en 2025) | non |

**Conclusion :** l'objectif A+ est atteint sur les deux domaines, constaté dans un rapport Qualys réellement consulté. Le rapport mesure l'hôte qui répond sur 13.62.97.65:443 ; les indices (D.1) montrent qu'il s'agit d'Undertow, mais l'arrêt définitif de Nginx sur l'instance reste à confirmer par Nesrine/Inès pour déclarer l'audit « post-migration » définitif.

---

## G. Points restants

### À faire par Rihem

1. **Avant tout commit**, ajouter les nouveaux fichiers avec le chemin **en minuscules** (vérifié en `--dry-run`) ; avec `Frontends/…`, Git les enregistrerait dans un second dossier que la CI Linux ne construit pas (`build-artifacts.sh` utilise `frontends/…`) et le build de production échouerait (`environment.prod.ts` introuvable) :
   **Correction (audit final) :** la commande initialement proposée ici (`git add frontends/frontoffice frontends/backoffice …`) est **incorrecte** : un pathspec de dossier en minuscules n'ajoute aucun nouveau fichier du dossier disque `Frontends/`. Utiliser la séquence vérifiée de `docs/RIHEM_FINAL_INTEGRATION_AUDIT.md`, § K.
2. Retirer le texte parasite `haw bech` de `frontends/backoffice/src/app/dashboard/dashboard.html` (modification antérieure non commitée).
3. Après déploiement par la CI : dérouler le scénario C.4 avec les comptes de test existants.
4. Optionnel : supprimer les fichiers SSR inutilisés du Back Office (`server.ts`, `main.server.ts`, `app.config.server.ts`, `app.routes.server.ts`, script `serve:ssr:admin-pwa`, dépendances `express`, `@angular/ssr`, `@angular/platform-server`) — non fait pour ne pas modifier les dépendances sans accord ; aucun impact en production.

### À faire par Nesrine

1. Fallback SPA d'Undertow : statut 200 au lieu de 404 pour les routes Angular (D.3).
2. Type MIME `application/manifest+json` (D.5).
3. Aligner les chemins `*-prod.properties` avec `deploy-app.sh` (D.2), en accord avec Inès.
4. Décider et effectuer la soumission HSTS Preload (F).
5. Confirmer la version WildFly installée et l'arrêt de Nginx (D.1).
6. Optionnel : 301 au lieu de 302, `immutable` sur les bundles hachés.

### À faire par Inès

1. Chemins `/var/opt/wildfly/www/{root,admin}` vs `*-prod.properties` (D.2).
2. **Identité Edge** : si l'interface doit afficher l'Edge source (`pi-etage-1/2/3`), le backend doit la transmettre — par exemple un champ `edgeId` dans le JSON MQTT (`ReadingMessage`) persisté dans `SensorReading` et donc diffusé par le WebSocket, ou un niveau de topic supplémentaire. À convenir avec Nesrine ; l'interface l'affichera dès que le champ existera (aujourd'hui : bâtiment / étage / salle).
3. Garantir des `sensorId` stables et des `roomId` cohérents avec `/api/buildings/{id}/rooms` pour chaque Edge (sinon la carte affiche les identifiants bruts).
4. Rien à changer dans `deploy.yml` / `build-artifacts.sh` : compatibles (Node 22, `npm ci`, build de production, un seul `dist/*/browser`).

### En attente de la migration serveur / déploiement

- Déploiement des builds corrigés par le pipeline (les PWA en ligne ne joignent pas l'API).
- Tests fonctionnels authentifiés et temps réel de bout en bout (C.4).
- Validation Multi-Edge avec plusieurs Edge réels publiant en parallèle.

### Non vérifiable dans cet environnement

- Version WildFly installée, état de Nginx sur l'instance, règles du Security Group (aucun accès serveur ; serveur MCP AWS indisponible pendant l'audit).
- Comportement sur iOS/Android (installation PWA).

---

## H. Bilan final

| N° | Critère | Résultat |
|---|---|---|
| 1 | Build Front Office | ✅ réussi (0 erreur / 0 avertissement) |
| 2 | Build Back Office | ✅ réussi (0 erreur / 0 avertissement) |
| 3 | Fichiers dist | ✅ générés et contrôlés (index, bundles, SW, manifeste, icônes) |
| 4 | Pas de serveur Node en production | ✅ aucun `ng serve`/Node dans CI et déploiement ; Undertow sert `dist/*/browser` |
| 5 | Compatibilité WildFly 42.0.1 | ✅ côté PWA ; ⏳ version installée à confirmer, incohérence de chemins (D.2) |
| 6 | Routes Angular | ✅ fonctionnelles au rechargement (contenu servi) ; ⚠️ statut 404 à corriger côté Undertow |
| 7 | Callback OAuth | ✅ configuration conforme à l'IAM, découverte et CORS vérifiés ; ⏳ connexion réelle non testée |
| 8 | API REST | ✅ URL corrigées et vérifiées ; modèles conformes aux entités Java |
| 9 | WebSocket WSS | ✅ handshake 101 et refus sans token / token invalide vérifiés en ligne |
| 10 | Temps réel sans rafraîchissement | ✅ code et tests unitaires ; ⏳ flux réel non observé |
| 11 | Multi-Edge | ✅ sources distinguées par bâtiment/étage/salle, testé sur fixtures ; ⏳ identité Edge absente du backend |
| 12 | PWA | ✅ manifestes valides, SW généré, mises à jour gérées |
| 13 | Tests fonctionnels Front Office | ⏳ nécessitent déploiement + compte de test |
| 14 | Tests fonctionnels Back Office | ⏳ idem |
| 15 | SSL www | ✅ Qualys **A+** (2026-12-05) ; ⏳ arrêt de Nginx à confirmer côté serveur |
| 16 | SSL admin | ✅ Qualys **A+** (2026-12-05) ; ⏳ idem |
| 17 | TLS 1.3 | ✅ activé ; TLS 1.0/1.1 refusés |
| 18 | HSTS | ✅ `max-age=63072000; includeSubDomains; preload` ; ⏳ non inscrit dans la liste Preload |
| 19 | Chaîne de certificats | ✅ valide (Let's Encrypt YE1, SAN couvrant les 5 noms) |

**Blocage principal levé dans le code** : les deux PWA de production ne pouvaient pas joindre l'API ni le WebSocket. Il ne disparaîtra en ligne qu'après le commit (chemins en minuscules) et le déploiement par la CI.
