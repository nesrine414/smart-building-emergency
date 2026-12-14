#!/usr/bin/env bash
# Installation du Raspberry Pi « sbe-ml-edge » (score de risque ML en bordure). À lancer SUR le Pi :
#
#     cd ~/smart-building-emergency/iot/edge-pi && bash install.sh
#
# Prérequis : Docker (curl -fsSL https://get.docker.com | sh ; sudo usermod -aG docker $USER),
# le dépôt cloné, .env.edge rempli, la CA du broker et le dataset copiés depuis le PC :
#     scp infra/mqtt/certs-serveur/ca.pem  <pi>:~/smart-building-emergency/infra/mqtt/certs-serveur/
#     scp iot/mlops/data/smoke_detection_iot.csv <pi>:~/smart-building-emergency/iot/mlops/data/
# Idempotent : relancer le script ne réentraîne pas un modèle déjà présent (--retrain pour forcer).
set -euo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$HERE"
RETRAIN=0
[[ "${1:-}" == "--retrain" ]] && RETRAIN=1

die() { echo "ERREUR : $*" >&2; exit 1; }
SBE_UID="$(id -u)"; SBE_GID="$(id -g)"; export SBE_UID SBE_GID
dc() { docker compose -f docker-compose.edge.yml --env-file .env.edge "$@"; }

command -v docker >/dev/null || die "Docker absent : curl -fsSL https://get.docker.com | sh"
docker info >/dev/null 2>&1 || die "Docker inaccessible : sudo usermod -aG docker $USER puis reconnecte-toi"
[[ -f .env.edge ]] || { cp env.edge.example .env.edge; die ".env.edge créé : renseigne MQTT_ML_PASSWORD puis relance"; }
# shellcheck disable=SC1091
set -a; . ./.env.edge; set +a
[[ -n "${MQTT_ML_PASSWORD:-}" ]] || die "MQTT_ML_PASSWORD vide dans .env.edge"
CA="${SBE_CA_FILE:-../../infra/mqtt/certs-serveur/ca.pem}"
[[ -f "$CA" ]] || die "CA du broker absente : $CA (copie-la depuis le PC, voir en-tête du script)"
openssl x509 -in "$CA" -noout -subject >/dev/null 2>&1 || die "$CA n'est pas un certificat PEM"

echo "1/4 Image sbe-ml ($(uname -m))"
dc build sbe-ml-edge

echo "2/4 Modèle"
# Dossier ./models propre au Pi (ignoré par Git) : iot/mlops/models/registry.json est suivi et désigne
# une version dont le .joblib n'existe pas dans un clone neuf ; entraîner là salirait le dépôt du Pi.
mkdir -p models
current_model() {
  [[ -f models/registry.json ]] || return 1
  local v; v="$(sed -n 's/^ *"current": *\([0-9][0-9]*\).*/\1/p' models/registry.json | head -1)"
  [[ -n "$v" && -s "models/model-v$v.joblib" ]]
}
if [[ "$RETRAIN" == 1 ]] || ! current_model; then
  [[ -f ../mlops/data/smoke_detection_iot.csv ]] || die "dataset absent : iot/mlops/data/smoke_detection_iot.csv"
  dc run --rm --no-deps sbe-ml-edge python train.py --notes "entraîné sur le Raspberry Pi sbe-ml-edge"
  current_model || die "entraînement terminé sans version promue dans models/registry.json"
else
  echo "  modèle déjà présent (iot/edge-pi/models) : --retrain pour réentraîner"
fi

echo "3/4 Connexion au broker ${MQTT_HOST}:${MQTT_PORT:-8883} (TLS)"
timeout 10 openssl s_client -connect "${MQTT_HOST}:${MQTT_PORT:-8883}" -CAfile "$CA" -verify_return_error \
  </dev/null >/dev/null 2>&1 && echo "  TLS OK" || echo "  ATTENTION : TLS vers le broker en échec (réseau, nom ou CA)"

echo "4/4 Démarrage"
dc up -d sbe-ml-edge
sudo systemctl enable docker >/dev/null 2>&1 || true
echo "Fait. Suivi : bash check.sh   |   journaux : docker logs -f sbe-ml-edge"
