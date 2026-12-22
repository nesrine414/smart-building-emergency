# Guide de contribution — Smart Building Emergency (SBE)

Ce guide explique comment installer, lancer, tester et faire évoluer le projet sans casser la production.
Toutes les commandes sont celles du dépôt ; elles se lancent depuis la racine du dépôt sauf mention contraire.
Versions de référence : `docs/CONTRIBUTING.txt` (texte brut) et `docs/CONTRIBUTING.pdf`.

---

## 1. Prérequis techniques

| Outil | Version | Sert à |
| --- | --- | --- |
| JDK | 21 (Temurin) | `middleware/` (Jakarta EE 11) |
| Maven | 3.9+ | build et tests Java |
| WildFly | 42.0.1.Final | serveur d'application (local et production) |
| Node.js / npm | 22 | les deux PWA Angular 21 |
| Python | 3.12 | simulateur, ML (`iot/mlops`), contrôles (`deploy/*.py`, `infra/mqtt/*.py`) |
| Docker + Compose | récent | MongoDB, HiveMQ (MQTT TLS), `sbe-ml`, Node-RED, MCP, Jupyter |
| Git | récent | dépôt `nesrine414/smart-building-emergency` |

Sous Windows, le lanceur Python est `py`. Les chemins Git des frontends sont en minuscules : `frontends/…`
(un dossier local `Frontends` sous Windows désigne le même dossier ; n'ajoutez jamais de chemin en majuscules).

---

## 2. Installation du projet

```bash
git clone https://github.com/nesrine414/smart-building-emergency.git
cd smart-building-emergency

# Dépendances des deux PWA (package-lock.json fait foi)
cd frontends/frontoffice && npm ci && cd ../..
cd frontends/backoffice  && npm ci && cd ../..

# Middleware : compilation + tests JUnit (core, api, iam)
mvn -B -ntp -f middleware/pom.xml verify
```

---

## 3. Configuration des environnements

### Secrets (jamais dans Git)

| Fichier | Contenu | Où |
| --- | --- | --- |
| `.env` (racine) | mots de passe MQTT, MongoDB, clés VAPID… | poste local ; `/opt/sbe/.env` sur le serveur |
| `infra/mqtt/rbac/credentials.xml` | comptes HiveMQ (généré) | ignoré par Git |
| `%USERPROFILE%\.sbe-local\local-dev.env` + `oidc-dev.p12` | clé de signature de l'IAM local | hors dépôt |
| `/opt/sbe/secrets/*.p12`, `/opt/sbe/wildfly-*.env` | clé OIDC, keystore HTTPS, variables WildFly | serveur seulement |

```bash
python infra/mqtt/gen_credentials.py --init-env   # crée .env et remplit les secrets vides
python infra/mqtt/gen_credentials.py              # génère infra/mqtt/rbac/credentials.xml
```

`.env.example` liste les variables sans valeur : toute nouvelle variable y est ajoutée **vide**.
Un secret poussé sur Git est considéré comme public : il doit être régénéré (l'historique ne s'efface pas).

### Configurations Angular

| Fichier | Usage |
| --- | --- |
| `frontends/*/src/environments/environment.ts` | développement : IAM local via le proxy HTTPS de `ng serve` |
| `frontends/*/src/environments/environment.prod.ts` | production : `https://api.sbe-team.me/api`, `https://iam.sbe-team.me/iam/api`, `wss://api.sbe-team.me/api/ws/events` |

Aucun jeton, mot de passe ni secret dans le code frontend : les jetons OAuth2 sont gardés en mémoire.

### Identifiants du bâtiment

Contrat commun : bâtiment `building-1`, salles `101`, `201`, `301` (étages 1, 2, 3), sans préfixe `room-`.
Edge : `pi-etage-1/2/3` ; scores ML : `sbe-ml-cloud` (serveur) et `sbe-ml-edge` (Raspberry Pi).

---

## 4. Lancement en local (Front Office et Back Office)

Chaîne locale complète (détails : `deploy/local/README.md`) :

```powershell
# 1. MQTT TLS et MongoDB
docker compose -f docker-compose.yml -f docker-compose.secure.yml up -d hivemq mongodb

# 2. WAR construits, puis copiés dans <WILDFLY_HOME>\standalone\deployments
mvn -f middleware/pom.xml clean package -DskipTests

# 3. WildFly local (ports décalés de +1 : HTTP 8081)
powershell -ExecutionPolicy Bypass -File deploy\local\start-wildfly-local.ps1 -WildflyHome 'C:\wildfly-42.0.1.Final'

# 4. Les deux PWA (HTTPS, certificat de développement)
cd frontends\frontoffice; npx ng serve --port 4200 --host 127.0.0.1    # https://127.0.0.1:4200
cd frontends\backoffice;  npx ng serve --port 4201 --host 127.0.0.1    # https://127.0.0.1:4201

# 5. Données de capteurs (mesures normales, 3 étages)
py .\iot\simulator\simulator.py --tls --rooms 101,201,301 --scenario normal
```

Remarques :
- `mvn clean` avant de copier les WAR (un build incrémental peut garder des classes supprimées).
- WildFly local : 512 Mo de mémoire par défaut ne suffisent pas ;
  `$env:JBOSS_JAVA_SIZING = '-Xms256M -Xmx2048M -XX:MaxMetaspaceSize=512M'` avant le script.
- Le service worker et Web Push ne fonctionnent pas avec `ng serve` : tester ces fonctions sur un build de production.

---

## 5. Build de production

```bash
cd frontends/frontoffice && npm run build && cd ../..   # dist/client-pwa/browser/
cd frontends/backoffice  && npm run build && cd ../..   # dist/admin-pwa/browser/

# Contrat du build (aucune URL relative /api, PKCE, ngsw sans cache d'API, pas de SSR)
node frontends/tools/verify-build.mjs frontends/frontoffice/dist/client-pwa/browser
node frontends/tools/verify-build.mjs frontends/backoffice/dist/admin-pwa/browser

# WAR
mvn -B -ntp -f middleware/pom.xml package
```

Les PWA sont des fichiers **statiques** servis par WildFly/Undertow (`/var/opt/wildfly/www/root` pour
`www`, `/var/opt/wildfly/www/admin` pour `admin`). En production, aucun `ng serve` ni serveur Node.js ne sert les pages.
`node_modules/`, `dist/`, `target/` et `.angular/` ne vont jamais dans Git.

---

## 6. Tests

### Tests unitaires

```bash
# Java (JUnit 5) ; tests MongoDB activés avec une base de test locale
mvn -B -ntp -f middleware/pom.xml verify
SBE_TEST_MONGODB_URI=mongodb://127.0.0.1:27017 mvn -B -ntp -f middleware/pom.xml verify

# PWA (lanceur de tests intégré à Node : tests/*.test.ts)
cd frontends/frontoffice && npm run test:realtime
cd frontends/backoffice  && npm run test:realtime
```

Les tests Python (`infra/mqtt/tests`, `iot/mlops/tests`, `iot/llm/tests`, `iot/simulator/tests`, `deploy/tests`)
vivent sur la **branche `tests`** (consigne de l'encadrant) ; le workflow « Tests » les pose sur le code de `main`.

### Tests de bout en bout

| Script | Cible | Comptes (variables d'environnement, jamais affichées) |
| --- | --- | --- |
| `deploy/local/e2e-local.mjs` | pile locale : MQTT, MongoDB, REST, WebSocket, droits | `SBE_E2E_OCCUPANT_USER/PASSWORD`, `SBE_E2E_ADMIN_USER/PASSWORD` |
| `deploy/e2e-production.mjs` | navigateur Edge réel, production (défaut) ou local (`SBE_E2E_TARGET=local`) | production : `SBE_PROD_*` ; local : `SBE_E2E_*` |
| `deploy/ai-assistant-check.mjs` | assistant IA (`/api/ai/ask`, `/api/ai/explain-incident`) | `SBE_AI_USER`, `SBE_AI_PASSWORD` |
| `frontends/tools/check-production.mjs` | contrôle public sans compte (TLS, HSTS, PWA, API 401) | aucun |
| `deploy/ssl-evidence.mjs` | dossier de preuves SSL (SSL Labs, HSTS, hstspreload) | aucun |

`deploy/e2e-production.mjs` et le navigateur demandent `PLAYWRIGHT_CORE` (chemin de `playwright-core/index.mjs`).
En production : **jamais** de scénario `fire`, aucun incident ni commande d'actionneur ; mesures normales seulement.
Saisir un mot de passe sans l'afficher, puis l'effacer :

```powershell
$env:SBE_PROD_ADMIN_PASSWORD = [Net.NetworkCredential]::new('', (Read-Host 'Mot de passe admin' -AsSecureString)).Password
node deploy\e2e-production.mjs
Remove-Item Env:SBE_PROD_*_PASSWORD
```

---

## 7. Architecture générale

```
Capteurs / Raspberry Pi / simulateur ── MQTT TLS 8883 ──> HiveMQ (RBAC par compte)
                                                            │
             sbe-ml (score RISK) <──────────────────────────┤
                                                            ▼
Navigateur ── HTTPS 443 ──> WildFly 42.0.1 (Undertow)  ──> api.war (REST, WebSocket, IA, Push) ──> MongoDB
  www   : Front Office (OCCUPANT)                      ──> iam.war (OAuth2 PKCE S256, OIDC, JWKS RS256)
  admin : Back Office (ADMIN)                          ──> Ollama + serveur MCP (lecture seule)
```

| Dossier | Contenu |
| --- | --- |
| `middleware/core` | entités, dépôts, services partagés |
| `middleware/api` | REST `/api`, WebSocket `/api/ws/events`, assistant IA, Web Push, MQTT |
| `middleware/iam` | serveur d'autorisation OAuth 2.0 / OIDC |
| `frontends/frontoffice` | PWA occupants (`www.sbe-team.me`) |
| `frontends/backoffice` | PWA administrateurs (`admin.sbe-team.me`) |
| `iot/` | simulateur, ML (`mlops`), LLM, MCP, Raspberry Pi (`edge-pi`) |
| `infra/mqtt` | HiveMQ TLS, RBAC, certificats |
| `deploy/` | pipeline, scripts serveur, configuration WildFly (`wildfly-config/*.cli`), contrôles |

Droits : OCCUPANT n'accède qu'à ses bâtiments (`User.buildingIds`) et jamais au Back Office
(l'IAM refuse le client `sbe-admin`, la PWA vérifie aussi le rôle) ; ADMIN voit tout.

---

## 8. Git : branches, commits et pull requests

- **`main` est la production** : chaque push sur `main` est testé puis **déployé automatiquement**.
- Les fichiers de tests vont sur la branche **`tests`** (historique séparé ; `git add -f` sur cette branche).
- Changement partagé, risqué ou touchant le domaine d'une autre personne : branche
  (`feat/…`, `fix/…`, `docs/…`) puis **pull request vers `main`**, relue par une autre personne,
  fusionnée seulement si les tests passent. Une branche ou une pull request ne déploie rien ; **sa fusion déploie**.
- Messages de commit : `type(portée): résumé` en anglais, types `feat`, `fix`, `docs`, `test`, `ci`, `chore`,
  avec une description qui explique le pourquoi. Exemple réel : `fix(nodered): stop tracking Node-RED generated config files`.
- Un commit = un changement cohérent ; préférer plusieurs commits logiques à un commit géant.
- Ajouter les fichiers **un par un** (`git add -- <fichier>`), vérifier avec `git diff --cached --stat`
  avant chaque commit ; jamais `git add .` sans contrôle.
- Jamais de `--force` sur `main`, ni de réécriture de l'historique partagé.
- Identité : `git config user.email` doit être une adresse **vérifiée** sur votre compte GitHub
  (sinon vos commits ne sont pas reliés à votre profil).

---

## 9. Pipeline GitHub Actions

| Workflow | Déclencheur | Ce qu'il fait |
| --- | --- | --- |
| **Tests** (`.github/workflows/tests.yml`) | push sur `main` ou `tests`, lancement manuel | `mvn verify` sur le code de `main` ; `pytest` avec les tests de la branche `tests`. Ne déploie rien. |
| **Livraison** (`.github/workflows/deploy.yml`) | push sur `main`, lancement manuel | Build sur GitHub (`mvn package` avec les tests JUnit, puis `deploy/ci/build-artifacts.sh` pour les deux PWA), puis déploiement par le runner `sbe-server` installé sur le serveur (`deploy/server/deploy-app.sh`), si `SBE_DEPLOY_ENABLED=true`. |

Détails, réglages et dépannage : `deploy/CI-CD.md`.

---

## 10. Déploiement et précautions de sécurité

- On ne copie rien à la main sur le serveur : le pipeline dépose les WAR et les PWA.
- `deploy-app.sh` : version dans `/opt/sbe/releases/<date>-<commit>/`, PWA remplacées, WAR redéployés à chaud,
  contrôles HTTPS, **retour automatique** à la version précédente en cas d'échec ;
  retour manuel : `deploy-app.sh --rollback`.
- **Garde de sécurité** : `deploy-app.sh` refuse de déployer si le dépôt du serveur
  (`/opt/sbe/smart-building-emergency`) contient des fichiers suivis modifiés à la main.
  Ne jamais désactiver cette garde ; régler la cause (fichier généré, modification locale).
- Un push qui modifie `docker-compose*.yml` ou `iot/mlops/` reconstruit les services Docker sur le serveur
  (disque de 28 Go presque plein : vérifier `df -h /` avant).
- Production exposée : seulement 22 (SSH, équipe), 80, 443 et 8883 ; MongoDB, Ollama, MCP, Jupyter et
  l'administration WildFly restent sur `127.0.0.1`. Vérifier avec `python deploy/check_ports.py sbe-team.me`
  et `python deploy/audit_securite.py sbe-team.me`.
- HTTPS : TLS 1.2 et 1.3 seulement, HSTS `max-age=63072000; includeSubDomains; preload`.
  La soumission à la liste HSTS Preload s'applique à **tous** les sous-domaines et se retire en plusieurs mois :
  décision d'équipe.
- Avant toute modification des données de production : sauvegarde `mongodump` vérifiée, script en simulation
  d'abord, accord de l'équipe.
- Avant une démonstration : aucun incident de répétition ouvert (un seul incident actif par salle et par type).

---

## 11. Règles de contribution et de revue

1. Travailler à partir d'un `main` à jour (`git fetch origin`, `git status --short --branch`).
2. Ne pas modifier le travail d'une autre personne sans la prévenir ; signaler les fichiers partagés dans la pull request.
3. Toute modification est accompagnée de ses tests (JUnit, `node --test` ou script de bout en bout) ;
   on ne supprime pas un test qui échoue et on ne réduit pas ses assertions.
4. Avant de publier : tests verts, builds de production sans erreur, `verify-build.mjs` conforme,
   aucun secret, fichier généré (`dist/`, `target/`, `node_modules/`), sauvegarde (`*.bak`, `*.backup*`)
   ni rapport contenant des informations internes.
5. Revue : la personne qui relit vérifie le diff complet, les tests, l'absence de secret et l'impact sur
   le déploiement (fusion = mise en production).
6. Après la fusion : vérifier que les workflows **Tests** et **Livraison** sont verts et que la production répond
   (`node frontends/tools/check-production.mjs`).

Responsables (voir `README.md`, « Team & Roles ») : Inès (IoT, MQTT, ML, infrastructure, CI/CD),
Nesrine (middleware, IAM, IA/MCP, WildFly), Rihem (PWA, Web Push, E2E, SSL).
