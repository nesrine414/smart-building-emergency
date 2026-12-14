# Démo Multi-Edge (soutenance du 7 janvier) : scénario de 10 minutes, checklist des Pi, plan B

Feuille de route, Inès, tâche 4. Identifiants harmonisés : `building-1`, salles `101` (étage 1),
`201` (étage 2), `301` (étage 3).

## Qui fait quoi

| Élément | Où | Rôle |
| --- | --- | --- |
| `pi-etage-1`, `pi-etage-2`, `pi-etage-3` | simulateur `--edges` sur le PC (ou chaque Pi d'étage avec `--username pi-etage-N`) | mesures de leur salle, actionneurs (relais K1/K2, servos S1/S2) |
| `sbe-ml-edge` | Raspberry Pi (`iot/edge-pi`) | reçoit les mesures des 3 étages, renvoie le score `RISK` (edgeId `sbe-ml-edge`) |
| `sbe-ml` (cloud) | serveur AWS (Docker) | même score, edgeId `sbe-ml-cloud` : filet de sécurité |
| HiveMQ | AWS, `mqtt.sbe-team.me:8883` | TLS + RBAC : chaque Pi ne peut écrire que dans sa salle |
| WildFly `api.war` | AWS | incident, commandes d'actionneurs, explication IA (Ollama) |
| Front Office / Back Office | www / admin.sbe-team.me | mesures, RISK, incidents, actionneurs en temps réel |

Lancement en une commande sur le PC de soutenance : `demo\multi-edge.cmd -Demo10min`
(ou `bash demo/multi-edge.sh --demo-10min`). Le scénario `iot/simulator/scenarios/demo-10min.json`
est copié dans le dossier surveillé et joué aussitôt ; le tableau de bord des actionneurs s'ouvre
sur http://localhost:8090.

## Écrans à préparer (4 fenêtres)

1. Back Office `https://admin.sbe-team.me` connecté en ADMIN : tableau de bord + actionneurs.
2. Tableau de bord des actionneurs `http://localhost:8090` (relais, servos, plan d'urgence, journal).
3. Terminal du simulateur (lignes `!!!` alerte, `>>>` actionneur).
4. Terminal SSH sur le Pi : `docker logs -f sbe-ml-edge` (scores RISK qui montent).

## Scénario minuté (10 min)

| Temps | Phase du fichier | Ce qui se passe | Ce qu'on dit / montre |
| --- | --- | --- | --- |
| 0:00 – 2:00 | 1. Mesures normales | 3 étages publient, chacun avec son compte MQTT ; RISK ≈ 0,25 | Architecture : 3 Edge + Pi ML en bordure + AWS ; RBAC : `pi-etage-1` ne peut pas écrire en 201 ; filtre Edge dans le Back Office |
| 2:00 – 2:30 | 2. Montée de la fumée (201) | SMOKE et TEMPERATURE montent progressivement | Le score `RISK` du Pi monte **avant** le seuil de la règle : c'est l'intérêt du ML |
| ~2:30 | | SMOKE > 300 ppm et TEMP > 45 °C : incident FIRE salle 201 | Notification Web Push, incident dans le Back Office |
| ~2:30 | | Backend → `SIREN ON` + `EMERGENCY_EXIT OPEN` ; l'Edge confirme | Tableau de bord : relais K1 FERMÉ (sirène), servo S2 à 90° (porte ouverte) ; Back Office : états confirmés |
| 4:30 – 7:30 | 3. Incident en cours | l'incendie continue (pas de ventilation sur un feu) | Onglet Assistant IA : « Pourquoi cet incident ? », « État de l'étage 2 ? » (jusqu'à 60 s avec Ollama : parler pendant ce temps des outils de l'agent / MCP) |
| 7:30 – 9:30 | 4. Retour à la normale | valeurs qui redescendent, actionneurs remis au repos | Fin d'alerte, clôture de l'incident dans le Back Office |
| 9:30 – 10:00 | | `python iot/simulator/check_floors.py --mqtt ...` | Preuve : 3 étages, leur Edge, RISK de `sbe-ml-edge`, aucun `bld-01` |

Variante courte (questions du jury) : déposer `fuite-gaz-etage-3.json` dans `iot/simulator/scenarios/inbox/` →
fuite en 301, `VENTILATION ON` (relais K2) + `GAS_VALVE CLOSE` (servo S1 à 90°), le gaz redescend.
Démonstration du **réflexe local** : arrêter WildFly (ou couper le réseau du backend) puis déposer un scénario :
au bout de 10 s sans commande, l'Edge applique lui-même le plan d'urgence (« réflexe local » sur le tableau de bord).

## Checklist de démarrage (J-1 et 30 min avant)

- [ ] Serveur : `bash deploy/server/check-reboot.sh` → `RÉSULTAT : OK` (WildFly, Docker, HiveMQ, Ollama, JupyterLab).
- [ ] Ollama chaud : une question à l'Assistant IA 10 min avant (pas de chargement à froid devant le jury).
- [ ] PC : `.env` de l'équipe avec `MQTT_PI_ETAGE_1/2/3_PASSWORD`, `infra/mqtt/certs-serveur/ca.pem` présent
      (`deploy\fetch-ca.ps1`), `pip install -r iot/simulator/requirements.txt`.
- [ ] Pi `sbe-ml-edge` alimenté, sur le même Wi-Fi/partage de connexion que le PC ; `ssh` OK ;
      `bash ~/smart-building-emergency/iot/edge-pi/check.sh` → `running`, `healthy`, `unless-stopped`.
      Si `ssh pi` ne trouve pas le Pi : son adresse IP change avec le réseau (voir `iot/edge-pi/README.md`, Dépannage).
- [ ] Serveur : `df -h /` → au moins 1,5 Go libres (disque de 28 Go presque plein, voir `AGENTS.md`).
- [ ] Pi : heure correcte (`timedatectl` : NTP synchronisé), sinon les mesures arrivent « dans le passé ».
- [ ] Réseau : `Test-NetConnection mqtt.sbe-team.me -Port 8883` → `TcpTestSucceeded : True` (sur le Pi : `nc -vz mqtt.sbe-team.me 8883`).
- [ ] Essai de 30 s : `demo\multi-edge.cmd` puis `check_floors.py --mqtt` → `OK`.
- [ ] Back Office connecté en ADMIN, notifications autorisées dans le navigateur, son activé.
- [ ] Back Office : **aucun incident ouvert** en 101, 201, 301 (résoudre ceux des répétitions). Le backend garde un
      seul incident actif par salle et par type : un incendie rejoué sur un incident non résolu ne crée ni
      incident ni commande, et seul le réflexe local de l'Edge (10 s) réagit.
- [ ] Fenêtres placées, police du terminal agrandie, mode « ne pas déranger ».
- [ ] Captures et vidéo de secours de chaque phase dans `docs/demo/captures/` (hors Git si lourdes).

## Plan B

| Panne | Action | Délai |
| --- | --- | --- |
| Le Pi `sbe-ml-edge` ne répond pas | Continuer : le serveur publie déjà le RISK (`sbe-ml-cloud`). Le dire au jury, montrer la vidéo du Pi | 0 s |
| Un Pi d'étage ne répond pas | Le simulateur `--edges` joue les 3 étages depuis le PC (mêmes comptes) | 0 s |
| Le port 8883 est bloqué par le réseau de la salle | Partage de connexion du téléphone ; sinon **plan B serveur** : `demo\incendie-par-serveur.cmd` (simulateur lancé sur AWS par SSH, port 22) | 1 min |
| `pi-etage-N` refusé (`Not authorized`) | Le simulateur bascule seul sur `sbe-device` pour cette salle si le mot de passe Edge manque ; sinon `--edges` retiré | 30 s |
| Ollama trop lent | Montrer l'incident et les actionneurs, puis la capture d'une réponse IA ; passer à `llama3.2:1b` après la démo | 0 s |
| Backend arrêté | Le réflexe local de l'Edge applique quand même le plan d'urgence : en faire un argument | 0 s |
| Tout est en panne | Vidéo de secours de la démo complète | 0 s |
