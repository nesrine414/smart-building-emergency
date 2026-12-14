"""
Simulateur des capteurs et des actionneurs des 3 Edge (Raspberry Pi d'étage) de Smart Building Emergency.

Mesures publiées sur le broker MQTT (identifiants harmonisés : building-1, salles 101, 201, 301) :

    topic   : smartbuilding/{buildingId}/{roomId}/{TYPE}        ex. smartbuilding/building-1/201/SMOKE
    message : {"edgeId": "pi-etage-2", "sensorId": "smoke-201", "type": "SMOKE", "value": 412.5,
               "unit": "ppm", "timestamp": 1762354800000}

Un Edge par étage (docs/CONTRAT_MESURES_EDGEID.md) :

    pi-etage-1 -> salle 101    pi-etage-2 -> salle 201    pi-etage-3 -> salle 301

Le Raspberry Pi « sbe-ml-edge » (iot/edge-pi) écoute ces mesures et renvoie le score de risque
(smartbuilding/building-1/{salle}/RISK) au broker.

Actionneurs (contrat 9) : chaque étage a un module relais 2 canaux et deux servomoteurs.

    SIREN           relais K1    ON    : bobine alimentée, sirène / buzzer en marche
    VENTILATION     relais K2    ON    : extracteur de fumée et de gaz en marche
    GAS_VALVE       servo  S1    CLOSE : 90° (vanne de gaz fermée)        OPEN  : 0°
    EMERGENCY_EXIT  servo  S2    OPEN  : 90° (porte de secours ouverte)   CLOSE : 0°

Plans d'urgence (identiques aux réactions automatiques du backend, MqttActuatorService) :

    Fuite de gaz (GAS > 1000 ppm, 3 mesures)            -> VENTILATION ON + GAS_VALVE CLOSE
    Incendie (SMOKE > 300 ppm et TEMPERATURE > 45 °C)   -> SIREN ON + EMERGENCY_EXIT OPEN

Le simulateur applique les commandes du backend (smartbuilding/.../cmd), les confirme sur
.../actuator (le Back Office les affiche) et, si le backend ne réagit pas à temps, applique lui-même
le plan d'urgence (réflexe local de l'Edge, désactivable avec --no-failsafe). L'effet des
actionneurs est simulé : la ventilation fait baisser le gaz et la fumée, la vanne fermée coupe la fuite.

Tableau de bord des actionneurs pour la démonstration : http://localhost:8090 (--dashboard).

Scénarios déposés dans un dossier (--watch) : chaque nouveau fichier .json (scénario par étage, en
phases) ou .csv (mesures à rejouer) est détecté et joué aussitôt sur les 3 clients
(voir iot/simulator/scenarios/README.md).

Sécurité : MQTT TLS 8883 (--tls), CA infra/mqtt/certs/ca.pem. Comptes : sbe-device (MQTT_DEVICE_PASSWORD),
ou un compte par Edge avec --edges (MQTT_PI_ETAGE_N_PASSWORD), lus dans l'environnement ou .env.

Exemples :
    python simulator.py --tls                                   # 3 étages, mesures normales
    python simulator.py --tls --scenario fire --rooms 201,101,301
    python simulator.py --tls --floors 201=fire,301=gas-leak
    python simulator.py --tls --edges --watch                   # 3 comptes Edge + dossier de scénarios
    python simulator.py --tls --username pi-etage-2 --rooms 201 # un seul Edge (sur son Raspberry Pi)
"""

import argparse
import csv
import json
import os
import random
import ssl
import sys
import threading
import time
from collections import deque
from datetime import datetime
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

try:  # pragma: no cover - absent seulement si les dépendances ne sont pas installées
    import paho.mqtt.client as mqtt
except ImportError:  # les fonctions de calcul restent testables sans paho
    mqtt = None


# ---------- Constantes du contrat ----------

# Capteurs simulés : type -> (unité, minimum normal, maximum normal)
SENSOR_TYPES = {
    "GAS": ("ppm", 200.0, 400.0),
    "SMOKE": ("ppm", 0.0, 50.0),
    "TEMPERATURE": ("C", 20.0, 26.0),
    "HUMIDITY": ("%", 30.0, 60.0),
    "MOTION": ("bool", 0.0, 1.0),
}

SENSOR_PREFIX = {"GAS": "gas", "SMOKE": "smoke", "TEMPERATURE": "temp", "HUMIDITY": "hum", "MOTION": "motion"}

REPO_ROOT = Path(__file__).resolve().parents[2]
DEFAULT_CAFILE = REPO_ROOT / "infra" / "mqtt" / "certs" / "ca.pem"
DEFAULT_WATCH_DIR = Path(__file__).resolve().parent / "scenarios" / "inbox"
DEFAULT_BUILDING = "building-1"
DEFAULT_ROOMS = "101,201,301"
DEVICE_ACCOUNT = "sbe-device"
SCENARIOS = ("normal", "gas-leak", "fire")

# Edge d'étage : compte MQTT -> (salle, variable du mot de passe). Miroir de EDGE_ACCOUNTS
# (infra/mqtt/gen_credentials.py) et de EdgeRegistry (middleware/api).
EDGES = {
    "pi-etage-1": ("101", "MQTT_PI_ETAGE_1_PASSWORD"),
    "pi-etage-2": ("201", "MQTT_PI_ETAGE_2_PASSWORD"),
    "pi-etage-3": ("301", "MQTT_PI_ETAGE_3_PASSWORD"),
}
ROOM_EDGE = {room: account for account, (room, _) in EDGES.items()}
ACCOUNT_PASSWORD_ENV = {DEVICE_ACCOUNT: "MQTT_DEVICE_PASSWORD",
                        **{account: variable for account, (_, variable) in EDGES.items()}}

# Seuils du moteur de détection du backend (DetectionEngine) : le réflexe local suit les mêmes règles.
GAS_THRESHOLD_PPM = 1000.0
GAS_CONSECUTIVE = 3
SMOKE_THRESHOLD_PPM = 300.0
FIRE_TEMPERATURE_C = 45.0

# Nombre de cycles pour passer progressivement à une valeur d'alerte.
RAMP_STEPS = 30
# Effet des actionneurs (en cycles et en ppm par cycle).
VENTILATION_DELAY = 8
VENTILATION_DROP_PPM = 80.0
VALVE_DECAY_PPM = 25.0

# Valeurs de départ et de crête de chaque scénario.
SCENARIO_PEAKS = {
    "gas-leak": {"GAS": (300.0, 2000.0)},
    "fire": {"SMOKE": (20.0, 800.0), "TEMPERATURE": (24.0, 70.0), "GAS": (300.0, 700.0)},
}

