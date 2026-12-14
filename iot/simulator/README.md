# Simulateur des 3 Edge d'étage (capteurs et actionneurs)

Publie, sans matériel, les mesures des trois Raspberry Pi d'étage sur HiveMQ, joue leurs actionneurs
(module relais + servomoteurs) et montre en direct ce qu'ils font. Identifiants harmonisés :
bâtiment `building-1`, salles `101`, `201`, `301` (plus de `bld-01` / `room-*`).

| Edge (compte MQTT) | Salle | Étage |
| --- | --- | --- |
| `pi-etage-1` | `101` | 1 |
| `pi-etage-2` | `201` | 2 |
| `pi-etage-3` | `301` | 3 |

Le Raspberry Pi **`sbe-ml-edge`** (`iot/edge-pi/`) écoute ces mesures et renvoie le score de risque ML
de chaque salle (`smartbuilding/building-1/{salle}/RISK`, `edgeId` `sbe-ml-edge`).

## Installation

```bash
cd iot/simulator
python -m venv .venv
.venv\Scripts\activate          # Windows (sous Linux/macOS : source .venv/bin/activate)
pip install -r requirements.txt
```

Mots de passe lus dans `.env` à la racine : `MQTT_DEVICE_PASSWORD` (compte partagé `sbe-device`) et,
avec `--edges`, `MQTT_PI_ETAGE_1_PASSWORD`, `_2_`, `_3_` (un compte par étage, RBAC limité à sa salle).

## Utilisation

```bash
python simulator.py --tls                                  # 3 étages, mesures normales
python simulator.py --tls --scenario fire --rooms 201,101,301   # incendie dans la 1re salle (201)
python simulator.py --tls --floors 201=fire,301=gas-leak   # un scénario par étage
python simulator.py --tls --edges                          # un compte MQTT par étage (comme les 3 Pi)
python simulator.py --tls --edges --watch                  # + dossier de scénarios surveillé
python simulator.py --tls --username pi-etage-2 --rooms 201     # un seul Edge (sur son Raspberry Pi)
```

Démo de soutenance : `demo\multi-edge.cmd` (ou `bash demo/multi-edge.sh`), voir `docs/demo/DEMO-MULTI-EDGE.md`.

| Option | Rôle |
| --- | --- |
| `--edges` | 3 connexions MQTT (`pi-etage-1/2/3`) ; un étage sans mot de passe passe par `sbe-device` |
| `--watch [DOSSIER]` | joue chaque **nouveau** fichier `.json` / `.csv` déposé (défaut `scenarios/inbox`) |
| `--watch-existing` | joue aussi les fichiers déjà présents au démarrage |
| `--floors 201=fire,...` | scénario par salle (`normal`, `gas-leak`, `fire`) |
| `--dashboard PORT` | tableau de bord des actionneurs (défaut `8090`, `0` pour le couper) |
| `--dashboard-host 0.0.0.0` | tableau de bord visible sur le réseau local (ex. écran du Pi) |
| `--failsafe-delay S` / `--no-failsafe` | réflexe local de l'Edge si le backend ne commande rien |
| `--gpio [--gpio-room 201]` | pilote un vrai relais et deux servos (gpiozero, sur un Pi) |
| `--edge-id X` / `--edge-id none` | `edgeId` des messages (défaut : `pi-etage-N` de la salle) |
| `--host`, `--port`, `--tls`, `--cafile`, `--username`, `--password`, `--interval`, `--count`, `--quiet` | comme avant |

## Scénarios déposés dans un dossier

Avec `--watch`, copier un fichier dans `iot/simulator/scenarios/inbox/` lance le scénario sur les 3
étages en moins d'une seconde (un fichier modifié est rejoué). Exemples prêts à copier et format :
[`scenarios/README.md`](scenarios/README.md).

## Actionneurs : ce que fait chaque étage en cas d'urgence

Chaque étage a un module **relais** 2 canaux et deux **servomoteurs** :

| Actionneur (contrat 9) | Matériel | Au repos | En urgence |
| --- | --- | --- | --- |
| `SIREN` | relais **K1** (GPIO17) | OFF, relais ouvert | ON : bobine alimentée, sirène / buzzer en marche |
| `VENTILATION` | relais **K2** (GPIO27) | OFF | ON : extracteur de fumée et de gaz en marche |
| `GAS_VALVE` | servo **S1** (GPIO18) | OPEN, 0° | CLOSE : 90°, vanne de gaz fermée |
| `EMERGENCY_EXIT` | servo **S2** (GPIO13) | CLOSE, 0° | OPEN : 90°, porte de secours ouverte |

Plans d'urgence, identiques aux réactions automatiques du backend (`MqttActuatorService`) :

- **Fuite de gaz** (GAS > 1000 ppm sur 3 mesures) → `VENTILATION ON` + `GAS_VALVE CLOSE`
- **Incendie** (SMOKE > 300 ppm et TEMPERATURE > 45 °C) → `SIREN ON` + `EMERGENCY_EXIT OPEN`

Déroulement :

1. L'Edge détecte l'alerte sur ses propres mesures et annonce le plan d'urgence (console et tableau de bord).
2. Le backend crée l'incident et envoie les commandes sur `smartbuilding/building-1/{salle}/cmd`.
   Le simulateur les applique et les **confirme** sur `.../actuator`, que le Back Office affiche.
3. Si aucune commande n'arrive dans `--failsafe-delay` secondes (backend arrêté, réseau coupé),
   l'Edge applique **lui-même** le plan d'urgence (« réflexe local ») et le confirme aussi.
4. Effet simulé : la ventilation (après 8 cycles) fait baisser le gaz de 80 ppm et la fumée de 40 ppm
   par cycle, la vanne fermée coupe la fuite. La sirène et la porte n'ont pas d'effet sur les mesures.

Où le montrer au professeur :

- **Tableau de bord** http://localhost:8090 : par étage, valeurs, alerte, plan d'urgence (✔ quand
  appliqué), état de chaque relais (K1/K2 ON/OFF) et angle de chaque servo (S1/S2), avec l'origine
  (backend, réflexe local, scénario) et l'heure, plus le journal des événements.
- **Console** du simulateur : lignes `!!!` (alerte, plan) et `>>>` (actionneur appliqué).
- **Back Office** (admin.sbe-team.me) : états confirmés des actionneurs, en temps réel.

## Format des messages

Topic : `smartbuilding/{buildingId}/{roomId}/{type}`, par exemple `smartbuilding/building-1/101/GAS`.

```json
{"edgeId": "pi-etage-1", "sensorId": "gas-101", "type": "GAS", "value": 412.5, "unit": "ppm", "timestamp": 1762354800000}
```

Confirmation d'actionneur (`smartbuilding/building-1/201/actuator`) :

```json
{"actuator": "SIREN", "state": "ON", "timestamp": 1762440013000}
```

## Contrôle « messages reçus par étage »

```bash
python iot/simulator/check_floors.py --minutes 10            # sur le serveur : ce qui est dans MongoDB
python iot/simulator/check_floors.py --mqtt --tls --host mqtt.sbe-team.me \
    --cafile infra/mqtt/certs-serveur/ca.pem --seconds 30    # n'importe où : ce qui circule sur le broker
```

Affiche par étage le nombre de mesures par type et par `edgeId` (dont les scores `RISK` de
`sbe-ml-edge`) et signale tout reste de `bld-01` / `room-*`. Code de sortie 0 si tout va bien.

## Tests

Sur la branche `tests` : `iot/simulator/tests` (46 tests, lancés par le workflow Tests).
