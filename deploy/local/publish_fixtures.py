"""Publie 3 mesures CONNUES (valeurs fixes) sur le broker LOCAL, comme un équipement (compte sbe-device, TLS).

Sert au test de bout en bout local (deploy/local/e2e-local.mjs) : contrairement au simulateur (valeurs
aléatoires), chaque mesure est identifiable dans MongoDB, l'API et le WebSocket par (capteur, valeur,
horodatage). Le mot de passe est lu dans le .env du dépôt et n'est jamais affiché.

Usage : py deploy/local/publish_fixtures.py <horodatage_ms>
Sortie : une ligne JSON par mesure publiée (topic, sensorId, value, timestamp).
"""
import json
import ssl
import sys
from pathlib import Path

import paho.mqtt.client as mqtt
from paho.mqtt.enums import CallbackAPIVersion

ROOT = Path(__file__).resolve().parents[2]
HOST, PORT = "mqtt.smartbuilding.local", 8883
CA = ROOT / "infra" / "mqtt" / "certs" / "ca.pem"


def device_password():
    for line in (ROOT / ".env").read_text(encoding="utf-8").splitlines():
        if line.startswith("MQTT_DEVICE_PASSWORD="):
            return line.split("=", 1)[1].strip().strip('"').strip("'")
    sys.exit("MQTT_DEVICE_PASSWORD absent du .env")


def main():
    base = int(sys.argv[1])
    fixtures = [
        ("smartbuilding/bld-01/room-101/GAS", {"sensorId": "gas-101", "type": "GAS", "value": 111.1, "unit": "ppm"}),
        ("smartbuilding/bld-01/room-102/TEMPERATURE",
         {"sensorId": "temp-102", "type": "TEMPERATURE", "value": 22.2, "unit": "C"}),
        ("smartbuilding/bld-01/room-201/SMOKE", {"sensorId": "smoke-201", "type": "SMOKE", "value": 33.3, "unit": "ppm"}),
    ]
    client = mqtt.Client(CallbackAPIVersion.VERSION2, client_id=f"e2e-fixtures-{base}", protocol=mqtt.MQTTv5)
    client.username_pw_set("sbe-device", device_password())
    client.tls_set(ca_certs=str(CA), cert_reqs=ssl.CERT_REQUIRED)
    client.connect(HOST, PORT, keepalive=30)
    client.loop_start()
    for i, (topic, body) in enumerate(fixtures):
        body = {**body, "timestamp": base + i}
        info = client.publish(topic, json.dumps(body), qos=1)
        info.wait_for_publish(10)
        if info.rc != mqtt.MQTT_ERR_SUCCESS:
            sys.exit(f"publication refusée sur {topic} (rc={info.rc})")
        print(json.dumps({"topic": topic, **body}), flush=True)
    client.loop_stop()
    client.disconnect()


if __name__ == "__main__":
    main()