# ---------- Actionneurs : matériel et plans d'urgence ----------

HARDWARE = {
    "SIREN": {"kind": "relais", "channel": "K1", "label": "sirène / buzzer d'alarme", "pin": 17},
    "VENTILATION": {"kind": "relais", "channel": "K2", "label": "extracteur de fumée et de gaz", "pin": 27},
    "GAS_VALVE": {"kind": "servo", "channel": "S1", "label": "vanne de gaz", "pin": 18,
                  "angles": {"OPEN": 0, "CLOSE": 90}},
    "EMERGENCY_EXIT": {"kind": "servo", "channel": "S2", "label": "porte de l'issue de secours", "pin": 13,
                       "angles": {"CLOSE": 0, "OPEN": 90}},
}
VALID_ACTIONS = {"SIREN": ("ON", "OFF"), "VENTILATION": ("ON", "OFF"),
                 "GAS_VALVE": ("OPEN", "CLOSE"), "EMERGENCY_EXIT": ("OPEN", "CLOSE")}
REST_STATE = {"SIREN": "OFF", "VENTILATION": "OFF", "GAS_VALVE": "OPEN", "EMERGENCY_EXIT": "CLOSE"}

EMERGENCY_PLANS = {
    "GAS_LEAK": [("VENTILATION", "ON"), ("GAS_VALVE", "CLOSE")],
    "FIRE": [("SIREN", "ON"), ("EMERGENCY_EXIT", "OPEN")],
}
ALERT_LABELS = {"GAS_LEAK": "FUITE DE GAZ", "FIRE": "INCENDIE"}


def describe_action(actuator, state):
    """Ce que fait physiquement l'actionneur, en une phrase (console et tableau de bord)."""
    hw = HARDWARE.get(actuator)
    if hw is None:
        return f"{actuator} {state}"
    if hw["kind"] == "relais":
        on = state == "ON"
        return (f"relais {hw['channel']} {'FERMÉ (bobine alimentée)' if on else 'OUVERT (au repos)'} : "
                f"{hw['label']} {'EN MARCHE' if on else 'à l’arrêt'}")
    angle = hw["angles"].get(state, 0)
    word = {"OPEN": "OUVERTE", "CLOSE": "FERMÉE"}.get(state, state)
    return f"servo {hw['channel']} à {angle}° : {hw['label']} {word}"


def servo_angle(actuator, state):
    return HARDWARE.get(actuator, {}).get("angles", {}).get(state)


# ---------- Outils ----------

def load_env_file(path):
    """Charge KEY=VALUE depuis .env sans écraser les variables existantes."""
    if not path.exists():
        return
    for raw in path.read_text(encoding="utf-8").splitlines():
        line = raw.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        key, value = line.split("=", 1)
        os.environ.setdefault(key.strip(), value.strip().strip("\"'"))


def normalize_room(text):
    """'101', 'room-101', 'pi-etage-1', 'etage-1' -> '101'. Renvoie None si illisible."""
    value = str(text).strip()
    if value in EDGES:
        return EDGES[value][0]
    if value.startswith("etage-") and f"pi-{value}" in EDGES:
        return EDGES[f"pi-{value}"][0]
    value = value.removeprefix("room-")
    return value if value and all(c.isalnum() or c in "._-" for c in value) else None


def normal_value(sensor_type):
    """Valeur normale aléatoire d'un capteur."""
    _, low, high = SENSOR_TYPES[sensor_type]
    if sensor_type == "MOTION":
        return 1.0 if random.random() < 0.3 else 0.0
    return random.uniform(low, high)


def build_message(sensor_type, room_number, value, edge_id=None, now_ms=None):
    """Message JSON publié pour une mesure (contrat 3 + edgeId)."""
    unit = SENSOR_TYPES[sensor_type][0]
    if sensor_type == "MOTION":
        value = 1.0 if value >= 0.5 else 0.0
    message = {
        "sensorId": f"{SENSOR_PREFIX[sensor_type]}-{room_number}",
        "type": sensor_type,
        "value": round(float(value), 1),
        "unit": unit,
        "timestamp": int(time.time() * 1000) if now_ms is None else now_ms,
    }
    if edge_id:
        message = {"edgeId": edge_id, **message}
    return message


def parse_floors(text, rooms):
    """'201=fire,301=gas-leak' -> {'201': 'fire', '301': 'gas-leak'} (ValueError si invalide)."""
    floors = {}
    for item in (p.strip() for p in (text or "").split(",")):
        if not item:
            continue
        if "=" not in item:
            raise ValueError(f"--floors : « {item} » attendu salle=scénario")
        room_text, scenario = (s.strip() for s in item.split("=", 1))
        room = normalize_room(room_text)
        if room not in rooms:
            raise ValueError(f"--floors : salle {room_text} absente de --rooms ({', '.join(rooms)})")
        if scenario not in SCENARIOS:
            raise ValueError(f"--floors : scénario {scenario} inconnu ({', '.join(SCENARIOS)})")
        floors[room] = scenario
    return floors


# ---------- Programmes de scénario (fichiers déposés dans le dossier surveillé) ----------

class Phase:
    def __init__(self, label, cycles, floors, reset_actuators=False):
        self.label = label
        self.cycles = cycles
        self.floors = floors
        self.reset_actuators = reset_actuators


class Program:
    """Suite de phases (fichier .json) ou mesures à rejouer (fichier .csv)."""

    def __init__(self, name, source, phases=None, replay=None, then="hold"):
        self.name = name
        self.source = source
        self.phases = phases or []
        self.replay = replay or {}
        self.then = then
        self.index = -1
        self.left = 0

    def describe(self):
        if self.replay:
            count = sum(len(v) for per_room in self.replay.values() for v in per_room.values())
            return f"{count} mesures à rejouer (salles {', '.join(sorted(self.replay))})"
        return " -> ".join(f"{p.label} ({p.cycles} cycles)" if p.cycles else p.label for p in self.phases)


def _floor_map(raw, rooms, where):
    if not isinstance(raw, dict):
        raise ValueError(f"{where} : 'floors' doit être un objet {{\"201\": \"fire\"}}")
    floors = {}
    for key, scenario in raw.items():
        room = normalize_room(key)
        if room not in rooms:
            raise ValueError(f"{where} : salle {key} inconnue (salles simulées : {', '.join(rooms)})")
        if scenario not in SCENARIOS:
            raise ValueError(f"{where} : scénario {scenario!r} inconnu ({', '.join(SCENARIOS)})")
        floors[room] = scenario
    return floors


