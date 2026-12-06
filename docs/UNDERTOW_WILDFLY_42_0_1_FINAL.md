# Undertow — fallback SPA, MIME PWA et chemins de déploiement (WildFly 42.0.1.Final)

**Date :** 2026-12-05 · **Responsable :** Rihem (Personne 3), qui reprend la partie Undertow précédemment attribuée à Nesrine
**Dépôt :** `main` @ `4fd527ba` — modifications **non commitées, non poussées**
**Preuves :** `docs/evidence-2026-12-05/` (`undertow-spa-*.md`, `replique-linux-wildfly-42-0-1-undertow-spa.md`)

Statuts : **PASS** (exécuté, réussi) · **FAIL** (exécuté, échoué) · **SKIP** (non applicable, raison donnée) · **NOT TESTED** (non exécutable, raison donnée)

---

## 0. Mise en production — synthèse

### 0.1 Versions WildFly

| | Avant | Après |
|---|---|---|
| Déclarée dans `deploy/server/install-wildfly.sh` | 42.0.1.Final | 42.0.1.Final (inchangé) |
| Déclarée dans `README.md` (badge, tableau) | **42.0.0.Final** | **42.0.1.Final** (corrigé) |
| Exemple d'archive en commentaire de `install-wildfly.sh` | 42.0.0.Final | 42.0.1.Final |
| Bancs de test (Windows, réplique Linux) | — | 42.0.1.Final (Core 34.0.1.Final), archive officielle SHA-1 vérifiée |
| **Installée et exécutée sur le serveur AWS** | **42.0.1.Final** constaté le 2026-12-06 (§ 0.7) : `/opt/wildfly` → `/opt/wildfly-42.0.1.Final`, `product-version` 42.0.1.Final, Core 34.0.1.Final, processus lancé par `wildfly.service` | inchangée (aucune mise à niveau nécessaire) |

Références vérifiées : `git grep` sur tout le dépôt ; `middleware/pom.xml` n'épingle pas de version de serveur (plugin `wildfly-maven-plugin 6.0.1.Final`, Jakarta EE 11.0.0). Le tableau de `README.md` décrit encore WildFly comme « Jakarta EE 10 application server » alors que les POM ciblent Jakarta EE 11 : signalé, non modifié.

### 0.2 Outillage serveur ajouté : `deploy/server/undertow-spa.sh`

| Sous-commande | Effet | Modifie le serveur |
|---|---|---|
| `audit` | version (`version.txt`, `product-version`, Core), état, fichier de configuration, processus Java, unité systemd, ports, hôtes Undertow (alias, locations, filtres), racines servies, filtres SPA/MIME/redirection, déploiements, dossiers des PWA (propriétaire, droits, lisibilité par `wildfly`, date du build), cohérence avec `deploy-app.sh` | non |
| `backup` | `standalone.xml` actif + `:take-snapshot` + sous-système Undertow complet + `version.txt` + unité systemd + fichiers CLI/propriétés + audit, dans `/opt/sbe/backups/undertow-<horodatage>` (root, 0700), **SHA-256 contrôlés** ; ni keystore ni fichier d'environnement | non |
| `verify` | 34 contrôles HTTP/HTTPS locaux (`curl --resolve 127.0.0.1`, certificat vérifié) | non |
| `apply` | refuse si version ≠ 42.0.1.Final, état ≠ running/reload-required, `*-prod.properties` incohérents, dossiers absents ou illisibles par `wildfly`, hôte admin absent ; sinon sauvegarde, plan, **confirmation**, racines → `www/root` / `www/admin`, `migrate-spa-fallback.cli`, `verify` ; **retour arrière automatique** si un contrôle échoue | oui (reload) |
| `rollback <sauvegarde>` | contrôle SHA-256, confirmation, restaure `standalone.xml`, `:reload` (sans redémarrer le processus) | oui (reload) |

Qualité : `bash -n`, **ShellCheck 0 avertissement**, fins de ligne LF (`.gitattributes`).

### 0.3 Répétition complète sur une réplique Linux de production (Docker)

Conteneur Ubuntu 22.04 + Temurin 21 reproduisant le serveur : `/opt/wildfly` → `/opt/wildfly-42.0.1.Final`, utilisateurs `wildfly`/`sbe`, `/var/opt/wildfly/www/{root,admin}` (`sbe:sbe 755`), keystore de **test** au chemin réel `/opt/sbe/secrets/wildfly-https.p12` avec son mot de passe dans `/opt/sbe/wildfly-https.env` (0600), démarrage identique à `ExecStart` de `wildfly.service`. État initial construit avec les **versions `HEAD`** de `default-host.cli`, `add-host.cli`, `add-api.cli` (api, iam) et des `*-prod.properties` (racines `frontoffice`/`backoffice`, filtres `error-page`, redirection sans `%q`), état `reload-required` comme après `add-api.cli`.

| Étape répétée | Résultat |
|---|---|
| `audit` | état initial exact (racines, filtres, `reload-required`) |
| `verify` avant | 7 PASS / 27 FAIL (les 27 problèmes Undertow ; API/IAM/WS sains) |
| `backup` | 13 fichiers, dossier 0700, SHA-256 OK |
| `apply` | **34 PASS / 0 FAIL**, rc 0 ; `reload-required` annoncé dans le plan |
| `rollback` | même PID Java (reload seul), **état identique à l'initial contrôle par contrôle** |
| `apply` avec vérification réellement en échec | **rc 1, retour arrière automatique**, état identique à l'initial |
| `apply` avec mauvaise version / dossier absent / hôte admin absent | refus **avant** toute sauvegarde ou modification |
| `apply` deux fois | idempotent (34/34 les deux fois), configuration persistée dans `standalone.xml` |
| redémarrage complet du processus | 34/34 |
| build sans `manifest.webmanifest` | `SKIP` explicite, pas de faux PASS ni de retour arrière injustifié |

Défauts trouvés par la répétition et corrigés avant toute exécution réelle : lecture des attributs quand WildFly ajoute des `response-headers` (état `reload-required`), arrêt sur `grep` sans résultat (`pipefail`), lecture de l'alias (liste) de l'hôte admin, gestion de l'état `reload-required`, manifeste absent du build déployé. Preuve : `docs/evidence-2026-12-05/replique-linux-wildfly-42-0-1-undertow-spa.md`.

### 0.4 Accès au serveur AWS

