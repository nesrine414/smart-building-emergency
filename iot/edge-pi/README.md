# Raspberry Pi « sbe-ml-edge » : score de risque ML en bordure

Rôle du Pi dans la démo Multi-Edge : **recevoir** les mesures des 3 étages (`pi-etage-1/2/3`, ou le
simulateur qui joue leurs scénarios quand un fichier est déposé dans `iot/simulator/scenarios/inbox`),
**calculer** le score de risque d'incendie avec le modèle RandomForest monotone, et le **renvoyer** au
broker sur `smartbuilding/building-1/{salle}/RISK` avec `"edgeId": "sbe-ml-edge"`. Le Back Office
l'affiche à côté du score du serveur (`sbe-ml-cloud`) ; l'agent IA le lit avec `getRiskScore`.

```
 PC (simulateur --edges --watch)          AWS (HiveMQ 8883, TLS + RBAC)             Raspberry Pi sbe-ml-edge
 pi-etage-1 → building-1/101/GAS... ─────►  smartbuilding/#  ─── GAS/SMOKE/TEMP ───►  infer.py (compte sbe-ml)
 pi-etage-2 → building-1/201/...    ─────►                   ◄── building-1/201/RISK ─  {"edgeId":"sbe-ml-edge",...}
 pi-etage-3 → building-1/301/...    ─────►        │
                                                  └──► WildFly api.war → MongoDB → PWA (Back Office)
```

Même image Docker que le service `sbe-ml` du serveur (`iot/mlops/Dockerfile`, Python 3.12, versions
figées, roues arm64 disponibles) : le modèle est entraîné **sur le Pi, dans l'image**, donc relu avec
la même version de scikit-learn. Le compte `sbe-ml` ne peut publier que des `RISK` et ne lire que les
mesures (RBAC du broker).

## Installation (une fois)

Sur le PC :

```powershell
scp infra\mqtt\certs-serveur\ca.pem  <user>@raspberry4.local:~/smart-building-emergency/infra/mqtt/certs-serveur/
scp iot\mlops\data\smoke_detection_iot.csv <user>@raspberry4.local:~/smart-building-emergency/iot/mlops/data/
```

Sur le Pi (Raspberry Pi OS 64 bits, Docker installé : `curl -fsSL https://get.docker.com | sh`,
puis `sudo usermod -aG docker $USER` et reconnexion) :

```bash
git clone <dépôt> ~/smart-building-emergency      # ou git pull s'il est déjà là
cd ~/smart-building-emergency/iot/edge-pi
cp env.edge.example .env.edge && nano .env.edge   # MQTT_ML_PASSWORD (valeur du .env de l'équipe)
bash install.sh                                   # construit l'image, entraîne le modèle, démarre
```

`install.sh` vérifie Docker, `.env.edge`, la CA et la connexion TLS au broker, entraîne le modèle dans
`iot/edge-pi/models/` (propre au Pi, ignoré par Git) si son `.joblib` manque (`--retrain` pour forcer), puis démarre le conteneur `sbe-ml-edge`
(`restart: unless-stopped` : il revient seul après une coupure de courant).

## Vérifier

```bash
bash check.sh                          # état, santé, dernier score par salle, dernières erreurs
docker logs -f sbe-ml-edge             # building-1/201  RISK 0.72 (sbe-ml-edge)  [GAS 702.1, SMOKE 640.2, TEMPERATURE 61.3]
```

Depuis le PC : `python iot/simulator/check_floors.py --mqtt ... --username sbe-backend` compte les
`RISK` de `sbe-ml-edge` par étage (voir `iot/simulator/README.md`).

## Dépannage

| Symptôme | Solution |
| --- | --- |
| `Connexion refusée ... MQTT_ML_PASSWORD` | mot de passe différent de celui du serveur : recopier `MQTT_ML_PASSWORD` |
| `Certificat du broker refusé` | mauvaise CA : recopier `infra/mqtt/certs-serveur/ca.pem` (`deploy/fetch-ca.ps1` sur le PC) |
| `Impossible de joindre mqtt.sbe-team.me:8883` | réseau de la salle qui bloque 8883 : partage de connexion du téléphone, ou plan B |
| Aucun score publié | aucune mesure reçue : lancer le simulateur ; un score n'est publié qu'avec GAS ou SMOKE frais (< 30 s) |
| `unhealthy` | `docker logs sbe-ml-edge` ; le conteneur se relance seul après 120 s sans broker |
| `Fichier introuvable : /app/models/model-vN.joblib` (redémarrage en boucle) | ancienne version d'`install.sh` : `git pull` puis `bash install.sh` (entraîne dans `iot/edge-pi/models/`) |
| `ssh pi` : `Could not resolve hostname` | le nom du Pi ne se résout pas sur ce réseau : PowerShell `Get-NetNeighbor -AddressFamily IPv4 \| Where-Object LinkLayerAddress -like 'E4-5F-01*'`, puis mettre l'IP dans `~/.ssh/config` (`HostName`) |

Plan B si le Pi ne répond pas : le service `sbe-ml` du serveur publie déjà le score de chaque salle
(`sbe-ml-cloud`) ; la démo continue sans le Pi (voir `docs/demo/DEMO-MULTI-EDGE.md`).