def load_program(path, rooms, interval):
    """Lit un fichier de scénario (.json) ou de mesures (.csv). ValueError si le fichier est invalide."""
    path = Path(path)
    suffix = path.suffix.lower()
    if suffix == ".json":
        try:
            data = json.loads(path.read_text(encoding="utf-8-sig"))
        except json.JSONDecodeError as error:
            raise ValueError(f"{path.name} : JSON invalide ({error})") from None
        if not isinstance(data, dict):
            raise ValueError(f"{path.name} : un objet JSON est attendu")
        raw_phases = data.get("phases")
        if raw_phases is None:  # forme courte : une seule phase
            raw_phases = [{"label": data.get("name", path.stem), "duration": data.get("duration", 0),
                           "floors": data.get("floors", {}), "resetActuators": data.get("resetActuators", False)}]
        if not isinstance(raw_phases, list) or not raw_phases:
            raise ValueError(f"{path.name} : 'phases' doit être une liste non vide")
        phases = []
        for i, raw in enumerate(raw_phases, 1):
            where = f"{path.name}, phase {i}"
            if not isinstance(raw, dict):
                raise ValueError(f"{where} : objet attendu")
            duration = raw.get("duration", 0)
            if isinstance(duration, bool) or not isinstance(duration, (int, float)) or duration < 0:
                raise ValueError(f"{where} : 'duration' (secondes) doit être un nombre positif")
            cycles = max(1, round(duration / interval)) if duration else 0
            phases.append(Phase(str(raw.get("label") or f"phase {i}"), cycles,
                                _floor_map(raw.get("floors", {}), rooms, where),
                                bool(raw.get("resetActuators", False))))
        then = data.get("then", "hold")
        if then not in ("hold", "normal"):
            raise ValueError(f"{path.name} : 'then' vaut 'hold' ou 'normal'")
        return Program(str(data.get("name") or path.stem), path.name, phases=phases, then=then)

    if suffix == ".csv":
        replay = {}
        with path.open(encoding="utf-8-sig", newline="") as handle:
            reader = csv.DictReader(handle)
            missing = {"room", "type", "value"} - set(reader.fieldnames or [])
            if missing:
                raise ValueError(f"{path.name} : colonnes manquantes {sorted(missing)} (attendu room,type,value)")
            for line, row in enumerate(reader, 2):
                room = normalize_room(row["room"] or "")
                sensor_type = (row["type"] or "").strip().upper()
                if room not in rooms:
                    raise ValueError(f"{path.name}, ligne {line} : salle {row['room']} inconnue")
                if sensor_type not in SENSOR_TYPES:
                    raise ValueError(f"{path.name}, ligne {line} : type {row['type']} inconnu")
                try:
                    value = float(row["value"])
                except (TypeError, ValueError):
                    raise ValueError(f"{path.name}, ligne {line} : valeur {row['value']!r} illisible") from None
                replay.setdefault(room, {}).setdefault(sensor_type, deque()).append(value)
        if not replay:
            raise ValueError(f"{path.name} : aucune mesure")
        return Program(path.stem, path.name, replay=replay)

    raise ValueError(f"{path.name} : extension non prise en charge (.json ou .csv)")


class FolderWatcher:
    """Détecte les fichiers .json/.csv nouveaux ou modifiés dans un dossier (scrutation simple)."""

    PATTERNS = (".json", ".csv")

    def __init__(self, directory, include_existing=False, settle=0.5, clock=time.time):
        self.directory = Path(directory)
        self.directory.mkdir(parents=True, exist_ok=True)
        self.settle = settle
        self.clock = clock
        self.seen = {} if include_existing else self._scan()

    def _scan(self):
        found = {}
        for path in self.directory.iterdir():
            if (path.is_file() and path.suffix.lower() in self.PATTERNS
                    and not path.name.startswith((".", "~"))):
                try:
                    found[path.name] = path.stat().st_mtime
                except OSError:
                    continue
        return found

    def poll(self):
        """Fichiers nouveaux ou modifiés depuis le dernier appel, stables depuis settle secondes."""
        now = self.clock()
        changed = []
        for name, mtime in sorted(self._scan().items(), key=lambda item: item[1]):
            if self.seen.get(name) == mtime or now - mtime < self.settle:
                continue
            self.seen[name] = mtime
            changed.append(self.directory / name)
        return changed


# ---------- État simulé d'un étage ----------

class RoomState:
    def __init__(self, number, edge_id):
        self.number = number
        self.edge_id = edge_id
        self.account = None
        self.scenario = "normal"
        self.levels = {}                       # valeur courante des capteurs en scénario
        self.values = {}                       # dernière valeur publiée par type
        self.actuators = {a: {"state": s, "origin": "repos", "at": None} for a, s in REST_STATE.items()}
        self.ventilation_since = None          # cycle où la ventilation a démarré
        self.gas_high = 0                      # mesures GAS consécutives au-dessus du seuil
        self.alert = None                      # GAS_LEAK, FIRE ou None
        self.alert_since = None
        self.last_command_at = None            # dernière commande reçue du backend
        self.replay = {}


