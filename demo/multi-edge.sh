#!/usr/bin/env bash
# Démo Multi-Edge (feuille de route, Inès tâche 4), version Linux/macOS : voir multi-edge.ps1.
#   bash demo/multi-edge.sh [--local] [--demo-10min]
set -euo pipefail
. "$(dirname "${BASH_SOURCE[0]}")/_commun.sh"
[[ -f "$ENV_FILE" ]] || stop_demo "fichier .env absent ($ENV_FILE)"
host="$(env_value MQTT_BROKER_PUBLIC_HOST)"; ca="$ROOT/infra/mqtt/certs-serveur/ca.pem"; extra=()
for arg in "$@"; do
  case "$arg" in
    --local) host=localhost; ca="$ROOT/infra/mqtt/certs/ca.pem" ;;
    --demo-10min) mkdir -p "$ROOT/iot/simulator/scenarios/inbox"
                  cp "$ROOT/iot/simulator/scenarios/demo-10min.json" "$ROOT/iot/simulator/scenarios/inbox/"
                  extra+=(--watch-existing) ;;
    *) stop_demo "option inconnue : $arg" ;;
  esac
done
[[ -n "$host" ]] || stop_demo "MQTT_BROKER_PUBLIC_HOST vide dans .env"
[[ -f "$ca" ]] || stop_demo "certificat de la CA absent : $ca"
python="$(find_python)"
echo "3 Edge vers $host:8883 ; tableau de bord http://localhost:8090 ; Ctrl+C pour arrêter"
exec "$python" "$SIMULATOR" --tls --host "$host" --cafile "$ca" --edges \
  --watch "$ROOT/iot/simulator/scenarios/inbox" --interval 2 ${extra[@]+"${extra[@]}"}
