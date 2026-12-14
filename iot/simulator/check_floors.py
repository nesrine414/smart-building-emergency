"""
Contrôle rapide : messages reçus par étage (Multi-Edge, identifiants harmonisés building-1 / 101, 201, 301).

Deux sources possibles :

  --mongo  (défaut, sur le serveur) : ce qui est réellement ENREGISTRÉ dans smartbuilding.readings,
           par étage, type de capteur et edgeId, sur les N dernières minutes ; signale tout reste de
           l'ancien identifiant bld-01 / room-*. Passe par « docker exec <conteneur> mongosh » :
           aucune dépendance Python, le mot de passe ne figure pas dans la ligne de commande.

  --mqtt   (n'importe où) : ce qui CIRCULE sur le broker pendant N secondes (compte sbe-ml par défaut ;
           avec sbe-backend, les scores RISK et les confirmations d'actionneurs sont aussi comptés).

Exemples :
    python iot/simulator/check_floors.py                       # Mongo, 10 dernières minutes
    python iot/simulator/check_floors.py --minutes 60
    python iot/simulator/check_floors.py --mqtt --tls --host mqtt.sbe-team.me \
        --cafile infra/mqtt/certs-serveur/ca.pem --seconds 30

Code de sortie : 0 si chaque étage attendu a reçu des mesures de son Edge et qu'aucune mesure récente
n'utilise l'ancien identifiant, 1 sinon (utilisable dans une checklist).
"""

import argparse
import json
import os
import shutil
import ssl
import subprocess
import sys
import threading
import time
from collections import defaultdict
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[2]
BUILDING = "building-1"
FLOORS = {"101": ("Étage 1", "pi-etage-1"), "201": ("Étage 2", "pi-etage-2"), "301": ("Étage 3", "pi-etage-3")}
MEASUREMENTS = ("GAS", "SMOKE", "TEMPERATURE", "HUMIDITY", "MOTION")

MONGO_SCRIPT = r"""
const user = process.env.SBE_MONGO_USER, pwd = process.env.SBE_MONGO_PASSWORD;
const uri = user ? `mongodb://${encodeURIComponent(user)}:${encodeURIComponent(pwd)}@localhost:27017/?authSource=admin`
                 : "mongodb://localhost:27017/";
const d = new Mongo(uri).getDB("smartbuilding");
const since = Date.now() - Number(process.env.SBE_MINUTES) * 60000;
const legacy = {$or: [{buildingId: "bld-01"}, {roomId: {$regex: "^room-"}}]};
const rows = d.readings.aggregate([
  {$match: {timestamp: {$gte: since}}},
  {$group: {_id: {b: "$buildingId", r: "$roomId", e: "$edgeId", t: "$type"}, n: {$sum: 1}, last: {$max: "$timestamp"}}}
]).toArray().map(x => ({building: x._id.b, room: x._id.r, edgeId: x._id.e ?? null, type: x._id.t, count: x.n, last: x.last}));
print(JSON.stringify({rows, now: Date.now(), total: d.readings.estimatedDocumentCount(),
  legacyAll: d.readings.countDocuments(legacy),
  legacyRecent: d.readings.countDocuments({$and: [legacy, {timestamp: {$gte: since}}]})}));
"""


def load_env_file(path):
    if not path.exists():
        return
    for raw in path.read_text(encoding="utf-8").splitlines():
        line = raw.strip()
        if line and not line.startswith("#") and "=" in line:
            key, value = line.split("=", 1)
            os.environ.setdefault(key.strip(), value.strip().strip("\"'"))


def summarize(rows, now_ms):
    """rows : [{building, room, edgeId, type, count, last}] -> (lignes de rapport, problèmes)."""
    per_floor = defaultdict(lambda: {"types": defaultdict(int), "edges": defaultdict(int), "last": 0})
    others = defaultdict(int)
    for row in rows:
        if row["building"] == BUILDING and row["room"] in FLOORS:
            floor = per_floor[row["room"]]
            floor["types"][row["type"]] += row["count"]
            floor["edges"][row["edgeId"] or "(source non déclarée)"] += row["count"]
            floor["last"] = max(floor["last"], row.get("last") or 0)
        else:
            others[f"{row['building']}/{row['room']}"] += row["count"]

    lines, problems = [], []
    for room, (label, edge) in FLOORS.items():
        floor = per_floor.get(room)
        if not floor:
            lines.append(f"{label}  {BUILDING}/{room}  AUCUN MESSAGE")
            problems.append(f"{label} ({room}) : aucun message")
            continue
        measures = sum(floor["types"][t] for t in MEASUREMENTS)
        age = f"{(now_ms - floor['last']) / 1000:.0f} s" if floor["last"] else "?"
        types = " ".join(f"{t}={floor['types'][t]}" for t in (*MEASUREMENTS, "RISK") if floor["types"].get(t))
        edges = ", ".join(f"{e}={n}" for e, n in sorted(floor["edges"].items()))
        lines.append(f"{label}  {BUILDING}/{room}  {measures} mesures, dernière il y a {age}")
        lines.append(f"          types : {types}")
        lines.append(f"          edgeId : {edges}")
        if not measures:
            problems.append(f"{label} ({room}) : aucune mesure de capteur")
        elif edge not in floor["edges"]:
            problems.append(f"{label} ({room}) : aucune mesure de son Edge {edge}")
    for where, count in sorted(others.items()):
        lines.append(f"Autre emplacement {where} : {count} message(s)")
    return lines, problems