class Simulation:
    """État partagé par les clients MQTT, la boucle principale et le tableau de bord."""

    def __init__(self, building, rooms, edge_ids=None, failsafe_delay=10.0, interval=2.0,
                 clock=time.time, gpio=None, echo=True):
        self.building = building
        self.rooms = {r: RoomState(r, (edge_ids or {}).get(r)) for r in rooms}
        self.order = list(rooms)
        self.failsafe_delay = failsafe_delay
        self.interval = interval
        self.clock = clock
        self.gpio = gpio
        self.echo = echo
        self.step = 0
        self.program = None
        self.lock = threading.RLock()
        self.events = deque(maxlen=60)
        self.connected = {}

    # --- journal ---
    def log(self, text, room=None, level="info"):
        stamp = datetime.fromtimestamp(self.clock()).strftime("%H:%M:%S")
        self.events.appendleft({"at": stamp, "room": room, "text": text, "level": level})
        if self.echo:
            prefix = {"alert": "!!!", "action": ">>>", "warn": " ! "}.get(level, "   ")
            where = f"Salle {room} : " if room else ""
            print(f"{stamp} {prefix} {where}{text}", flush=True)

    # --- scénarios ---
    def set_scenario(self, room, scenario):
        with self.lock:
            state = self.rooms[room]
            if state.scenario != scenario:
                state.scenario = scenario
                self.log(f"scénario {scenario}", room)

    def start_program(self, program):
        """Joue un fichier ; renvoie les confirmations d'actionneurs à publier (remise au repos)."""
        with self.lock:
            self.program = program
            for state in self.rooms.values():
                state.replay = {}
            for room, per_type in program.replay.items():
                self.rooms[room].replay = {t: deque(v) for t, v in per_type.items()}
            self.log(f"nouveau fichier {program.source} : {program.describe()}", level="action")
            return self._next_phase() if program.phases else []

    def _next_phase(self):
        program = self.program
        program.index += 1
        if program.index >= len(program.phases):
            if program.then == "normal":
                for room in self.order:
                    self.set_scenario(room, "normal")
            self.log(f"fin de {program.source}"
                     + (" : retour aux mesures normales" if program.then == "normal" else ""))
            self.program = None
            return []
        phase = program.phases[program.index]
        program.left = phase.cycles
        self.log(f"phase {program.index + 1}/{len(program.phases)} : {phase.label}", level="action")
        for room, scenario in phase.floors.items():
            self.set_scenario(room, scenario)
        return self.reset_actuators("scénario : retour au repos") if phase.reset_actuators else []

    def tick_program(self):
        """Avance d'un cycle ; renvoie les confirmations d'actionneurs à publier (remise au repos)."""
        with self.lock:
            program = self.program
            if program is None:
                return []
            if not program.phases:  # fichier .csv : terminé quand tout est rejoué
                if not any(s.replay for s in self.rooms.values()):
                    self.log(f"fin de {program.source} : toutes les mesures ont été rejouées")
                    self.program = None
                return []
            if program.left > 0:
                program.left -= 1
                if program.left == 0:
                    return self._next_phase()
            return []   # phase sans durée : tenue jusqu'au prochain fichier

    # --- mesures ---
    def next_value(self, room, sensor_type):
        """Valeur du capteur pour ce cycle (mesures rejouées, puis scénario, puis valeur normale)."""
        with self.lock:
            state = self.rooms[room]
            queue = state.replay.get(sensor_type)
            if queue:
                value = queue.popleft()
                if not queue:
                    del state.replay[sensor_type]
                state.levels.pop(sensor_type, None)
            else:
                value = self._scenario_value(state, sensor_type)
            state.values[sensor_type] = value
            if sensor_type == "GAS":
                state.gas_high = state.gas_high + 1 if value > GAS_THRESHOLD_PPM else 0
            return value

    def _scenario_value(self, state, sensor_type):
        noise = 1 + random.uniform(-0.03, 0.03)
        peaks = SCENARIO_PEAKS.get(state.scenario, {}).get(sensor_type)
        level = state.levels.get(sensor_type)
        ventilating = (state.actuators["VENTILATION"]["state"] == "ON" and state.ventilation_since is not None
                       and self.step >= state.ventilation_since + VENTILATION_DELAY)
        valve_closed = state.actuators["GAS_VALVE"]["state"] == "CLOSE"

        if peaks:
            start, peak = peaks
            if level is None:
                level = start
            rise = (peak - start) / RAMP_STEPS
            if sensor_type == "GAS" and state.scenario == "gas-leak" and (ventilating or valve_closed):
                # Fuite coupée (vanne) et/ou gaz extrait (ventilation) : la concentration redescend.
                level = max(320.0, level - (VENTILATION_DROP_PPM if ventilating else VALVE_DECAY_PPM))
            elif sensor_type == "SMOKE" and ventilating:
                level = max(start, min(peak, level + rise) - VENTILATION_DROP_PPM / 2)
            else:
                level = min(peak, level + rise)
            state.levels[sensor_type] = level
            return level * noise

        if level is not None:  # retour progressif à la normale après un scénario
            _, low, high = SENSOR_TYPES[sensor_type]
            middle = (low + high) / 2
            level = level - (level - middle) * 0.25
            if low <= level <= high:
                state.levels.pop(sensor_type, None)
            else:
                state.levels[sensor_type] = level
                return level * noise
        return normal_value(sensor_type)

    # --- détection locale et plan d'urgence ---
    def detect(self, room):
        """GAS_LEAK, FIRE ou None selon les dernières valeurs (mêmes règles que le backend)."""
        state = self.rooms[room]
        smoke = state.values.get("SMOKE", 0.0)
        temperature = state.values.get("TEMPERATURE", 0.0)
        if smoke > SMOKE_THRESHOLD_PPM and temperature > FIRE_TEMPERATURE_C:
            return "FIRE"
        if state.gas_high >= GAS_CONSECUTIVE:
            return "GAS_LEAK"
        return None

    def evaluate(self, room, failsafe=True):
        """
        Met à jour l'alerte de la salle ; renvoie les actions du réflexe local à appliquer (liste de
        (actionneur, action)) quand le backend n'a rien commandé depuis failsafe_delay secondes.
        """
        with self.lock:
            state = self.rooms[room]
            now = self.clock()
            alert = self.detect(room)
            if alert != state.alert:
                if alert:
                    state.alert, state.alert_since = alert, now
                    readings = (f"gaz {state.values.get('GAS', 0):.0f} ppm" if alert == "GAS_LEAK" else
                                f"fumée {state.values.get('SMOKE', 0):.0f} ppm, "
                                f"température {state.values.get('TEMPERATURE', 0):.1f} °C")
                    self.log(f"{ALERT_LABELS[alert]} détecté(e) par l'Edge {state.edge_id or ''} ({readings})",
                             room, "alert")
                    for actuator, action in EMERGENCY_PLANS[alert]:
                        self.log(f"plan d'urgence : {actuator} {action} -> {describe_action(actuator, action)}",
                                 room, "alert")
                    if failsafe:
                        self.log(f"attente de la commande du backend (réflexe local dans "
                                 f"{self.failsafe_delay:g} s sinon)", room)
                else:
                    self.log(f"fin d'alerte {ALERT_LABELS[state.alert]} (mesures revenues sous les seuils)", room)
                    state.alert, state.alert_since = None, None
            if not (failsafe and state.alert):
                return []
            if now - state.alert_since < self.failsafe_delay:
                return []
            if state.last_command_at is not None and state.last_command_at >= state.alert_since:
                return []
            return [(a, act) for a, act in EMERGENCY_PLANS[state.alert] if state.actuators[a]["state"] != act]

    # --- actionneurs ---
    def apply_command(self, room, actuator, action, origin):
        """Applique une commande ; renvoie le message de confirmation (contrat 9) ou None si invalide."""
        if action not in VALID_ACTIONS.get(actuator, ()):
            self.log(f"commande invalide ignorée : {actuator} {action}", room, "warn")
            return None
        with self.lock:
            state = self.rooms.get(room)
            if state is None:
                self.log(f"commande pour une salle non simulée ignorée : {actuator} {action}", room, "warn")
                return None
            now = self.clock()
            if origin.startswith("backend"):
                state.last_command_at = now
            state.actuators[actuator] = {"state": action, "origin": origin, "at": now}
            if actuator == "VENTILATION":
                state.ventilation_since = self.step if action == "ON" else None
            self.log(f"{actuator} {action} ({origin}) -> {describe_action(actuator, action)}", room, "action")
        if self.gpio is not None:
            self.gpio.apply(room, actuator, action)
        return {"actuator": actuator, "state": action, "timestamp": int(now * 1000)}

    def reset_actuators(self, origin):
        """Remet tous les actionneurs au repos ; renvoie [(salle, confirmation)]."""
        confirmations = []
        with self.lock:
            # Un retour au repos voulu vaut un ordre pour l'alerte en cours : sans cela, le réflexe local
            # rallumait aussitôt sirène et porte (mesures encore hautes), et plus rien ne les éteignait.
            now = self.clock()
            for room in self.order:
                self.rooms[room].last_command_at = now
        for room in self.order:
            for actuator, rest in REST_STATE.items():
                if self.rooms[room].actuators[actuator]["state"] != rest:
                    message = self.apply_command(room, actuator, rest, origin)
                    if message:
                        confirmations.append((room, message))
        return confirmations

    # --- tableau de bord ---
    def snapshot(self):
        with self.lock:
            program = None
            if self.program is not None:
                p = self.program
                phase = p.phases[p.index] if p.phases and 0 <= p.index < len(p.phases) else None
                program = {"file": p.source, "name": p.name,
                           "phase": phase.label if phase else ("rejeu des mesures" if p.replay else None),
                           "phaseIndex": p.index + 1, "phases": len(p.phases),
                           "remainingSeconds": round(p.left * self.interval) if phase and phase.cycles else None}
            rooms = []
            for number in self.order:
                s = self.rooms[number]
                rooms.append({
                    "room": number, "edgeId": s.edge_id, "account": s.account,
                    "connected": self.connected.get(s.account, False),
                    "scenario": s.scenario,
                    "values": {k: round(v, 1) for k, v in s.values.items()},
                    "alert": s.alert, "alertLabel": ALERT_LABELS.get(s.alert),
                    "plan": [{"actuator": a, "action": act, "description": describe_action(a, act),
                              "done": s.actuators[a]["state"] == act}
                             for a, act in EMERGENCY_PLANS.get(s.alert, [])],
                    "actuators": [{"actuator": a, "state": info["state"], "origin": info["origin"],
                                   "at": (datetime.fromtimestamp(info["at"]).strftime("%H:%M:%S")
                                          if info["at"] else None),
                                   "kind": HARDWARE[a]["kind"], "channel": HARDWARE[a]["channel"],
                                   "label": HARDWARE[a]["label"], "angle": servo_angle(a, info["state"]),
                                   "description": describe_action(a, info["state"])}
                                  for a, info in s.actuators.items()],
                })
            return {"building": self.building, "step": self.step, "interval": self.interval,
                    "updated": datetime.fromtimestamp(self.clock()).strftime("%H:%M:%S"),
                    "program": program, "rooms": rooms, "events": list(self.events),
                    "thresholds": {"GAS": GAS_THRESHOLD_PPM, "SMOKE": SMOKE_THRESHOLD_PPM,
                                   "TEMPERATURE": FIRE_TEMPERATURE_C}}


