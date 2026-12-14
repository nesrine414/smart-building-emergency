#!/usr/bin/env bash
# Crée (ou met à jour) le compte MongoDB en LECTURE SEULE « bi_reader » utilisé par JupyterLab et le
# serveur MCP (feuille de route : Inès tâche 2, Nesrine tâches 3 et 4). Aucun droit d'écriture, base
# smartbuilding seulement. À lancer sur le serveur, utilisateur sbe :
#
#     bash deploy/server/create-bi-user.sh
#
# Lit MONGO_ROOT_USER / MONGO_ROOT_PASSWORD et MONGO_BI_PASSWORD dans /opt/sbe/.env (MONGO_BI_PASSWORD
# est généré et ajouté s'il manque), puis écrit MONGO_BI_URI dans ce même .env. Les mots de passe
# passent par l'environnement de « docker exec », jamais par la ligne de commande.
set -euo pipefail
ENV_FILE="${ENV_FILE:-/opt/sbe/.env}"
CONTAINER="${MONGO_CONTAINER:-smart-building-mongodb}"
die() { echo "ERREUR : $*" >&2; exit 1; }
[[ -f "$ENV_FILE" ]] || die "$ENV_FILE introuvable"
value() { grep -E "^$1=" "$ENV_FILE" | tail -n1 | cut -d= -f2- | tr -d '\r' | sed -e 's/^["'\'']//' -e 's/["'\'']$//'; }

SBE_MONGO_USER="$(value MONGO_ROOT_USER)"; SBE_MONGO_PASSWORD="$(value MONGO_ROOT_PASSWORD)"
[[ -n "$SBE_MONGO_USER" && -n "$SBE_MONGO_PASSWORD" ]] || die "MONGO_ROOT_USER / MONGO_ROOT_PASSWORD vides dans $ENV_FILE"
SBE_BI_PASSWORD="$(value MONGO_BI_PASSWORD || true)"
if [[ -z "$SBE_BI_PASSWORD" ]]; then
  # openssl : « tr </dev/urandom | head » meurt de SIGPIPE (code 141) avec set -o pipefail.
  SBE_BI_PASSWORD="$(openssl rand -hex 16)"
  printf '\nMONGO_BI_PASSWORD=%s\n' "$SBE_BI_PASSWORD" >>"$ENV_FILE"
  echo "MONGO_BI_PASSWORD généré dans $ENV_FILE"
fi
export SBE_MONGO_USER SBE_MONGO_PASSWORD SBE_BI_PASSWORD

docker exec -e SBE_MONGO_USER -e SBE_MONGO_PASSWORD -e SBE_BI_PASSWORD "$CONTAINER" mongosh --quiet --norc --nodb --eval '
const admin = new Mongo(`mongodb://${encodeURIComponent(process.env.SBE_MONGO_USER)}:${encodeURIComponent(process.env.SBE_MONGO_PASSWORD)}@localhost:27017/?authSource=admin`).getDB("admin");
const roles = [{role: "read", db: "smartbuilding"}];
if (admin.getUser("bi_reader")) { admin.updateUser("bi_reader", {pwd: process.env.SBE_BI_PASSWORD, roles}); print("bi_reader mis à jour (lecture seule sur smartbuilding)"); }
else { admin.createUser({user: "bi_reader", pwd: process.env.SBE_BI_PASSWORD, roles}); print("bi_reader créé (lecture seule sur smartbuilding)"); }'

URI="mongodb://bi_reader:${SBE_BI_PASSWORD}@mongodb:27017/smartbuilding?authSource=admin"
if grep -qE '^MONGO_BI_URI=' "$ENV_FILE"; then
  sed -i "s|^MONGO_BI_URI=.*|MONGO_BI_URI=${URI}|" "$ENV_FILE"
else
  printf 'MONGO_BI_URI=%s\n' "$URI" >>"$ENV_FILE"
fi
echo "MONGO_BI_URI écrit dans $ENV_FILE (hôte « mongodb » : réseau Docker interne)."
echo "Appliquer : bash deploy/compose.sh up -d jupyter"
