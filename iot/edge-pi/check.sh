#!/usr/bin/env bash
# Contrôle rapide du Raspberry Pi sbe-ml-edge (checklist de la soutenance).
set -uo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")"
echo "== Conteneur";  docker ps --filter name=sbe-ml-edge --format '{{.Names}}  {{.Status}}' || true
echo "== Santé";      docker inspect -f '{{.State.Health.Status}}' sbe-ml-edge 2>/dev/null || echo "absent"
echo "== Redémarrage auto"; docker inspect -f '{{.HostConfig.RestartPolicy.Name}}' sbe-ml-edge 2>/dev/null
echo "== Derniers scores RISK publiés (par salle)"
docker logs --tail 200 sbe-ml-edge 2>&1 | grep " RISK " | awk '{last[$1]=$0} END {for (r in last) print last[r]}' | sort
echo "== Dernières erreurs"
docker logs --tail 200 sbe-ml-edge 2>&1 | grep -Ei "erreur|refus|impossible|déconnecté" | tail -5 || true