# ---------- GPIO (facultatif, sur un vrai Raspberry Pi) ----------

class GpioActuators:
    """Pilote un vrai module relais et deux servos avec gpiozero (une seule salle : --gpio-room)."""

    def __init__(self, room):
        from gpiozero import AngularServo, OutputDevice  # import ici : absent hors Raspberry Pi
        self.room = room
        self.devices = {}
        for actuator, hw in HARDWARE.items():
            if hw["kind"] == "relais":
                # Modules relais courants : actifs à l'état bas.
                self.devices[actuator] = OutputDevice(hw["pin"], active_high=False, initial_value=False)
            else:
                self.devices[actuator] = AngularServo(hw["pin"], min_angle=0, max_angle=180)
                self.devices[actuator].angle = hw["angles"][REST_STATE[actuator]]

    def apply(self, room, actuator, action):
        if room != self.room or actuator not in self.devices:
            return
        device = self.devices[actuator]
        if HARDWARE[actuator]["kind"] == "relais":
            if action == "ON":
                device.on()
            else:
                device.off()
        else:
            device.angle = HARDWARE[actuator]["angles"][action]


# ---------- Tableau de bord HTTP (démonstration) ----------

DASHBOARD_HTML = """<!doctype html>
<html lang="fr"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>SBE - Edge et actionneurs</title>
<style>
:root{--bg:#0f172a;--card:#1e293b;--line:#334155;--txt:#e2e8f0;--mute:#94a3b8;--ok:#22c55e;--warn:#f59e0b;--bad:#ef4444;--acc:#38bdf8}
*{box-sizing:border-box}body{margin:0;font:15px/1.4 system-ui,Segoe UI,Roboto,sans-serif;background:var(--bg);color:var(--txt)}
header{padding:14px 22px;border-bottom:1px solid var(--line);display:flex;gap:18px;align-items:baseline;flex-wrap:wrap}
h1{font-size:20px;margin:0}.mute{color:var(--mute)}main{padding:18px 22px;display:grid;gap:16px}
.rooms{display:grid;grid-template-columns:repeat(auto-fit,minmax(320px,1fr));gap:16px}
.card{background:var(--card);border:1px solid var(--line);border-radius:12px;padding:14px 16px}
.card.alert{border-color:var(--bad);box-shadow:0 0 0 2px rgba(239,68,68,.35)}
.row{display:flex;justify-content:space-between;gap:8px;align-items:center}
.badge{font-size:12px;padding:2px 8px;border-radius:99px;background:#334155}
.badge.fire,.badge.gas-leak{background:var(--bad)}.badge.normal{background:#14532d}
.vals{display:grid;grid-template-columns:repeat(3,1fr);gap:8px;margin:10px 0}
.val{background:#0b1220;border-radius:8px;padding:6px 8px}.val b{display:block;font-size:20px}.val.hot b{color:var(--bad)}
.act{display:grid;grid-template-columns:64px 1fr;gap:10px;align-items:center;padding:8px 0;border-top:1px solid var(--line)}
.relay{width:56px;height:30px;border-radius:6px;border:2px solid var(--mute);display:flex;align-items:center;justify-content:center;font-weight:700;font-size:12px}
.relay.on{border-color:var(--ok);background:rgba(34,197,94,.18);color:var(--ok)}
.servo{width:56px;height:56px;border-radius:50%;border:2px solid var(--mute);position:relative}
.servo i{position:absolute;left:50%;top:50%;width:24px;height:3px;background:var(--acc);transform-origin:0 50%;border-radius:2px;transition:transform .6s}
.servo.on{border-color:var(--warn)}.servo span{position:absolute;bottom:-2px;width:100%;text-align:center;font-size:11px}
.small{font-size:12px}.plan{background:rgba(239,68,68,.12);border:1px solid var(--bad);border-radius:8px;padding:8px 10px;margin-top:8px}
.plan ul{margin:4px 0 0;padding-left:18px}.plan li.done{color:var(--ok)}
.events{max-height:320px;overflow:auto;font-family:ui-monospace,Consolas,monospace;font-size:13px}
.events div{padding:2px 0;border-bottom:1px dashed #1f2a3d}.ev-alert{color:#fca5a5}.ev-action{color:#86efac}.ev-warn{color:#fcd34d}
</style></head><body>
<header><h1>Smart Building Emergency : Edge d'étage et actionneurs</h1>
<span class="mute" id="meta">connexion...</span><span id="prog"></span></header>
<main><section class="rooms" id="rooms"></section>
<section class="card"><div class="row"><h3 style="margin:0">Journal</h3><span class="mute small">relais K1 = sirène,
K2 = ventilation ; servo S1 = vanne de gaz, S2 = porte de secours</span></div><div class="events" id="events"></div></section></main>
<script>
const U={GAS:"ppm",SMOKE:"ppm",TEMPERATURE:"°C"};
function esc(s){return String(s??"").replace(/[&<>"]/g,c=>({"&":"&amp;","<":"&lt;",">":"&gt;",'"':"&quot;"}[c]))}
function act(a){
 const dev=a.kind==="relais"
  ?`<div class="relay ${a.state==="ON"?"on":""}">${a.channel} ${a.state==="ON"?"ON":"OFF"}</div>`
  :`<div class="servo ${a.angle>0?"on":""}"><i style="transform:rotate(${-a.angle}deg)"></i><span>${a.channel} ${a.angle}°</span></div>`;
 return `<div class="act">${dev}<div><b>${esc(a.label)}</b> : ${esc(a.state)}<div class="mute small">${esc(a.description)}
 ${a.at?" | "+esc(a.origin)+" à "+esc(a.at):""}</div></div></div>`}
function room(r,th){
 const v=t=>{const x=r.values[t];const hot=x!==undefined&&x>th[t];return `<div class="val ${hot?"hot":""}"><span class="mute small">${t}</span><b>${x??"-"}</b><span class="mute small">${U[t]}</span></div>`};
 const plan=r.alert?`<div class="plan"><b>${esc(r.alertLabel)} : plan d'urgence</b><ul>${r.plan.map(p=>`<li class="${p.done?"done":""}">${p.done?"&#10004;":"&#8230;"} ${esc(p.description)}</li>`).join("")}</ul></div>`:"";
 return `<div class="card ${r.alert?"alert":""}"><div class="row"><h3 style="margin:0">Salle ${esc(r.room)}</h3>
 <span class="badge ${esc(r.scenario)}">${esc(r.scenario)}</span></div>
 <div class="mute small">Edge ${esc(r.edgeId||"non déclaré")} | compte MQTT ${esc(r.account||"-")} ${r.connected?"(connecté)":"(déconnecté)"}</div>
 <div class="vals">${v("GAS")}${v("SMOKE")}${v("TEMPERATURE")}</div>${plan}${r.actuators.map(act).join("")}</div>`}
async function tick(){
 try{const s=await (await fetch("state.json",{cache:"no-store"})).json();
  document.getElementById("meta").textContent=`${s.building} | cycle ${s.step} | mis à jour ${s.updated}`;
  const p=s.program;document.getElementById("prog").innerHTML=p?`<span class="badge">fichier ${esc(p.file)} : ${esc(p.phase||"")}${p.remainingSeconds!=null?" ("+p.remainingSeconds+" s)":""}</span>`:"";
  document.getElementById("rooms").innerHTML=s.rooms.map(r=>room(r,s.thresholds)).join("");
  document.getElementById("events").innerHTML=s.events.map(e=>`<div class="ev-${e.level}">${esc(e.at)} ${e.room?"[salle "+esc(e.room)+"] ":""}${esc(e.text)}</div>`).join("");
 }catch(e){document.getElementById("meta").textContent="simulateur arrêté ?"}}
tick();setInterval(tick,1000);
</script></body></html>
"""


