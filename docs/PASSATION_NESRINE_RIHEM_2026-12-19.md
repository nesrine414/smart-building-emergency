# Passation Nesrine → Rihem — Smart Building Emergency

**Date :** 19 décembre 2026  
**Objet :** résumer le travail middleware/IA/BI/opérations réalisé par Nesrine et donner à Rihem une checklist frontend exploitable.  
**Prudence sur les statuts :** certains rapports Rihem cités ici datent du 5 décembre. Ils sont des instantanés historiques ; revalider leur contenu contre le `main` et la production actuels avant de reprendre une ancienne anomalie.

## 1. Travail réalisé par Nesrine

### T1 — Identifiants bâtiment et salles

- Contrat harmonisé : bâtiment `building-1`, salles `101`, `201`, `301` (les `roomId` restent des chaînes côté API).
- Simulateur, descriptions WoT, fixtures et tests ont été alignés pour que Edge, backend, MongoDB et interfaces utilisent les mêmes identifiants.
- Selon l’historique de l’équipe, la PR T1 (#2) a été fusionnée et déployée.
- Côté frontend, ne pas réintroduire `bld-01` ni `room-101` comme identifiants canoniques. Les libellés affichés peuvent bien sûr dire « Salle 101 ».

### IAM — Réorganisation et extraction de services

- Les PR IAM #3, #4 et #5 ont été indiquées comme fusionnées : packages BCE, extraction de `AuthService`, puis de `OAuth2Service`.
- Routes OIDC/OAuth2, PKCE S256, rôles, réponses et rotation des refresh tokens devaient rester compatibles.
- Rihem doit continuer à utiliser l’IAM de production et les rôles attendus : `OCCUPANT` pour le Front Office, `ADMIN` pour le Back Office.

### T2/T3 — Ollama et MCP sur AWS

- Ollama fonctionne nativement sur AWS avec `llama3.2:3b`. La VM est limitée et les réponses du modèle peuvent prendre plusieurs dizaines de secondes.
- Le serveur MCP Python est prévu sur `127.0.0.1:8765/mcp`, avec accès MongoDB en lecture seule ; le port n’est pas destiné à être ouvert sur Internet.
- Le journal WildFly a confirmé : `AiAgentFactory: MCP ToolProvider active at http://127.0.0.1:8765/mcp`.
- Un essai depuis le Back Office a retourné `model=llama3.2:3b` et `toolsUsed=get_active_incidents` : cela valide un appel réel `/api/ai/ask` → Ollama → MCP.
- **À ne pas surinterpréter :** la réponse `java-verified-risk-score` / `getRiskScore` vient du raccourci Java local, et ne prouve pas l’appel MCP `get_ml_risk_score`. Les appels MCP `get_latest_readings`, `get_ml_risk_score` et `/api/ai/explain-incident` restent à valider séparément.

### T4 — Jupyter et démonstration MongoDB

- Jupyter a été constaté `healthy`, lié à `127.0.0.1:8888`. Tailscale Serve n’était pas configuré ; l’accès a été fait par tunnel SSH.
- Le notebook `01-presentation-mongodb.ipynb` présente les lectures, les incidents et le dataset avec pandas et graphiques. Dans MongoDB, la collection observée est `incidents` (minuscules), et non `Incident`.
- Comptages affichés : **6 incidents** et **62 630 documents** dans `smoke_detection_dataset`.
- Les lectures observées dataient du 14 décembre, environ **118,5 heures** avant le contrôle du 19 décembre. Ce sont des données historiques, pas du temps réel. Le notebook affiche leur horodatage et ancienneté ; il faut de nouvelles publications Edge avant une démonstration « temps réel ».
- Le notebook et le rapport TLS ont été préparés sur `feat/task4-bi-audit`, commit `9cbecb8c`. Les sorties du notebook ont été effacées avant l’ajout au dépôt pour ne pas publier des données MongoDB de production.

### T5 — Audits et état AWS

- `python deploy/check_ports.py sbe-team.me` : conforme. DNS cohérent ; 80, 443 et 8883 ouverts ; ports internes, dont 27017, 8765 et 8888, fermés depuis Internet.
- `python deploy/audit_securite.py sbe-team.me` : résultat **conforme** (TLS 1.3, certificats, HSTS, redirections HTTPS, CAA, MQTT TLS). Rapport : `deploy/reports/audit-securite-20261219-1935.md`.
- Sur AWS : Nginx `inactive`, WildFly `active`, `42.0.1.Final`; le processus Java écoute sur 80 et 443.
- **Point à décider :** le processus `node-red` et le conteneur `smart-building-nodered` étaient actifs. L’exigence « zéro node actif » semble contredire la présence de Node-RED prévue dans la pile. Ne pas arrêter ce service sans accord de l’équipe/enseignant.
- Une livraison a d’abord échoué parce que `nodered/.config.nodes.json` était modifié sur le checkout serveur. Le script a fait un retour arrière et les contrôles HTTP des sites ont réussi sur l’ancienne version. La modification a été comparée à `stash@{0}` (identique), puis restaurée ; le checkout serveur est devenu propre et son `HEAD` pouvait avancer vers `origin/main`.
- Nesrine a ensuite confirmé que tout était bon. Pour preuve formelle, consulter **Actions → Livraison** et confirmer que l’exécution la plus récente sur `main` est verte, avec le SHA correspondant à la release active.

## 2. Ce que Rihem doit faire

Rihem est responsable des PWAs Angular, de la carte interactive, du client OIDC/PKCE, de l’UI Web Push et de l’intégration frontend avec l’API/WebSocket. Nesrine reste le contact pour IAM, API, MCP, WildFly et les déploiements backend ; Inès est le contact pour les Raspberry Pi/Edge, Node-RED, MQTT et l’infrastructure AWS.

### A. Partir du bon état du dépôt et de la production

1. Récupérer le `main` actuel avant de travailler. Au moment de cette passation, AWS avait récupéré `origin/main` au commit `675458cb` (fusion de la PR #13), alors que le `origin/main` visible dans le checkout local utilisé pour rédiger ce document était encore `c475acae`. **Faire `git fetch origin` et vérifier les SHA avant d’utiliser ce checkout.**
2. Comparer les frontends réellement servis en production avec le `main` actuel. Ne pas reprendre automatiquement un statut « non déployé » du rapport Rihem du 5 décembre : ce rapport précédait les fusions et déploiements ultérieurs.
3. Lire `docs/RIHEM_FINAL_INTEGRATION_AUDIT.md` et `docs/RIHEM_FRONTEND_WILDFLY_42_0_1_AUDIT.md` comme historique, puis revalider leurs constats actuels.

### B. Valider les deux PWAs et les rôles

- **Front Office (`www.sbe-team.me`) :** connexion occupant PKCE, callback, tableau de bord, carte, alertes/incidents et déconnexion/révocation.
- **Back Office (`admin.sbe-team.me`) :** connexion admin, dashboard, bâtiment/étage/salle, carte, incidents, assistant IA et fonctions d’administration.
- Confirmer qu’un utilisateur `OCCUPANT` ne peut pas accéder aux fonctions `ADMIN`.
- Dans les outils développeur du navigateur, vérifier les appels vers les URL de production API/IAM et le WebSocket `wss://api.sbe-team.me/api/ws/events`. Les événements `reading` et `incident` doivent actualiser l’écran sans rechargement.
- Valider le rendu mobile/PWA, les notifications Push et l’indicateur de données anciennes. L’absence de lecture ne doit jamais être présentée comme preuve que la salle est sûre.

### C. Vérifier les données multi-Edge et l’assistant

- Vérifier les identifiants `building-1` et les salles `101`, `201`, `301` sans préfixe `room-` dans les appels et modèles Angular.
- Demander à Inès de confirmer que les trois Edge publient des données fraîches. La dernière vérification MongoDB avait montré des lectures vieilles de près de cinq jours : en l’absence de nouvelles données, le flux temps réel ne peut pas être validé.
- Tester l’assistant depuis le Back Office et noter `model` et `toolsUsed`. Distinguer MCP (`get_active_incidents`, `get_latest_readings`, etc.) des raccourcis Java (`java-verified-readings`, `java-verified-risk-score`).
- Tester les réponses avec comptes de test réels ; ne pas ajouter de JWT, secret ou donnée personnelle dans une capture ou un commit.

### D. Reproduire les builds, tests et contrôle de production

Depuis chaque dossier frontend :

```powershell
cd frontends/frontoffice
npm ci
npm run build
npm run test:realtime

cd ../backoffice
npm ci
npm run build
npm run test:realtime
```

Ensuite, lancer `node frontends/tools/verify-build.mjs <dossier-de-sortie>` pour chaque build, puis le contrôle public en lecture seule :

```powershell
node frontends/tools/check-production.mjs docs/evidence-rihem
```

Joindre à la PR les résultats et captures utiles, sans jeton ni secret. Vérifier que l’URL de production testée correspond bien à la release actuelle.

### E. Intégrer proprement les changements

- Créer une branche dédiée à partir du `main` actualisé ; ouvrir une PR vers `main` et attendre les checks/revue avant fusion.
- Ce dépôt a un piège de casse Windows/Linux : les nouveaux chemins doivent rester sous `frontends/...` en minuscules, conformément aux chemins suivis et utilisés par la CI. Avant commit, relire `git status` et `git diff --cached --name-only`.
- Ne pas ajouter en bloc `deploy/tests/`, rapports temporaires, sorties de notebook, `dist-*`, `.env`, JWT, secrets ou clés privées.

## 3. Points à clôturer en équipe

1. Confirmer dans Actions que la dernière **Livraison sur `main`** est verte et que son SHA correspond à la version active.
2. Obtenir de nouvelles mesures des trois Edge et refaire le test de fraîcheur dans les PWAs.
3. Clarifier si « zéro node » signifie zéro processus Node sur l’hôte hors conteneurs, ou l’arrêt effectif du conteneur Node-RED.
4. Compléter la validation MCP de `get_latest_readings`, `get_ml_risk_score` et `/api/ai/explain-incident`.
5. Confirmer que le professeur est bien Collaborateur du dépôt (invitation acceptée, pas seulement envoyée).

