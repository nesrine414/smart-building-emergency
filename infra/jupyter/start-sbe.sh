#!/bin/bash
# Démarrage du JupyterLab SBE : refuse de démarrer sans jeton solide (un jeton vide désactiverait
# l'authentification), puis copie les notebooks du dépôt absents du volume de travail.
set -euo pipefail
if [[ ${#JUPYTER_TOKEN} -lt 16 ]]; then
  echo "JUPYTER_TOKEN absent ou trop court (16 caractères minimum) dans .env : JupyterLab ne démarre pas." >&2
  echo "Générer : python infra/mqtt/gen_credentials.py --init-env (après avoir ajouté JUPYTER_TOKEN= au .env)" >&2
  exit 1
fi
mkdir -p /home/jovyan/work/sbe
cp -rn /opt/sbe-notebooks/. /home/jovyan/work/sbe/ 2>/dev/null || true
exec start-notebook.py --ServerApp.root_dir=/home/jovyan/work "$@"