def start_dashboard(sim, host, port):
    """Sert le tableau de bord (/) et l'état (/state.json) dans un thread ; renvoie le serveur ou None."""

    class Handler(BaseHTTPRequestHandler):
        def do_GET(self):
            path = self.path.split("?")[0]
            if path in ("/", "/index.html"):
                body, kind = DASHBOARD_HTML.encode("utf-8"), "text/html; charset=utf-8"
            elif path == "/state.json":
                body, kind = json.dumps(sim.snapshot(), ensure_ascii=False).encode("utf-8"), "application/json"
            else:
                self.send_error(404)
                return
            self.send_response(200)
            self.send_header("Content-Type", kind)
            self.send_header("Cache-Control", "no-store")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

        def log_message(self, *args):  # pas de journal HTTP dans la console de démonstration
            pass

    try:
        server = ThreadingHTTPServer((host, port), Handler)
    except OSError as error:
        print(f"Tableau de bord indisponible sur {host}:{port} ({error}) : le simulateur continue sans.")
        return None
    threading.Thread(target=server.serve_forever, daemon=True).start()
    shown = "localhost" if host in ("127.0.0.1", "0.0.0.0") else host
    print(f"Tableau de bord des actionneurs : http://{shown}:{port}")
    return server


# ---------- Clients MQTT ----------

