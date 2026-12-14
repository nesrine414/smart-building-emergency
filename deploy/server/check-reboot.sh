#!/usr/bin/env bash
# Contrôle après un Stop/Start de la VM AWS (feuille de route, Inès tâche 2) : tout doit être revenu
# SEUL, sans aucune commande manuelle. À lancer sur le serveur (utilisateur sbe), quelques minutes après
# le démarrage :
#
#     bash deploy/server/check-reboot.sh            # code 0 si tout est OK
#     WAIT=300 bash deploy/server/check-reboot.sh   # attend jusqu'à 5 min que les services soient sains
#
# Contrôles : Docker et WildFly actifs et lancés au démarrage, chaque conteneur « running » et
# « healthy » avec restart unless-stopped, ports internes sur 127.0.0.1 seulement, middleware HTTPS qui
# répond (API publique et IAM), broker TLS 8883 joignable.
set -uo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
ENV_FILE="${ENV_FILE:-/opt/sbe/.env}"
WAIT="${WAIT:-0}"
DOMAIN="$(grep -E '^PUBLIC_DOMAIN=' "$ENV_FILE" 2>/dev/null | cut -d= -f2- | tr -d '\r"' || true)"
DOMAIN="${DOMAIN:-sbe-team.me}"
FAIL=0
ok()  { printf '  [OK]    %s\n' "$*"; }
bad() { printf '  [ÉCHEC] %s\n' "$*"; FAIL=1; }

echo "== Démarrage de la machine : $(uptime -s 2>/dev/null || echo ?) ($(uptime -p 2>/dev/null || true))"

echo "== Services système"
for unit in docker wildfly; do
  systemctl is-enabled --quiet "$unit" 2>/dev/null && ok "$unit lancé au démarrage (enabled)" || bad "$unit n'est pas enabled"
  systemctl is-active --quiet "$unit" 2>/dev/null && ok "$unit actif" || bad "$unit inactif"
done
systemctl is-active --quiet nginx 2>/dev/null && bad "nginx actif (doit rester arrêté : WildFly seul sur 80/443)" || ok "nginx arrêté"

echo "== Conteneurs (bash deploy/compose.sh ps)"
deadline=$(( $(date +%s) + WAIT ))
mapfile -t CIDS < <(bash "$ROOT/deploy/compose.sh" ps -aq 2>/dev/null)
[[ ${#CIDS[@]} -gt 0 ]] || bad "aucun conteneur de la pile"
for cid in "${CIDS[@]}"; do
  while :; do
    read -r name state health policy < <(docker inspect -f '{{.Name}} {{.State.Status}} {{if .State.Health}}{{.State.Health.Status}}{{else}}-{{end}} {{.HostConfig.RestartPolicy.Name}}' "$cid")
    [[ "$state" == running && "$health" != starting && "$health" != unhealthy ]] && break
    (( $(date +%s) >= deadline )) && break
    sleep 5
  done
  name="${name#/}"
  [[ "$policy" == unless-stopped || "$policy" == always ]] || bad "$name : restart=$policy"
  if [[ "$state" == running && ( "$health" == healthy || "$health" == - ) ]]; then
    ok "$name : $state, santé $health, restart $policy"
  else
    bad "$name : $state, santé $health (docker logs --tail 50 $name)"
  fi
done

echo "== Ports publiés sur Internet (seul 8883 attendu côté Docker)"
while read -r line; do
  [[ -z "$line" ]] && continue
  case "$line" in
    *0.0.0.0:8883*|*\[::\]:8883*) ok "broker MQTT TLS : $line" ;;
    *0.0.0.0:*|*\[::\]:*) bad "port exposé : $line" ;;
  esac
done < <(docker ps --format '{{.Names}} {{.Ports}}' | tr ',' '\n')

echo "== Middleware (HTTPS)"
code() { curl -s -o /dev/null -m 15 -w '%{http_code}' "$1"; }
c=$(code "https://api.${DOMAIN}/api/push/public-key"); [[ "$c" == 200 ]] && ok "api.${DOMAIN} /api/push/public-key : 200" || bad "api.${DOMAIN} : HTTP $c"
c=$(code "https://api.${DOMAIN}/api/buildings"); [[ "$c" == 401 ]] && ok "api.${DOMAIN} /api/buildings protégé : 401" || bad "/api/buildings : HTTP $c (401 attendu)"
c=$(code "https://iam.${DOMAIN}/iam/api/oauth2/jwks"); [[ "$c" == 200 ]] && ok "iam.${DOMAIN} JWKS : 200" || bad "iam JWKS : HTTP $c"
c=$(code "https://www.${DOMAIN}/"); [[ "$c" == 200 ]] && ok "www.${DOMAIN} : 200" || bad "www : HTTP $c"

echo "== Services internes (boucle locale)"
if docker ps -a --format "{{.Names}}" | grep -qx smart-building-ollama; then
  curl -s -m 5 http://127.0.0.1:11434/api/tags >/dev/null && ok "Ollama 127.0.0.1:11434 répond" || bad "Ollama ne répond pas"
else
  echo "  [--]    Ollama non installé (profil « ollama », disque à agrandir)"
fi
curl -s -m 5 http://127.0.0.1:8888/api >/dev/null && ok "JupyterLab 127.0.0.1:8888 répond" || bad "JupyterLab ne répond pas"
timeout 5 bash -c 'exec 3<>/dev/tcp/127.0.0.1/8883' 2>/dev/null && ok "HiveMQ 8883 en écoute" || bad "HiveMQ 8883 fermé"

echo
if (( FAIL )); then echo "RÉSULTAT : ÉCHEC (voir deploy/DOCKER-PROD.md, section Dépannage)"; exit 1; fi
echo "RÉSULTAT : OK, tout est revenu seul après le redémarrage."
