# Chaîne locale complète : simulateur → HiveMQ → WildFly → MongoDB → REST/WebSocket → PWA

Environnement de **développement local** uniquement (jamais la production).

## Composants et adresses

| Composant | Adresse | Remarque |
|---|---|---|
| Broker HiveMQ (Docker, `docker-compose.yml` + `docker-compose.secure.yml`) | `ssl://mqtt.smartbuilding.local:8883` (fichier hosts → 127.0.0.1) | RBAC File, CA `infra/mqtt/certs/ca.pem` |
| WildFly 42.0.0 local | HTTP `127.0.0.1:8081`, HTTPS 8444, administration 9991 | décalage de ports +1 : 8080 souvent pris (GeoServer) |
| MongoDB | `mongodb://localhost:27017` | **sur ce poste : service Windows « MongoDB » 8.3** (voir ci-dessous) |
| Front Office (`ng serve`) | `https://127.0.0.1:4200` | certificat auto-signé du serveur Angular |
| Back Office (`ng serve`) | `https://127.0.0.1:4201` | idem |
| IAM local (émetteur OIDC) | `https://127.0.0.1:4200/iam/api/oauth2` | proxy HTTPS de `ng serve` vers WildFly : les PWA refusent un IAM sans HTTPS |

MongoDB : deux serveurs écoutent sur le port 27017. `127.0.0.1:27017` est pris par le service Windows
`MongoDB` (`C:\Program Files\MongoDB\Server\8.3`), le conteneur `smart-building-mongodb` est publié sur
`0.0.0.0:27017`. Le backend, l'API et les tests utilisent `localhost`, donc le service Windows : les données sont
cohérentes, mais elles ne sont pas dans le conteneur Docker. `start-wildfly-local.ps1` affiche le propriétaire du
port. Pour utiliser le conteneur, arrêter le service Windows (décision du poste, non faite ici).

## Prérequis (une fois)

1. `docker compose -f docker-compose.yml -f docker-compose.secure.yml up -d hivemq mongodb`
2. `.env` du dépôt rempli (MQTT, VAPID) et `infra/mqtt/rbac/credentials.xml` généré.
3. Clé de signature de l'IAM local, hors dépôt, dans `%USERPROFILE%\.sbe-local\` (accès réservé à l'utilisateur) :
   `oidc-dev.p12` (PKCS12, alias `sbe-oidc`, RSA 2048) et `local-dev.env` contenant
   `OIDC_KEYSTORE_PATH=…` et `OIDC_KEYSTORE_PASSWORD=…`.
4. WAR construits : `mvn -f middleware/pom.xml package`, copiés dans `C:\wildfly-42.0.0.Final\standalone\deployments`.

## Démarrage

```powershell
powershell -ExecutionPolicy Bypass -File deploy\local\start-wildfly-local.ps1   # WildFly local
cd Frontends\frontoffice; npx ng serve       # https://127.0.0.1:4200
cd Frontends\backoffice;  npx ng serve       # https://127.0.0.1:4201
py .\iot\simulator\simulator.py --tls --scenario fire
```

Ouvrir `https://127.0.0.1:4200` (accepter le certificat de développement), se connecter, puis
`https://127.0.0.1:4201` avec un compte ADMIN. Le Back Office utilise l'IAM servi par le port 4200 : le Front
Office (`ng serve`) doit tourner. Les jetons sont gardés en mémoire : un rechargement de page redemande la
connexion (voulu).

Comptes locaux : `ENABLE_DEMO_USERS=true` dans le script (base locale seulement) ; ne jamais l'activer en production.

## Tests de bout en bout

```bash
# Comptes LOCAUX passés par l'environnement (jamais affichés) : SBE_E2E_OCCUPANT_USER/PASSWORD, SBE_E2E_ADMIN_USER/PASSWORD
node deploy/local/e2e-local.mjs docs/evidence-local-e2e          # MQTT, MongoDB, REST, WebSocket, sécurité, incendie
PLAYWRIGHT_CORE=<chemin>/playwright-core/index.mjs node deploy/local/e2e-browser.mjs   # Edge réel, deux PWA
```

## Changements apportés pour cette chaîne locale (2026-12-06)

- IAM (`OAuth2Resource`) : URI de retour supplémentaires **seulement** si `OIDC_DEV_REDIRECT_URIS` est défini,
  exactes, boucle locale (`http(s)://127.0.0.1|localhost:<port>/callback`) ; production inchangée.
- `environment.ts` (développement) des deux PWA : IAM local au lieu de l'IAM de production.
- `MqttActuatorService` : les commandes d'un **nouvel** incident sont toujours envoyées (l'état connu d'un
  incident précédent ne les supprime plus) ; les commandes manuelles déjà appliquées restent ignorées.
- Back Office : alertes par mesure alignées sur les seuils du backend (gaz > 1000 ppm, fumée > 300 ppm,
  température > 45 °C) au lieu du seul gaz.