class EdgeLink:
    """Une connexion MQTT (un compte) qui publie les mesures de ses salles et reçoit leurs commandes."""

    def __init__(self, sim, account, password, rooms, client_id=None):
        self.sim = sim
        self.account = account
        self.password = password
        self.rooms = rooms
        self.client_id = client_id or f"sbe-sim-{account}-{random.randint(1000, 9999)}"
        self.client = None
        self.connected = threading.Event()
        self.connack = None
        self.dropped = 0

    def topic(self, room, suffix):
        return f"smartbuilding/{self.sim.building}/{room}/{suffix}"

    def on_connect(self, client, userdata, flags, reason_code, properties):
        self.connack = reason_code
        if not reason_code.is_failure:
            for room in self.rooms:
                client.subscribe(self.topic(room, "cmd"), qos=1)
            self.sim.connected[self.account] = True
        self.connected.set()

    def on_disconnect(self, client, userdata, flags, reason_code, properties):
        self.sim.connected[self.account] = False

    def on_message(self, client, userdata, msg):
        parts = msg.topic.split("/")
        try:
            room = parts[2]
            command = json.loads(msg.payload.decode("utf-8"))
            actuator, action = command["actuator"], command["action"]
        except (IndexError, KeyError, ValueError, TypeError, AttributeError):
            self.sim.log(f"commande illisible sur {msg.topic} : {msg.payload!r}", level="warn")
            return
        origin = "backend : réaction à l'incident" if command.get("incidentId") else "backend : commande manuelle"
        confirmation = self.sim.apply_command(room, actuator, action, origin)
        if confirmation:
            client.publish(self.topic(room, "actuator"), json.dumps(confirmation), qos=1)

    def connect(self, args):
        client = mqtt.Client(mqtt.CallbackAPIVersion.VERSION2, client_id=self.client_id)
        client.on_connect = self.on_connect
        client.on_disconnect = self.on_disconnect
        client.on_message = self.on_message
        client.username_pw_set(self.account, self.password)
        client.reconnect_delay_set(1, 10)
        if args.tls:
            if not Path(args.cafile).exists():
                sys.exit(f"Certificat CA introuvable : {args.cafile}\n"
                         "Vérifie infra/mqtt/certs/ca.pem ou indique --cafile.")
            client.tls_set(ca_certs=args.cafile, cert_reqs=ssl.CERT_REQUIRED, tls_version=ssl.PROTOCOL_TLS_CLIENT)
        try:
            client.connect(args.host, args.port, keepalive=60)
        except ssl.SSLCertVerificationError as error:
            sys.exit(f"Certificat du broker refusé : {error.verify_message}.\nVérifie --cafile et le nom {args.host}.")
        except ssl.SSLError as error:
            sys.exit(f"Échec TLS avec {args.host}:{args.port} : {error}.\n"
                     "Vérifie que le port utilisé est bien le port TLS 8883.")
        except OSError as error:
            sys.exit(f"Impossible de joindre le broker {args.host}:{args.port} : {error}.\n"
                     "Vérifie que HiveMQ fonctionne.")
        client.loop_start()
        if not self.connected.wait(15):
            client.loop_stop()
            sys.exit(f"Pas de réponse du broker {args.host}:{args.port} pour {self.account} "
                     "(port TLS sans --tls ?).")
        if self.connack.is_failure:
            client.loop_stop()
            if str(self.connack) in ("Bad user name or password", "Not authorized"):
                sys.exit(f"Authentification refusée pour {self.account} : vérifie "
                         f"{ACCOUNT_PASSWORD_ENV.get(self.account)} dans .env et régénère credentials.xml "
                         "(python infra/mqtt/gen_credentials.py).")
            sys.exit(f"Connexion refusée par le broker pour {self.account} : {self.connack}")
        self.client = client

    def publish(self, room, suffix, message):
        info = self.client.publish(self.topic(room, suffix), json.dumps(message), qos=1)
        if info.rc != mqtt.MQTT_ERR_SUCCESS:
            self.dropped += 1
            if self.dropped in (1, 10) or self.dropped % 100 == 0:
                self.sim.log(f"{self.account} déconnecté : {self.dropped} message(s) non envoyé(s), "
                             "reconnexion automatique...", level="warn")
            return False
        return True

    def close(self):
        if self.client is not None:
            for action in (self.client.disconnect, self.client.loop_stop):
                try:
                    action()
                except Exception:
                    pass


def plan_links(args, rooms, environ=None):
    """
    Choisit les comptes MQTT : [(compte, mot de passe, [salles])].
    --edges : un compte pi-etage-N par étage dont le mot de passe est connu, sbe-device pour le reste.
    Sinon : le compte --username (sbe-device par défaut) pour toutes les salles.
    """
    environ = os.environ if environ is None else environ
    if args.edges:
        links, rest = [], []
        for room in rooms:
            account = ROOM_EDGE.get(room)
            password = environ.get(EDGES[account][1]) if account else None
            if account and password:
                links.append((account, password, [room]))
            else:
                rest.append(room)
        if rest:
            password = environ.get("MQTT_DEVICE_PASSWORD")
            if not password:
                sys.exit(f"Pas de mot de passe pour les salles {', '.join(rest)} : MQTT_PI_ETAGE_N_PASSWORD "
                         "ou MQTT_DEVICE_PASSWORD manquant dans .env.")
            print(f"Compte Edge indisponible pour {', '.join(rest)} : publication avec {DEVICE_ACCOUNT}.")
            links.append((DEVICE_ACCOUNT, password, rest))
        return links

    account = args.username or DEVICE_ACCOUNT
    if account not in ACCOUNT_PASSWORD_ENV:
        sys.exit(f"Compte MQTT non pris en charge : {account} (comptes : {', '.join(ACCOUNT_PASSWORD_ENV)}).")
    if account in EDGES and rooms != [EDGES[account][0]]:
        sys.exit(f"Le compte {account} est limité à la salle {EDGES[account][0]} : "
                 f"utilise --rooms {EDGES[account][0]}.")
    password = args.password or environ.get(ACCOUNT_PASSWORD_ENV[account])
    if not password:
        sys.exit(f"Mot de passe MQTT absent : vérifie {ACCOUNT_PASSWORD_ENV[account]} dans le fichier .env.")
    return [(account, password, rooms)]