| Vérification (2026-12-05) | Résultat |
|---|---|
| Clés SSH présentes sur le poste | `rihem_sbe_ed25519`, `sbe-cle.pem` (contenu non affiché) ; serveur `13.62.97.65` connu de `known_hosts` |
| Port 22 depuis ce poste (IP publique `102.107.224.88`) | **filtré** (délai dépassé, 4 combinaisons clé/utilisateur) ; 80, 443, 8883 ouverts |
| Cause | `deploy/server/add-ssh-key.sh` : « le port 22 reste limité aux IP de l'équipe dans le groupe de sécurité AWS (sbe-web) » |
| Identifiants AWS du poste | expirés (`ExpiredToken`) ; aucune modification du groupe de sécurité tentée |
| Décision de Rihem | accès fourni le 2026-12-06 par l'adresse Tailscale `100.95.230.53` (utilisateur `ubuntu`) ; transfert des fichiers par `scp` dans `/tmp/sbe-undertow` (dépôt du serveur non modifié) |
| Connexion utilisée | clé d'équipe `sbe-cle.pem` (la clé `rihem_sbe_ed25519` est protégée par phrase secrète et l'agent SSH Windows est désactivé) ; vérification stricte de la clé d'hôte ; `sudo` sans mot de passe |

### 0.5 Validation locale

| Contrôle | Résultat |
|---|---|
| WildFly 42.0.1.Final | **PASS** — Windows (archive officielle) et réplique Linux : `product-version` 42.0.1.Final, Core 34.0.1.Final |
| Fallback Front Office | **PASS** — `/login`, `/callback`, `/dashboard`, `/alerts`, `/incidents`, `/building-map` → 200 + index.html |
| Fallback Back Office | **PASS** — `/login`, `/callback`, `/dashboard` → 200 + index.html |
| MIME des manifestes | **PASS** — `application/manifest+json`, en-tête unique, sur les deux hôtes |
| API 404 | **PASS** — `/api/route-inexistante` → vrai 404 sur www, admin et api |
| IAM 404 | **PASS** — `/iam/route-inexistante` → vrai 404 sur www, admin et iam |
| Ressources statiques 404 | **PASS** — `.js`, `.css`, `.png`, `.woff2`, chunk haché absents → 404 sans HTML |
| WebSocket | **PASS** — `wss://…/api/ws/events` → 101 (+ trame du point de terminaison de test au banc Windows) |
| Query string OAuth | **PASS** — `http://…/callback?code=test&state=test` → `https://…/callback?code=test&state=test` (HTTP et HTTPS vérifiés séparément ; aucune réécriture en `/index.html`) |

### 0.6 Validation production

_État au 2026-12-06 09:53 UTC, après audit réel et **avant** toute migration (migration non autorisée à ce stade)._

| Contrôle | Résultat |
|---|---|
| Version réellement exécutée | **PASS** — 42.0.1.Final (Core 34.0.1.Final), PID 600344, `wildfly.service` actif depuis 2026-12-05 19:10 UTC |
| Configuration Undertow appliquée | **FAIL** — configuration d'origine en service (`error-page`, racines `frontoffice`/`backoffice`, redirection `https://%v%U`) ; migration **non appliquée**, en attente d'autorisation |
| Front Office | **FAIL** (avant migration) — routes en 404, `/api` relatif dans le build déployé du 2026-12-04 |
| Back Office | **FAIL** (avant migration) — routes en 404, manifeste absent du build déployé |
| Manifestes PWA | **FAIL** (avant migration) — `application/octet-stream` (www), 404 (admin) |
| API et IAM | **PASS** — `api` : `/td` 200, `/buildings` 401, 404 sans HTML ; `iam` : découverte conforme |
| WebSocket | **PASS** — `wss://api.sbe-team.me/api/ws/events` : 101 puis 1003 sans jeton |
| HTTPS et TLS | **PASS** — TLS 1.2/1.3 seuls, chaîne Let's Encrypt valide, HSTS, Qualys A+ ; **FAIL** sur la conservation de la query string (`/callback?code=…` → `/callback`) |
| OAuth réel | NOT TESTED — aucun compte de test fourni (aucun compte créé) |

### 0.7 Intervention sur le serveur (journal)

#### Audit réel du 2026-12-06 (lecture seule, aucune modification)

Périmètre autorisé : copie du bundle dans `/tmp/sbe-undertow`, contrôle SHA-256, sous-commande `audit`, lectures complémentaires. **Non exécutés** : `apply`, `rollback`, `backup`, toute commande CLI d'écriture, reload/restart, modification de fichier serveur, Nginx, certificat, keystore.

