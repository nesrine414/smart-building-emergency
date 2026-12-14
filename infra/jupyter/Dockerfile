# JupyterLab de la présentation MongoDB « style Databricks » (feuille de route, Nesrine tâche 4 / Inès tâche 2).
# Construit par docker-compose.prod.yml (service jupyter). Jamais exposé sur Internet : publié sur
# 127.0.0.1:8888, accès jury par Tailscale (sudo tailscale serve --bg 8888).
FROM quay.io/jupyter/base-notebook:python-3.12

COPY --chown=${NB_UID}:${NB_GID} requirements.txt /tmp/requirements.txt
RUN pip install --no-cache-dir -r /tmp/requirements.txt && rm /tmp/requirements.txt

# Notebooks du dépôt : copiés dans le volume de travail au démarrage s'ils n'y sont pas encore
# (les notebooks modifiés et leurs résultats restent dans le volume, jamais dans le dépôt du serveur).
COPY --chown=${NB_UID}:${NB_GID} notebooks/ /opt/sbe-notebooks/
COPY --chmod=0755 start-sbe.sh /usr/local/bin/start-sbe.sh

CMD ["/usr/local/bin/start-sbe.sh"]