def parse_args(argv=None):
    parser = argparse.ArgumentParser(description="Simulateur des 3 Edge d'étage (capteurs et actionneurs)")
    parser.add_argument("--host", default="mqtt.smartbuilding.local", help="adresse du broker")
    parser.add_argument("--port", type=int, default=None, help="port du broker (8883 avec --tls, 1883 sinon)")
    parser.add_argument("--username", default=None, help=f"compte MQTT unique (défaut : {DEVICE_ACCOUNT})")
    parser.add_argument("--password", default=None, help="mot de passe (défaut : variable du compte dans .env)")
    parser.add_argument("--edges", action="store_true",
                        help="un compte MQTT par étage (pi-etage-1/2/3), comme les 3 Raspberry Pi")
    parser.add_argument("--client-id", default=None, help="identifiant MQTT (compte unique seulement)")
    parser.add_argument("--edge-id", default=None,
                        help="edgeId des messages (défaut : pi-etage-N de la salle ; 'none' pour l'omettre)")
    parser.add_argument("--tls", action="store_true", help="connexion chiffrée MQTTS")
    parser.add_argument("--cafile", default=str(DEFAULT_CAFILE), help="certificat CA du broker")
    parser.add_argument("--building", default=DEFAULT_BUILDING, help=f"bâtiment (défaut : {DEFAULT_BUILDING})")
    parser.add_argument("--rooms", default=DEFAULT_ROOMS,
                        help=f"salles séparées par des virgules (défaut : {DEFAULT_ROOMS})")
    parser.add_argument("--scenario", choices=SCENARIOS, default="normal", help="scénario de la première salle")
    parser.add_argument("--floors", default="", help="scénario par salle, ex. 201=fire,301=gas-leak")
    parser.add_argument("--watch", nargs="?", const=str(DEFAULT_WATCH_DIR), default=None, metavar="DOSSIER",
                        help="joue chaque nouveau fichier .json/.csv déposé dans ce dossier "
                             "(défaut : iot/simulator/scenarios/inbox)")
    parser.add_argument("--watch-existing", action="store_true", help="joue aussi les fichiers déjà présents")
    parser.add_argument("--interval", type=float, default=2.0, help="secondes entre deux cycles")
    parser.add_argument("--count", type=int, default=0, help="nombre de cycles (0 = sans limite)")
    parser.add_argument("--failsafe-delay", type=float, default=10.0,
                        help="secondes d'alerte sans commande du backend avant le réflexe local")
    parser.add_argument("--no-failsafe", action="store_true", help="n'applique jamais le plan d'urgence localement")
    parser.add_argument("--dashboard", type=int, default=8090, metavar="PORT",
                        help="port du tableau de bord des actionneurs (0 : désactivé)")
    parser.add_argument("--dashboard-host", default="127.0.0.1",
                        help="adresse d'écoute du tableau de bord (0.0.0.0 pour le réseau local)")
    parser.add_argument("--gpio", action="store_true", help="pilote un vrai relais et des servos (gpiozero)")
    parser.add_argument("--gpio-room", default=None, help="salle pilotée par le GPIO (défaut : la première)")
    parser.add_argument("--quiet", action="store_true", help="n'affiche pas les mesures de chaque cycle")
    args = parser.parse_args(argv)
    if args.port is None:
        args.port = 8883 if args.tls else 1883
    if args.interval <= 0:
        parser.error("--interval doit être strictement positif")
    if args.count < 0:
        parser.error("--count ne peut pas être négatif")
    return args


def main(argv=None):
    for stream in (sys.stdout, sys.stderr):
        try:
            stream.reconfigure(errors="replace")
        except AttributeError:
            pass
    load_env_file(REPO_ROOT / ".env")
    args = parse_args(argv)
    if mqtt is None:
        sys.exit("paho-mqtt absent : pip install -r iot/simulator/requirements.txt")

    rooms = [r for r in (normalize_room(x) for x in args.rooms.split(",") if x.strip()) if r]
    if not rooms:
        sys.exit("Erreur : il faut au moins une salle dans --rooms.")
    try:
        floors = parse_floors(args.floors, rooms)
    except ValueError as error:
        sys.exit(str(error))

    if args.edge_id and args.edge_id.lower() == "none":
        edge_ids = {}
    elif args.edge_id:
        edge_ids = {room: args.edge_id for room in rooms}
    else:
        edge_ids = {room: ROOM_EDGE.get(room) for room in rooms}

    gpio = None
    if args.gpio:
        try:
            gpio = GpioActuators(normalize_room(args.gpio_room) if args.gpio_room else rooms[0])
            print(f"GPIO actif pour la salle {gpio.room} (relais GPIO17/27, servos GPIO18/13).")
        except Exception as error:  # gpiozero absent ou pas de Raspberry Pi
            print(f"GPIO indisponible ({error}) : actionneurs simulés seulement.")

    sim = Simulation(args.building, rooms, edge_ids, args.failsafe_delay, args.interval, gpio=gpio)
    sim.set_scenario(rooms[0], args.scenario)
    for room, scenario in floors.items():
        sim.set_scenario(room, scenario)

    # Avant les connexions : un fichier déposé pendant le démarrage est bien joué.
    watcher = FolderWatcher(args.watch, include_existing=args.watch_existing) if args.watch else None

    links, room_link = [], {}
    for account, password, link_rooms in plan_links(args, rooms):
        link = EdgeLink(sim, account, password, link_rooms,
                        args.client_id if len(rooms) == len(link_rooms) else None)
        link.connect(args)
        links.append(link)
        for room in link_rooms:
            room_link[room] = link
            sim.rooms[room].account = account

    mode = "TLS" if args.tls else "sans chiffrement"
    print(f"Connecté à {args.host}:{args.port} ({mode}), bâtiment {args.building} : "
          + ", ".join(f"salle {r} via {room_link[r].account} (edgeId {edge_ids.get(r) or 'aucun'})" for r in rooms))

    if args.dashboard:
        start_dashboard(sim, args.dashboard_host, args.dashboard)
    if watcher is not None:
        print(f"Dossier surveillé : {watcher.directory} (dépose un fichier .json ou .csv pour lancer un scénario)")

    failsafe = not args.no_failsafe
    try:
        while args.count == 0 or sim.step < args.count:
            confirmations = []
            if watcher is not None:
                for path in watcher.poll():
                    try:
                        confirmations += sim.start_program(load_program(path, rooms, args.interval))
                    except (ValueError, OSError) as error:
                        sim.log(f"fichier ignoré : {error}", level="warn")
            confirmations += sim.tick_program()
            for room, confirmation in confirmations:
                room_link[room].publish(room, "actuator", confirmation)

            now_ms = int(time.time() * 1000)
            for room in rooms:
                link = room_link[room]
                for sensor_type in SENSOR_TYPES:
                    value = sim.next_value(room, sensor_type)
                    link.publish(room, sensor_type,
                                 build_message(sensor_type, room, value, edge_ids.get(room), now_ms))
                for actuator, action in sim.evaluate(room, failsafe):
                    confirmation = sim.apply_command(room, actuator, action, "réflexe local de l'Edge (backend muet)")
                    if confirmation:
                        link.publish(room, "actuator", confirmation)
                if not args.quiet:
                    s = sim.rooms[room]
                    acts = " ".join(f"{HARDWARE[a]['channel']}={info['state']}" for a, info in s.actuators.items())
                    print(f"  {args.building}/{room} [{s.edge_id or '-'}] {s.scenario:<8} "
                          f"GAS {s.values['GAS']:7.1f}  SMOKE {s.values['SMOKE']:6.1f}  "
                          f"TEMP {s.values['TEMPERATURE']:5.1f}  | {acts}"
                          + (f"  <== {ALERT_LABELS[s.alert]}" if s.alert else ""), flush=True)
            sim.step += 1
            if not args.quiet:
                print(f"Cycle {sim.step} envoyé.", flush=True)
            if args.count == 0 or sim.step < args.count:
                time.sleep(args.interval)
    except KeyboardInterrupt:
        print("\nArrêt demandé.")
    finally:
        for link in links:
            link.close()


if __name__ == "__main__":
    main()