Commandes exécutées (dans l'ordre) :

| # | Commande | Nature |
|---|---|---|
| 1 | `ssh … ubuntu@100.95.230.53 'id; hostname; sudo -n true'` | lecture |
| 2 | `scp -r sbe-undertow ubuntu@100.95.230.53:/tmp/` | écriture autorisée (dossier temporaire, 0700) |
| 3 | `sha256sum -c SHA256SUMS` sur le serveur + comparaison locale | lecture |
| 4 | `sudo bash /tmp/sbe-undertow/deploy/server/undertow-spa.sh audit` | lecture (vérifié au préalable sur la réplique : seul fichier touché = compteur `hsperfdata` de la JVM déjà en cours) |
| 5 | lectures CLI `read-resource` / `read-children-names` (prédicats des filtres, ACME, `strip-*-prefix`), `systemctl cat wildfly`, `systemctl is-active/is-enabled nginx`, `stat`, `grep` des bundles, `ls` | lecture |
| 6 | `node frontends/tools/check-production.mjs`, `check-undertow-spa.mjs` depuis le poste | lecture (HTTPS public) |
| 7 | contrôle final : PID, date de `standalone.xml`, sauvegardes, état | lecture |

Preuves : `docs/evidence-2026-12-06/prod-audit-undertow-spa.txt`, `prod-audit-complement.txt`, `prod-audit-cli-undertow.txt`, `production-check-*.md`, `undertow-spa-production-avant-migration-*.md`.

| Contrôle | Résultat | Preuve |
|---|---|---|
| Accès SSH | **PASS** | `ubuntu@ip-172-31-35-67`, clé d'hôte vérifiée, `sudo -n` oui |
| Intégrité du bundle copié | **PASS** | 6/6 SHA-256 identiques serveur / poste / dépôt |
| WildFly installé | **PASS** | `/opt/wildfly` → `/opt/wildfly-42.0.1.Final`, `version.txt` 42.0.1.Final |
| WildFly exécuté | **PASS** | `product-version` 42.0.1.Final, Core 34.0.1.Final, PID 600344 (`wildfly`), `-Djboss.home.dir=/opt/wildfly` |
| Service systemd | **PASS** | `active running`, `ExecStart=/opt/wildfly/bin/standalone.sh -b 0.0.0.0 -bmanagement 127.0.0.1`, `User=wildfly`, `CAP_NET_BIND_SERVICE`, `EnvironmentFile` mqtt/app/https |
| Unité systemd synchronisée | **WARN** | « wildfly.service changed on disk, the version systemd has loaded is outdated » : fichier modifié sans `daemon-reload` ; non touché |
| État `reload-required` | **PASS** | `server-state` = `running` : aucune modification en attente |
| Ports | **PASS** | Java : 80, 443 (0.0.0.0), 9990 (127.0.0.1) ; 22 ; 8883 et 27017 via Docker |
| Nginx retiré du frontal | **PASS** | installé mais `inactive`, `disabled` |
| Racine servie Front Office | **FAIL** | `welcome-content` → `/var/opt/wildfly/frontoffice` (build 2026-12-04 11:44) ; attendu `www/root` |
| Racine servie Back Office | **FAIL** | `admin-content` → `/var/opt/wildfly/backoffice` (build 2026-12-04 11:44) ; attendu `www/admin` |
| `/var/opt/wildfly/www/root` | **PASS** | existe, `sbe:sbe 755`, lisible par `wildfly`, build 2026-12-04 19:46 (dernier déploiement CI `20261204T194647Z-4fd527b`) |
| `/var/opt/wildfly/www/admin` | **PASS** | existe, `sbe:sbe 755`, lisible par `wildfly`, build 2026-12-04 19:46 |
| Déploiements visibles | **FAIL** | le dernier déploiement (19:46) est copié dans `www/*` mais **n'est pas servi** (Undertow sert le build de 11:44) |
| Fallback SPA | **FAIL** | filtres `error-page` `spa-default-router` / `spa-admin-router` (prédicat `true`) ; routes en 404 |
| MIME du manifeste | **FAIL** | www : `application/octet-stream` ; admin : 404 (aucun build Back Office déployé ne contient de manifeste) |
| Redirection HTTP→HTTPS | **FAIL** | cible `https://%v%U` : `?code=…&state=…` perdu (constaté depuis l'extérieur) ; prédicat `equals(%p,80) and not path-prefix('/.well-known/acme-challenge/')` |
| Cohérence dépôt ↔ serveur | **WARN** | configuration **présente sur le serveur et absente du dépôt** : locations `/.well-known/acme-challenge` (4 hôtes, handler → `/var/www/letsencrypt/.well-known/acme-challenge`), exclusion ACME dans le prédicat `http-to-https`, filtres `strip-api-prefix` / `strip-iam-prefix` (`^/api/(.*)` → `/$1`) ; `standalone.xml` écrit le 2026-12-05 19:05 UTC, après le dernier commit |
| Renouvellement Let's Encrypt | **PASS** | `authenticator = webroot`, `webroot_path = /var/www/letsencrypt`, `certbot.timer` actif (prochain passage 2026-12-06 18:59 UTC) ; certificat valable jusqu'au 2027-02-27 |
| HTTPS / TLS / certificat / HSTS | **PASS** | TLS 1.2/1.3 seuls, 1.0/1.1 refusés, chaîne Let's Encrypt YE1 valide, SAN 5 noms, HSTS 2 ans + `includeSubDomains` + `preload` sur 5 hôtes |
| API et IAM | **PASS** | `/api/td` 200, `/api/buildings` 401 JSON, 404 sans HTML ; découverte OIDC conforme ; CORS exact pour www et admin |
| WebSocket | **PASS** | `wss://api.sbe-team.me/api/ws/events` : 101 puis 1003 sans jeton / jeton invalide |
| Builds PWA déployés | **FAIL** | les 4 dossiers contiennent le chemin `/api` relatif ; aucune URL absolue (builds corrigés non déployés : non commités) |
| Manifeste Back Office | **SKIP** (pour `apply`) | absent de `www/admin` : le contrôle sera `SKIP` tant que le nouveau build n'est pas déployé |
| Serveur inchangé après l'audit | **PASS** | même PID 600344, `standalone.xml` toujours daté du 2026-12-05 19:05:13, aucune nouvelle sauvegarde (seule `20261129T024811Z`), service actif depuis 2026-12-05 19:10 |

Contrôles externes (`check-production.mjs`, 2026-12-06 09:52 UTC) : 34 PASS, 13 WARN, 3 FAIL, 1 INFO ; `check-undertow-spa.mjs` : 11 PASS / 41 FAIL — identiques au 2026-12-05.

#### Conséquences pour la migration (analyse, rien n'a été appliqué)

1. **ACME** : en production, Let's Encrypt valide par HTTP sur le port 80 dans `/.well-known/acme-challenge/` (non redirigé). Le fallback `spa-fallback` ne s'applique qu'au port 443 et la migration ne change que la **cible** de `http-to-https` (le prédicat avec l'exclusion ACME est conservé) : le renouvellement n'est pas affecté. Durcissement recommandé avant application : exclure aussi `/.well-known/` du fallback (un jeton ACME n'a pas d'extension et serait réécrit en `index.html` si une validation arrivait en HTTPS).
2. **Filtres `strip-*-prefix`** : sur les hôtes `api-host` et `iam-host`, que la migration ne touche pas.
3. **Racine Front Office** : la migration fera servir `www/root` (build 19:46, déploiement CI courant) au lieu de `frontoffice` (build 11:44) ; les deux builds utilisent encore `/api` en relatif : pas de régression, mais les appels API des PWA resteront en échec tant que les builds corrigés ne sont pas déployés.
4. **Réplique Docker** : elle ne reproduisait ni les locations ACME, ni les filtres `strip-*-prefix`, ni l'exclusion ACME du prédicat : les répétitions ne couvrent donc **pas** ces éléments. Avant toute migration, la réplique doit être mise à jour avec ces éléments et la répétition refaite.
5. **Dépôt** : `default-host.cli`, `add-host.cli` et `add-api.cli` doivent intégrer la configuration ACME et `strip-*-prefix` ; sinon une réinstallation depuis le dépôt la perdrait.

#### Intégration de la configuration de production et nouvelle répétition (2026-12-06, production non modifiée)

**Dépôt** (configuration relevée en production, intégrée de façon paramétrée) :

| Fichier | Ajout | Comportement |
|---|---|---|
| `default-host.cli` | handler `acme-challenge` (`${acme.path:/var/www/letsencrypt/.well-known/acme-challenge}`), location `/.well-known/acme-challenge` sur `default-host` (sert aussi l'apex), prédicat `http-to-https` = `equals(%p,80) and not path-prefix('/.well-known/acme-challenge/')`, `/.well-known` exclu de `spa-fallback` | défi HTTP-01 servi en HTTP sans redirection ; jeton sans extension jamais réécrit en `index.html` |
| `add-host.cli` | location ACME + même prédicat sur l'hôte admin | idem |
| `add-api.cli` | location ACME + même prédicat ; `rewrite strip-${api.name}-prefix` (cible `/$${1}`, sans redirection) + filter-ref `regex('^/${api.context}/(.*)')` (prédicat résolu côté CLI) | `https://api…/api/x` → `/x`, `https://iam…/iam/api/…` → `/api/…` (WAR à la racine de son hôte) |
| `migrate-spa-fallback.cli` | expression `spa-fallback` avec `/.well-known` ; mise à jour si le filtre existe déjà | ne touche ni ACME, ni prédicats, ni strip, ni hôtes api/iam |
| `undertow-spa.sh` | `audit` : prédicats `http-to-https` par hôte, filtres strip, handler ACME ; `verify` : 50 contrôles (+ ACME 4 hôtes HTTP/HTTPS, `/.well-known` exclu, `/td`, API non servie par www, callback HTTPS et HTTP avec `code`/`state`) | lecture seule |

**systemd (lecture seule, aucune action sur le serveur)** — preuve `docs/evidence-2026-12-06/prod-systemd-keystore-certbot.txt` :

| Contrôle | Résultat |
|---|---|
| `NeedDaemonReload` | **WARN** `yes` : fichier modifié le 2026-12-04 17:38 ; service (re)démarré le 2026-12-05 19:10 sans `daemon-reload` |
| Définition chargée vs fichier sur disque | **PASS** : mêmes `User/Group/SupplementaryGroups`, `EnvironmentFiles` (mqtt, app, **https**), `JAVA_OPTS`, `ExecStart`, capacités, protections, délais ; pas de surcharge `.d` |
| `systemd-analyze verify` du fichier sur disque | **PASS** (rc 0, aucun avertissement pour wildfly.service) |
| `/opt/sbe/wildfly-https.env` | **PASS** `root:root 600`, variable `WILDFLY_HTTPS_KEYSTORE_PASSWORD` définie |
| Variable présente dans le processus Java en cours | **PASS** (nom présent dans `/proc/<pid>/environ`, valeur non lue) |
| Keystore | **PASS** `/opt/sbe/secrets/wildfly-https.p12` `root:wildfly 640`, lisible par `wildfly`, key-store Elytron `UP` (1 entrée), mot de passe via `${env.WILDFLY_HTTPS_KEYSTORE_PASSWORD}`, listener HTTPS sur `wildfly-https` |
| Après un futur redémarrage | **PASS** : définition chargée et fichier sur disque chargent tous deux `wildfly-https.env` |
| Hook certbot `sbe-update-wildfly-keystore.sh` | **WARN** : reconstruit le keystore puis `systemctl restart wildfly` à chaque renouvellement → la configuration Undertow doit survivre à un redémarrage (répété : PASS) |
| Hook `sbe-reload-nginx.sh` | **PASS** : mode 644 (non exécutable, ignoré), n'agit que si Nginx est actif |
| Branche d'Inès (non fusionnée) | **WARN** : son `wildfly.service` ne charge plus `wildfly-https.env` → HTTPS cassé au prochain redémarrage si installé tel quel |

**Réplique v2 et répétition complète** — preuve `docs/evidence-2026-12-06/replique-v2-repetition-complete.md` :

| Étape | Résultat |
|---|---|
| Fidélité : prédicats, strip, ACME relus dans la réplique vs production | **PASS** identiques ligne à ligne |
| Audit initial | **PASS** (état de production reproduit) |
| Vérification initiale | 16 PASS / **34 FAIL** / 1 SKIP — problèmes de production reproduits |
| `apply` | **PASS** 50 / 0 / 1 SKIP (manifeste Back Office absent du build), rc 0 ; racine servie basculée (marqueur 1144 → 1946) ; ACME/prédicats/HSTS/strip inchangés |
| ACME : jeton sans extension, 4 hôtes + apex, HTTP et HTTPS | **PASS** 200, contenu du jeton, aucune redirection, jamais `index.html` |
| API/IAM : `/api/td`, `/td`, WebSocket `/api/ws/events` (101 + trame), découverte `/iam/api/oauth2/…`, 404 | **PASS** |
| OAuth2 : `code`/`state` (y compris encodés et `error=`) conservés en HTTP→HTTPS ; callback HTTPS 200 | **PASS** www et admin |
| `rollback` manuel | **PASS** même PID, 51 contrôles identiques à l'état initial |
| Retour arrière automatique après échec réel | **PASS** rc 1, état initial retrouvé |
| Exécution deux fois | **PASS** 50/0/1 deux fois, filtre persisté unique |
| Redémarrage complet | **PASS** 50/0/1, contrôles détaillés identiques |
| Installation neuve depuis le dépôt | 1re tentative **FAIL** (`add-api.cli` : `WFLYCTL0211`, corrigé) ; 2e **PASS** : règles identiques à la production, 50/0/1 |

État de la production à la fin : inchangé (PID 600344, `standalone.xml` du 2026-12-05 19:05:13, aucune sauvegarde ajoutée) ; `/tmp/sbe-undertow` contient encore le **bundle v1** : copier le bundle v2 (SHA-256 dans `SHA256SUMS`) avant toute application.

### 0.8 Procédure de retour arrière

1. **Automatique** : `apply` restaure seul la sauvegarde si un contrôle échoue après la migration (répété sur la réplique : rc 1, état initial retrouvé).
2. **Manuelle** (configuration Undertow) :
   ```
   sudo bash /tmp/sbe-undertow/deploy/server/undertow-spa.sh rollback /opt/sbe/backups/undertow-<horodatage>
   ```
   Contrôle SHA-256 de la sauvegarde, copie de sécurité du fichier en place (`standalone.avant-retour-*.xml`), restauration de `standalone.xml`, `:reload` (processus conservé), attente de l'état `running`.
3. **Ultime recours** (WildFly ne recharge pas) : `sudo systemctl stop wildfly`, `sudo install -o wildfly -g wildfly -m 0640 /opt/sbe/backups/undertow-<horodatage>/standalone.xml /opt/wildfly/standalone/configuration/standalone.xml` (propriétaire/droits relevés dans `config-file.owner`), `sudo systemctl start wildfly`.
4. Les PWA et les WAR ne sont pas touchés par cette intervention ; aucun retour arrière n'est nécessaire de leur côté.

---

## Résumé (bancs de test, détail)

| Contrôle | Résultat | Preuve |
|---|---|---|
| Compatibilité WildFly 42.0.1.Final | **PASS** | CLI exécutés sans erreur sur 42.0.1.Final (Core 34.0.1.Final), installation neuve et migration |
| Front Office SPA fallback | **PASS** | 9 routes → 200 + index.html (banc 42.0.1) |
| Back Office SPA fallback | **PASS** | 5 routes → 200 + index.html (banc 42.0.1) |
| Manifest MIME Front Office | **PASS** | `application/manifest+json`, un seul en-tête |
| Manifest MIME Back Office | **PASS** | idem |
| API 404 préservés | **PASS** | `/api/…` inexistant → vrai 404 (WAR de test et hôte admin) ; `/api/td` servi par le WAR |
| IAM 404 préservés | **PASS** | `/iam/…` inexistant → vrai 404 ; `/iam/ping` servi par le WAR |
| Fichiers statiques 404 préservés | **PASS** | `.js`, `.png`, `.css`, chunk haché absents → 404 sans HTML Angular |
| WebSocket non intercepté | **PASS** | `wss://…/api/ws/events` → 101 + 1re trame du point de terminaison de test |
| Chemins de déploiement cohérents | **PASS** | `www/root` et `www/admin` dans les deux `*-prod.properties` = `deploy-app.sh` ; relus dans WildFly 42.0.1 après exécution des CLI avec les vrais `*-prod.properties` (§ 7, scénario D') |
| URLs de production des deux PWA | **PASS** | `verify-build.mjs` : 66/66 (API, IAM, WSS, aucun `/api` relatif) |
| Application en production | **NOT TESTED** | aucun accès serveur ; production actuelle mesurée : 11 PASS / 41 FAIL (avant migration) |

Banc : 54 contrôles automatisés, **54 PASS** en installation neuve, après migration d'un serveur configuré avec les anciens fichiers, **et** avec les vrais `*-prod.properties` et les noms d'hôtes de production ; **19 PASS / 35 FAIL** avec les fichiers d'origine (même banc).

---

## 1. Problèmes initiaux

Constatés avec les fichiers d'origine (`HEAD`) appliqués sur WildFly 42.0.1.Final, puis confirmés en production :

| # | Problème | Cause | Banc 42.0.1 | Production |
|---|---|---|---|---|
| P1 | Routes Angular (`/login`, `/callback`, `/dashboard`…) servies avec **HTTP 404** | filtre `error-page` 404 → `index.html` : le contenu change, le statut reste 404 | 12 FAIL | 12 FAIL |
| P2 | Fichier absent (`/chunk-ABCDEF12.js`, `.png`, `.css`) → **HTML Angular** | même filtre, prédicat `true` | 10 FAIL | 10 FAIL |
| P3 | `/api/…`, `/iam/…`, `/ws/…` sur les hôtes des PWA → **HTML Angular** | même filtre | 9 FAIL | 9 FAIL |
| P4 | `manifest.webmanifest` en `application/octet-stream` | type inconnu du handler `file` | 2 FAIL | 2 FAIL |
| P5 | Redirection HTTP→HTTPS **perd la chaîne de requête** (`/callback?code=…&state=…` → `/callback`) | cible `https://%v%U` (`%U` sans requête) | 2 FAIL | 2 FAIL |
| P6 | `Cache-Control` absent des réponses produites par `error-page` | réponse générée hors du filtre `cache-control` | 2 FAIL | — |
| P7 | Back Office servi depuis `/var/opt/wildfly/backoffice`, jamais alimenté par `deploy-app.sh` (`/var/opt/wildfly/www/admin`) | `admin-host-prod.properties` (commit `4fd527ba`) | — | — |
| P8 | Front Office : `default-host-prod.properties` = `/var/opt/wildfly/frontoffice` ≠ `deploy-app.sh` (`/var/opt/wildfly/www/root`) | même commit | — | — |

Versions déclarées au départ : `deploy/server/install-wildfly.sh` → **42.0.1.Final** ; `README.md` (badge et tableau) → **42.0.0.Final**, corrigé en 42.0.1.Final (§ 0.1).

---

## 2. Corrections apportées

| Fichier | Modification |
|---|---|
| `deploy/wildfly-config/default-host.cli` | filtre `error-page` `spa-default-router` remplacé par l'`expression-filter` **`spa-fallback`** ; ajout du filtre **`pwa-manifest-type`** ; cible de `http-to-https` : `https://%v%U%q` ; variable `spaPath` devenue inutile retirée |
| `deploy/wildfly-config/add-host.cli` | filtre `error-page` `spa-${host.key}-router` remplacé par des `filter-ref` vers `spa-fallback` et `pwa-manifest-type` (définis par `default-host.cli`, comme `hsts-header` et `cache-control`) ; `spaPath` retiré |
| `deploy/wildfly-config/admin-host-prod.properties` | `host.path=/var/opt/wildfly/www/admin` (au lieu de `/var/opt/wildfly/backoffice`) |
| `deploy/wildfly-config/default-host-prod.properties` | `default.path=/var/opt/wildfly/www/root` (au lieu de `/var/opt/wildfly/frontoffice`) — **modifié après arrêt et autorisation explicite de Rihem** (contradiction § 7) ; ligne 1 uniquement, alias et domaine inchangés |
| `deploy/wildfly-config/migrate-spa-fallback.cli` (nouveau) | migration **idempotente** d'un serveur déjà configuré avec les anciens fichiers : retrait des `error-page`, ajout des nouveaux filtres, correction de la redirection, racine du Back Office = `${host.path}` |
| `frontends/tools/check-undertow-spa.mjs` (nouveau) | 54 contrôles automatisés (banc local ou production, lecture seule) |
| `docs/propositions/undertow-spa-fallback.cli` | marquée « REMPLACÉE » (ancienne proposition testée sur 42.0.0) |

**Non modifié :** `deploy-app.sh`, `bootstrap.sh`, `add-api.cli`, `*-dev.properties`, `api/iam-host-prod.properties`, fichiers Java, IoT, MQTT, secrets.

Diff effectif (hors fins de ligne) : `default-host.cli` +13/−4, `add-host.cli` +5/−3, `admin-host-prod.properties` +1/−1, `default-host-prod.properties` +1/−1. Fichiers conservés en CRLF comme le reste du dossier, avec saut de ligne final.

---

## 3. Commandes Undertow utilisées

Définies une fois dans `default-host.cli` :

```
/subsystem=undertow/configuration=filter/expression-filter=spa-fallback:add(expression="equals(%p,443) and not path-prefix('/api','/iam','/ws') and not regex('[.][A-Za-z0-9]+$') -> rewrite('/index.html')")
/subsystem=undertow/configuration=filter/response-header=pwa-manifest-type:add(header-name=Content-Type,header-value="application/manifest+json")
/subsystem=undertow/configuration=filter/rewrite=http-to-https:add(target="https://%v%U%q",redirect=true)
```

Référencées par hôte (`default-host` dans `default-host.cli`, `${host.key}-host` dans `add-host.cli`) :

```
/subsystem=undertow/server=default-server/host=<hôte>/filter-ref=spa-fallback:add
/subsystem=undertow/server=default-server/host=<hôte>/filter-ref=pwa-manifest-type:add(predicate="path-suffix('.webmanifest')")
```

Ordre d'application inchangé (deploy/README.md) : `default-host.cli` → `add-host.cli` → `add-api.cli` (api puis iam).

---

## 4. Raisons techniques du choix du fallback

| Option | Évaluation |
|---|---|
| `error-page` 404 → `index.html` (existant) | **rejetée** : statut 404 conservé (P1) et appliqué à toute réponse 404 de l'hôte (P2, P3) |
| `rewrite` global de toutes les URL | **rejetée** : transformerait API, IAM, WebSocket et fichiers absents en `index.html` 200 |
| Liste fermée des routes Angular (`path-prefix('/login','/callback',…)`) | possible mais fragile : chaque nouvelle route Angular exigerait une modification du serveur |
| **Réécriture conditionnelle** (retenue) | une URL est une route Angular si elle est en HTTPS, hors `/api`, `/iam`, `/ws`, et si son dernier segment n'a pas d'extension. Toutes les routes des deux PWA respectent cette règle (`app.routes.ts` : aucune route avec un point). Les fichiers livrés par Angular ont tous une extension. |

Détails :
- **`rewrite('/index.html')`** est une réécriture interne : le navigateur conserve l'URL demandée (le routeur Angular lit `/dashboard`, `/callback?code=…`), la réponse est le fichier `index.html` servi par le handler `file` avec **HTTP 200**.
- **`regex('[.][A-Za-z0-9]+$')`** est évaluée sur le chemin relatif (`%R`, valeur par défaut du prédicat) : la chaîne de requête n'intervient pas. Classe `[.]` plutôt que `\.` pour éviter tout échappement dans le CLI.
- **`equals(%p,443)`** est **indispensable**, prouvé par l'expérience E2 (§ 9) : sans lui, la réécriture s'exécute avant la redirection HTTP→HTTPS, qui utilise `%U` (déjà réécrit) : `http://…/dashboard` redirigeait vers `https://…/index.html` et le callback OAuth vers `/index.html?code=…`. Avec la condition, les requêtes en port 80 ne sont jamais réécrites ; elles sont seulement redirigées.
- **Ordre des filtres** : les conditions sont disjointes (port 80 : redirection seule ; port 443 : réécriture), le résultat ne dépend donc pas de l'ordre des `filter-ref`. Les filtres d'hôte s'exécutent avant la sélection du `location` et des déploiements : la réécriture est vue par le handler `file` (`/index.html` existe toujours).

---

## 5. Préservation des vrais 404

| Requête | Mécanisme | Résultat mesuré (42.0.1) |
|---|---|---|
| `/fichier-inexistant.js`, `/image-inexistante.png`, `/style-inexistant.css`, `/icons/absente.png`, `/chunk-ABCDEF12.js` | extension présente → pas de réécriture → handler `file` → 404 | 404, pas de HTML Angular (2 hôtes) |
| `/api/route-inexistante`, `/api/buildings/inexistant/rooms` | `path-prefix('/api')` exclu → déploiement `/api` (hôte www) ou aucun handler (hôte admin) | 404 du WAR / 404 Undertow, pas de HTML Angular |
| `/iam/route-inexistante`, `/iam/api/oauth2/inexistant` | `path-prefix('/iam')` exclu | idem |
| `/ws/route-inexistante` | `path-prefix('/ws')` exclu | 404 |
| `/api/td`, `/iam/ping` (WAR de test) | non réécrits | 200, réponse du WAR |
| `wss://…/api/ws/events` | `/api` exclu, aucun filtre ne touche à l'upgrade | 101 Switching Protocols + trame du point de terminaison |
| `wss://admin…/api/ws/events` (hôte sans API) | exclu | 404, non intercepté |

En production, l'API, l'IAM et le WebSocket sont servis par les hôtes `api.sbe-team.me` et `iam.sbe-team.me` (`add-api.cli`), qui ne reçoivent **aucun** des deux filtres : ils ne sont pas concernés par la modification. Les exclusions `/api`, `/iam`, `/ws` protègent en plus les déploiements présents sur `default-host` (cas du banc avec WAR de test).

---

## 6. Configuration MIME du manifeste

- **Mécanisme retenu** : filtre `response-header` `pwa-manifest-type` (`Content-Type: application/manifest+json`), référencé sur chaque hôte PWA avec le prédicat `path-suffix('.webmanifest')`.
- **Mécanisme écarté, preuve à l'appui** (expérience E1, § 9) : `/subsystem=undertow/servlet-container=default/mime-mapping=webmanifest` **n'a aucun effet** sur le handler `file` utilisé par les hôtes des PWA (toujours `application/octet-stream` sur 42.0.1).
- Contrôlé : un **seul** en-tête `Content-Type`, JSON valide, sur les deux hôtes.
- Autres ressources PWA vérifiées et correctes sans modification : `ngsw.json` (`application/json`), `ngsw-worker.js` (`application/javascript`), icônes (`image/png`), `favicon.ico` (`image/x-icon`), `index.html` (`text/html`). `Cache-Control: private,no-cache` (revalidation à chaque chargement, adapté à `index.html`, `ngsw.json` et `ngsw-worker.js`) est de nouveau présent sur les routes Angular (P6 résolu).

---

## 7. Chemins de déploiement

**Source de vérité :** `deploy/server/deploy-app.sh` (copie effective des builds à chaque déploiement, contrôles `--hosts`), confirmée par `deploy/server/bootstrap.sh` (création des dossiers) :

| | `deploy-app.sh` / `bootstrap.sh` | `*-prod.properties` (après cette mission) | Cohérent |
|---|---|---|---|
| Front Office | `/var/opt/wildfly/www/root` | `default-host-prod.properties` : `/var/opt/wildfly/www/root` | oui (corrigé après autorisation) |
| Back Office | `/var/opt/wildfly/www/admin` | `admin-host-prod.properties` : `/var/opt/wildfly/www/admin` | oui (corrigé) |
| Builds Angular | `build-artifacts.sh` copie `dist/client-pwa/browser` → `frontoffice/`, `dist/admin-pwa/browser` → `backoffice/` (artefacts), puis `deploy-app.sh` → `www/root`, `www/admin` | — | oui |

### Contradiction sur `default-host-prod.properties` (résolue avec autorisation)

La consigne indiquait que Nesrine avait confirmé `/var/opt/wildfly/www/root` et qu'il ne fallait pas modifier ce fichier. **Le fichier du dépôt contenait `default.path=/var/opt/wildfly/frontoffice`** (arbre de travail, `HEAD` et `origin/main`, depuis le commit `4fd527ba` de Nesrine du 2026-12-04 19:02 ; le commit précédent `329e8fed` et la branche d'Inès ont `www/root`). Conséquence : `default-host.cli` aurait servi le Front Office depuis un dossier que `deploy-app.sh` ne met jamais à jour.

Le travail a été **arrêté sur ce point**, le problème exposé, et Rihem a autorisé la correction : `default.path=/var/opt/wildfly/www/root` (ligne 1 seulement). Explication probable : la valeur confirmée par Nesrine existe sur son poste ou sur le serveur mais n'a pas été poussée. Le même commit avait retiré l'alias apex `sbe-team.me` de `default.aliases` ; non rétabli (l'apex reste servi par `default-host`, hôte par défaut d'Undertow).

La migration (`migrate-spa-fallback.cli`) ne modifie **pas** la racine du Front Office sur le serveur : Nesrine doit vérifier la valeur réellement en service (commande § 10).

### Prérequis constaté sur 42.0.1 : les dossiers doivent exister

WildFly 42.0.1 refuse un handler `file` dont le dossier n'existe pas : `WFLYUT0095: the path ['/var/opt/wildfly/www/admin'] doesn't exist on file system` (le lot `add-host.cli` est alors annulé, et au démarrage `default-host` est en erreur). `bootstrap.sh` crée `/var/opt/wildfly/www/root` et `/var/opt/wildfly/www/admin` ; vérifier leur présence **avant** d'exécuter les CLI ou la migration (`deploy-app.sh --hosts`).

---

## 8. Compatibilité WildFly 42.0.1.Final

- **Distribution utilisée** : `wildfly-42.0.1.Final.zip` (Téléchargements), **SHA-1 vérifié** contre la somme publiée par le projet WildFly (`60d6e7e7bd2bdf654c38ad245ec2adf41da1b762`) ; extraite dans un dossier temporaire. `C:\wildfly-42.0.1.Final` et `C:\wildfly-42.0.0.Final` n'ont pas été modifiés.
- Démarrage : `WildFly 42.0.1.Final (WildFly Core 34.0.1.Final)`.
- Différences 42.0.0 → 42.0.1 pour ce périmètre (comparaison des distributions) : même moteur `undertow-core-2.4.4.Final`, schémas `wildfly-undertow_15_0.xsd` / `community_14_0` / `preview_14_0` **identiques** ; seule l'extension `wildfly-undertow` passe en 42.0.1. Ressources utilisées présentes : `expression-filter`, `response-header`, `rewrite`, `error-page`.
- Syntaxe validée par exécution réelle de `jboss-cli` 42.0.1 : `if (outcome …) of …` / `end-if`, `batch` / `run-batch`, `set var=\`:resolve-expression(…)\``, `--properties`.
- Point constaté sur 42.0.1 et corrigé dans la migration : une propriété entre guillemets (`value="${host.path}"`) est transmise telle quelle au serveur (`WFLYCTL0211: Cannot resolve expression`) ; il faut la résoudre côté CLI (`set …=\`:resolve-expression(…)\`` puis `$var`), comme le font déjà les scripts existants.
- Les anciennes ressources `error-page` restent disponibles en 42.0.1 ; elles sont retirées pour des raisons fonctionnelles (§ 1), pas de compatibilité.

---

## 9. Tests effectués

### Banc

Copie neuve de WildFly 42.0.1.Final, liée à `127.0.0.1` sur les **ports réels 80/443** (les prédicats `equals(%p,80|443)` des scripts sont donc exercés), management `127.0.0.1:9990`. Builds de production des deux PWA copiés dans une arborescence `www/root` et `www/admin` comme en production. Hôtes de test `www.local.test`, `admin.local.test` (propriétés de test : mêmes clés que les `*-prod.properties`).

Fixtures déclarées (aucune donnée de production) :
- Elytron : ressources `wildfly-https` préexistantes sur un keystore PKCS12 autosigné jetable (validité 2 jours) → les blocs `if` de `default-host.cli` ne tentent pas de lire `/opt/sbe/secrets` ;
- `api.war` de test (contexte `/api` : fichier `td`, point de terminaison WebSocket `@ServerEndpoint("/ws/events")`) et `iam.war` de test (contexte `/iam` : fichier `ping`), déployés par le scanner de déploiement sur `default-host`.

Sous Windows, `jboss-cli.bat` ne supporte pas un chemin `--file` contenant des espaces : les fichiers du dépôt ont été exécutés depuis des copies **vérifiées identiques octet par octet** (`cmp`). Ce problème n'existe pas avec `jboss-cli.sh` en production.

### Scénarios

| Scénario | Commandes | Résultat | Statut |
|---|---|---|---|
| A. Fichiers d'origine (`HEAD`) | `default-host.cli` + `add-host.cli` (versions `HEAD`) | 19 PASS / 35 FAIL | référence (problèmes P1–P6 reproduits) |
| B. Migration d'un serveur A existant | `migrate-spa-fallback.cli --properties=<admin>` | **54 PASS / 0 FAIL** | PASS |
| B'. Idempotence | migration relancée 2 fois | aucune erreur ; seules les 2 `write-attribute` s'exécutent ; `spa-*-router` absents | PASS |
| C. Installation neuve | `default-host.cli` + `add-host.cli` corrigés | **54 PASS / 0 FAIL** (2 exécutions) | PASS |
| D. Vrais `*-prod.properties` (chemins `/var/opt/…` absents sous Windows) | `default-host.cli` + `add-host.cli` | `default-host` configuré ; `add-host.cli` annulé par `WFLYUT0095` (dossier inexistant) | prérequis identifié (§ 7) |
| D'. Vrais `*-prod.properties`, dossiers fournis (lecteur temporaire `subst W:` vers le dossier de test, WildFly lancé depuis `W:`) | CLI corrigés + migration, noms d'hôtes de production forcés sur 127.0.0.1 | racines `/var/opt/wildfly/www/root` et `/www/admin`, alias `www.sbe-team.me` / `admin.sbe-team.me` relus dans WildFly ; **54 PASS / 0 FAIL** (avant et après migration) | PASS |
| E1. `mime-mapping` servlet-container seul | filtre retiré, mapping ajouté | `application/octet-stream` | prouve la nécessité du filtre |
| E2. fallback sans `equals(%p,443)` | expression modifiée | `http://…/dashboard` → `https://…/index.html` | prouve la nécessité de la condition |
| Production actuelle (lecture seule) | `check-undertow-spa.mjs` | 11 PASS / 41 FAIL | état avant migration, P1–P5 confirmés |
| URLs des PWA | `verify-build.mjs` | 66 PASS / 0 FAIL | PASS |
| Syntaxe CLI | exécution réelle (scénarios A, B, C) | `The batch executed successfully`, `outcome => success` | PASS |

### Les 54 contrôles (identiques sur chaque scénario)

Fallback SPA : `www` — `/`, `/login`, `/callback?code=…&state=…`, `/dashboard`, `/alerts`, `/incidents`, `/building-map`, `/safety-status`, route inconnue ; `admin` — `/`, `/login`, `/callback?…`, `/dashboard`, route inconnue. MIME manifeste (×2). Fichiers statiques présents (`ngsw.json`, `ngsw-worker.js`, icône, favicon ×2). Vrais 404 statiques (5 × 2). En-têtes HSTS/nosniff/Cache-Control (×2). Redirection HTTP→HTTPS avec chemin et requête (2 × 2). API et IAM servis par les WAR (2). API 404, IAM 404, `/ws` 404 (5 × 2). WebSocket (2).

Rapports : `docs/evidence-2026-12-05/undertow-spa-wildfly-42-0-1-*.md` et `undertow-spa-production-actuelle-avant-migration-*.md`. Le rapport `…migration-NON-EXECUTEE-chemin-windows-…` correspond à une première tentative où le script n'a pas été lancé (chemin avec espaces) : ses résultats sont ceux de la configuration d'origine. Le rapport `undertow-local-test.md` (42.0.0) est remplacé par ceux-ci.

### NOT TESTED

| Contrôle | Raison | Comment le faire |
|---|---|---|
| Application sur le serveur de production | aucun accès serveur ; consigne : ne pas redémarrer la production | Nesrine : procédure § 10 |
| Vraie API / vrai IAM / vrai WebSocket derrière les nouveaux filtres | non déployés sur les hôtes PWA en production (servis par `api.*`, `iam.*`, non concernés) ; remplacés au banc par des WAR de test | `check-production.mjs` après migration |
| Certificat Let's Encrypt réel avec ces filtres | keystore de test au banc | `check-production.mjs` (TLS, HSTS) après migration |

---

## 10. Problèmes restant à résoudre et procédure de mise en production

| Priorité | Responsable | Action |
|---|---|---|
| **Bloquante** | Nesrine | Confirmer la correction de `default-host-prod.properties` (§ 7) et vérifier sur le serveur la racine du Front Office réellement servie : `jboss-cli.sh -c --command="/subsystem=undertow/configuration=handler/file=welcome-content:read-attribute(name=path)"` ; si elle n'est pas `/var/opt/wildfly/www/root` : `…:write-attribute(name=path,value=/var/opt/wildfly/www/root)` puis `reload` |
| Haute | Nesrine | Vérifier que `/var/opt/wildfly/www/root` et `/var/opt/wildfly/www/admin` existent (prérequis `WFLYUT0095`, § 7) |
| Haute | Nesrine | Appliquer la migration sur le serveur (une seule commande, idempotente, recharge WildFly) : `sudo -u wildfly /opt/wildfly/bin/jboss-cli.sh --connect --properties=deploy/wildfly-config/admin-host-prod.properties --file=deploy/wildfly-config/migrate-spa-fallback.cli` |
| Haute | Nesrine / Inès | Vérifier : `bash deploy/server/deploy-app.sh --hosts` puis `node frontends/tools/check-undertow-spa.mjs --out docs/evidence-<date>` (attendu : 0 FAIL côté Undertow ; les contrôles des icônes/manifeste du Back Office exigent aussi le déploiement des nouveaux builds) |
| Haute | Rihem | Commit/push des fichiers (autorisation) ; la CI déploie les builds PWA corrigés |
| Moyenne | Nesrine | Décider du retour de l'alias apex `sbe-team.me` dans `default.aliases` (retiré par `4fd527ba` ; l'apex reste servi par `default-host`, hôte par défaut) |
| Basse | Nesrine | Redirection 301 au lieu de 302 (`redirect=true` produit un 302 sous Undertow) |