def run_mongo(args):
    docker = shutil.which("docker")
    if not docker:
        sys.exit("docker introuvable : le mode --mongo se lance sur la machine qui héberge MongoDB.")
    env = dict(os.environ, SBE_MONGO_USER=os.environ.get("MONGO_ROOT_USER", ""),
               SBE_MONGO_PASSWORD=os.environ.get("MONGO_ROOT_PASSWORD", ""), SBE_MINUTES=str(args.minutes))
    command = [docker, "exec", "-e", "SBE_MONGO_USER", "-e", "SBE_MONGO_PASSWORD", "-e", "SBE_MINUTES",
               args.container, "mongosh", "--quiet", "--nodb", "--eval", MONGO_SCRIPT]
    result = subprocess.run(command, env=env, capture_output=True, text=True, encoding="utf-8", timeout=60)
    if result.returncode != 0:
        sys.exit(f"mongosh en échec ({result.returncode}) : {result.stderr.strip() or result.stdout.strip()}")
    data = json.loads(result.stdout.strip().splitlines()[-1])
    print(f"MongoDB smartbuilding.readings : {data['total']} documents, {args.minutes} dernière(s) minute(s) :")
    lines, problems = summarize(data["rows"], data["now"])
    print("\n".join(lines))
    print(f"Ancien identifiant bld-01 / room-* : {data['legacyRecent']} récent(s), {data['legacyAll']} au total")
    if data["legacyRecent"]:
        problems.append(f"{data['legacyRecent']} mesure(s) récente(s) avec l'ancien identifiant bld-01/room-*")
    return problems


def run_mqtt(args):
    try:
        import paho.mqtt.client as mqtt
    except ImportError:
        sys.exit("paho-mqtt absent : pip install -r iot/simulator/requirements.txt")
    variable = {"sbe-ml": "MQTT_ML_PASSWORD", "sbe-backend": "MQTT_BACKEND_PASSWORD"}.get(args.username)
    password = args.password or (os.environ.get(variable) if variable else None)
    counts = defaultdict(lambda: {"n": 0, "last": 0})
    lock = threading.Lock()
    ready = threading.Event()

    def on_connect(client, userdata, flags, reason_code, properties):
        if reason_code.is_failure:
            print(f"Connexion refusée : {reason_code}")
        elif args.username == "sbe-backend":
            client.subscribe("smartbuilding/#", qos=0)
        else:
            for t in MEASUREMENTS:
                client.subscribe(f"smartbuilding/+/+/{t}", qos=0)
        ready.set()

    def on_message(client, userdata, msg):
        parts = msg.topic.split("/")
        if len(parts) != 4:
            return
        try:
            edge = json.loads(msg.payload).get("edgeId")
        except (ValueError, AttributeError):
            edge = None
        with lock:
            entry = counts[(parts[1], parts[2], edge, parts[3])]
            entry["n"] += 1
            entry["last"] = int(time.time() * 1000)

    client = mqtt.Client(mqtt.CallbackAPIVersion.VERSION2, client_id=f"sbe-check-floors-{os.getpid()}")
    client.on_connect, client.on_message = on_connect, on_message
    if password:
        client.username_pw_set(args.username, password)
    if args.tls:
        client.tls_set(ca_certs=args.cafile, cert_reqs=ssl.CERT_REQUIRED)
    client.connect(args.host, args.port or (8883 if args.tls else 1883), keepalive=30)
    client.loop_start()
    if not ready.wait(15):
        sys.exit("Pas de réponse du broker.")
    print(f"Écoute de {args.host} pendant {args.seconds} s (compte {args.username})...")
    time.sleep(args.seconds)
    client.disconnect()
    client.loop_stop()
    rows = [{"building": b, "room": r, "edgeId": e, "type": t, "count": v["n"], "last": v["last"]}
            for (b, r, e, t), v in counts.items()]
    lines, problems = summarize(rows, int(time.time() * 1000))
    print("\n".join(lines))
    legacy = sum(row["count"] for row in rows if row["building"] == "bld-01" or row["room"].startswith("room-"))
    if legacy:
        problems.append(f"{legacy} message(s) avec l'ancien identifiant bld-01/room-*")
    return problems


def main(argv=None):
    for stream in (sys.stdout, sys.stderr):
        try:
            stream.reconfigure(errors="replace")
        except AttributeError:
            pass
    load_env_file(REPO_ROOT / ".env")
    parser = argparse.ArgumentParser(description="Messages reçus par étage (Multi-Edge)")
    parser.add_argument("--mqtt", action="store_true", help="compte les messages sur le broker au lieu de MongoDB")
    parser.add_argument("--minutes", type=int, default=10, help="fenêtre MongoDB en minutes (défaut : 10)")
    parser.add_argument("--container", default="smart-building-mongodb", help="conteneur MongoDB")
    parser.add_argument("--seconds", type=int, default=30, help="durée d'écoute MQTT (défaut : 30)")
    parser.add_argument("--host", default="localhost")
    parser.add_argument("--port", type=int, default=None)
    parser.add_argument("--tls", action="store_true")
    parser.add_argument("--cafile", default=str(REPO_ROOT / "infra" / "mqtt" / "certs" / "ca.pem"))
    parser.add_argument("--username", default="sbe-ml", help="compte MQTT (sbe-ml ou sbe-backend)")
    parser.add_argument("--password", default=None)
    args = parser.parse_args(argv)
    problems = run_mqtt(args) if args.mqtt else run_mongo(args)
    if problems:
        print("\nÀ VÉRIFIER :")
        for problem in problems:
            print(f"  - {problem}")
        return 1
    print("\nOK : les 3 étages publient avec leur Edge, aucun ancien identifiant récent.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
