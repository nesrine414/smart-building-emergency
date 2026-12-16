# Infra Docker de production : démarrage, arrêt, dépannage

Feuille de route, Inès, tâche 2. Pile Docker du serveur AWS (Ubuntu 24.04), à côté de WildFly
(service systemd sur l'hôte, seul sur 80/443). Trois fichiers Compose, toujours ensemble :

```bash
bash deploy/compose.sh <commande>      # = docker compose -f docker-compose.yml -f docker-compose.secure.yml -f docker-compose.prod.yml
```

## 1. Ce qui tourne

| Service | Conteneur | Port publié | Rôle | Volume persistant |
| --- | --- | --- | --- | --- |
| `mongodb` | smart-building-mongodb | `127.0.0.1:27017` | base `smartbuilding` (compte obligatoire) | `mongodb_data` |
| `hivemq` | smart-building-hivemq | **`8883`** (seul port Docker public) | broker MQTT TLS + File RBAC | (fichiers du dépôt) |
| `nodered` | smart-building-nodered | `127.0.0.1:1880` | passerelles Edge de démonstration | `./nodered` |
| `sbe-ml` | smart-building-sbe-ml | aucun | score RISK continu (`edgeId` sbe-ml-cloud) | `./iot/mlops/models` |
| `ollama` | smart-building-ollama | `127.0.0.1:11434` | LLM de l'agent IA (WildFly le joint en local) | `ollama_data` (modèles) |
| `jupyter` | smart-building-jupyter | `127.0.0.1:8888` | présentation MongoDB « style Databricks » | `jupyter_data` (notebooks) |
| `mcp-server` | smart-building-mcp | `127.0.0.1:8765` | outils MCP lecture seule (profil `mcp`, Nesrine) | aucun |

Règles communes : `restart: unless-stopped` (tout redémarre seul après un Stop/Start de la VM, car
Docker est `enabled`), un `healthcheck` par service (Node-RED : celui de son image), une limite
mémoire (`mem_limit`), aucun port interne sur `0.0.0.0`. Docker publie ses ports en contournant ufw :
c'est pourquoi tout est lié à `127.0.0.1`. Le groupe de sécurité AWS n'ouvre que 22 (IP de l'équipe),
80, 443 et 8883. JupyterLab n'est jamais public : il est servi sur le réseau Tailscale de l'équipe
(`sudo tailscale serve --bg 8888`), MongoDB et Ollama ne sortent jamais de la machine.

Budget mémoire (VM 7,6 Go) : Ollama 4 Go, MongoDB 1 Go, HiveMQ 1 Go, JupyterLab 1 Go, sbe-ml 768 Mo,
MCP 256 Mo ; WildFly hors Docker. Si `llama3.2:3b` dépasse 60 s par réponse, passer à `llama3.2:1b`
(`-Dollama.model.name=llama3.2:1b` dans `wildfly.service`).

## 2. Première mise en place (une fois, en `sbe`)

```bash
cd /opt/sbe/smart-building-emergency
# Variables à ajouter au .env si absentes (puis générer les valeurs vides) :
#   JUPYTER_TOKEN=   MQTT_PI_ETAGE_1_PASSWORD=   MQTT_PI_ETAGE_2_PASSWORD=   MQTT_PI_ETAGE_3_PASSWORD=
python3 infra/mqtt/gen_credentials.py --init-env        # remplit les secrets vides, ne touche pas aux autres
python3 infra/mqtt/gen_credentials.py                   # credentials.xml : 3 comptes de service + 3 comptes Edge
bash deploy/compose.sh up -d --build                    # construit sbe-ml et jupyter, démarre tout
bash deploy/server/create-bi-user.sh                    # compte MongoDB lecture seule + MONGO_BI_URI dans .env
bash deploy/compose.sh up -d jupyter                    # relit MONGO_BI_URI
# Ollama (profil « ollama ») : seulement après agrandissement du disque EBS à 40 Go ou plus
# (image 8-9 Go + modèle 2 Go ; la VM n'a que 28 Go). Console AWS > EC2 > Volumes > Modify, puis :
#   sudo growpart /dev/nvme0n1 1 && sudo resize2fs /dev/root
#   echo COMPOSE_PROFILES=ollama >> /opt/sbe/.env && bash deploy/compose.sh up -d ollama
#   docker exec smart-building-ollama ollama pull llama3.2:3b   # modèle gardé dans le volume ollama_data
sudo tailscale serve --bg 8888                          # JupyterLab sur le tailnet uniquement
```

HiveMQ relit `credentials.xml` toutes les 60 s : les nouveaux comptes `pi-etage-N` sont actifs sans
redémarrage. Copier les mots de passe `MQTT_PI_ETAGE_N_PASSWORD` sur chaque Raspberry Pi d'étage
(et `MQTT_ML_PASSWORD` sur le Pi `sbe-ml-edge`) par un canal privé.

Serveur MCP : créer le compte MongoDB en lecture seule s'il n'existe pas encore :

```bash
bash deploy/server/create-bi-user.sh
```

Conserver `MONGO_BI_URI` dans `/opt/sbe/.env`, puis ajouter un jeton Bearer aléatoire et la liste
des bâtiments autorisés sans afficher ni commiter le jeton :

```bash
if ! grep -Eq '^MCP_AUTH_TOKEN=.{32,}$' /opt/sbe/.env; then
  sed -i '/^MCP_AUTH_TOKEN=/d' /opt/sbe/.env
  printf 'MCP_AUTH_TOKEN=%s\n' "$(openssl rand -hex 32)" >> /opt/sbe/.env
fi
if ! grep -Eq '^MCP_ALLOWED_BUILDINGS=building-[1-9][0-9]*(,building-[1-9][0-9]*)*$' /opt/sbe/.env; then
  sed -i '/^MCP_ALLOWED_BUILDINGS=/d' /opt/sbe/.env
  printf 'MCP_ALLOWED_BUILDINGS=building-1\n' >> /opt/sbe/.env
fi
chmod 600 /opt/sbe/.env
```

Construire et démarrer le profil MCP seul ; le port de l'hôte reste lié à la boucle locale :

```bash
cd /opt/sbe/smart-building-emergency
COMPOSE_PROFILES=mcp bash deploy/compose.sh up -d --build mcp-server
bash deploy/compose.sh ps mcp-server
curl -fsS http://127.0.0.1:8765/health
```

URL MCP : `http://127.0.0.1:8765/mcp`, avec l'en-tête `Authorization: Bearer <MCP_AUTH_TOKEN>`.
Le job `Livraison` reconstruit le conteneur si `iot/mcp/` change, à condition que `COMPOSE_PROFILES=mcp`
soit présent dans `/opt/sbe/.env` (ou `COMPOSE_PROFILES=ollama,mcp` si Ollama est déjà activé).

## 3. Démarrer, arrêter, mettre à jour

| Action | Commande |
| --- | --- |
| État et santé | `bash deploy/compose.sh ps` |
| Tout démarrer | `bash deploy/compose.sh up -d` |
| Un service | `bash deploy/compose.sh up -d --build jupyter` |
| Redémarrer un service | `bash deploy/compose.sh restart ollama` |
| Tout arrêter (volumes conservés) | `bash deploy/compose.sh stop` |
| Arrêter et retirer les conteneurs | `bash deploy/compose.sh down` (**jamais** `down -v` : efface la base et les modèles) |
| Journaux | `bash deploy/compose.sh logs -f --tail 100 sbe-ml` |
| Mesures reçues par étage | `python3 iot/simulator/check_floors.py --minutes 10` |
| Contrôle complet après redémarrage | `bash deploy/server/check-reboot.sh` |

Le pipeline « Livraison » (`deploy-app.sh`) relance `compose up -d --build` tout seul quand un fichier
Compose ou `iot/mlops/` change sur `main`.

## 4. Test réel Stop/Start de la VM AWS

But : prouver que tout revient **seul** (aucune commande après le démarrage).

1. Avant : `bash deploy/server/check-reboot.sh` doit afficher `RÉSULTAT : OK`. Noter l'heure.
2. Console AWS → EC2 → instance → **Arrêter** (Stop, pas Terminate). Attendre « Arrêtée ».
3. **Démarrer** (Start). L'IP publique change si aucune IP Elastic n'est associée : vérifier que
   `api.sbe-team.me` pointe bien sur l'IP (sinon mettre à jour le DNS, ou associer une IP Elastic).
4. 3 à 5 minutes après : `ssh sbe@<IP>` puis `WAIT=300 bash deploy/server/check-reboot.sh`.
   Attendu : docker et wildfly `enabled` et actifs, nginx arrêté, chaque conteneur `running` /
   `healthy` / `unless-stopped`, seul 8883 publié par Docker, `/api/push/public-key` 200,
   `/api/buildings` 401, JWKS 200, Ollama et JupyterLab répondent en local.
5. Depuis le PC : `node frontends/tools/check-production.mjs` et une mesure du simulateur qui
   apparaît sur admin.sbe-team.me.
6. Garder la sortie de `check-reboot.sh` (avant et après) comme preuve pour le jury.

## 5. Dépannage

| Symptôme | Cause probable | Solution |
| --- | --- | --- |
| `jupyter` redémarre en boucle | `JUPYTER_TOKEN` vide ou < 16 caractères | ajouter `JUPYTER_TOKEN=` au `.env`, `gen_credentials.py --init-env`, `up -d jupyter` |
| Notebook : `MONGO_URI absent` / `Authentication failed` | `MONGO_BI_URI` vide ou compte absent | `bash deploy/server/create-bi-user.sh` puis `up -d jupyter` |
| `ollama` unhealthy après démarrage | chargement lent ou mémoire | `docker logs smart-building-ollama` ; `docker stats` ; modèle 1b |
| Réponse IA > 60 s | modèle trop lourd pour 2 vCPU | `llama3.2:1b`, `OLLAMA_KEEP_ALIVE=24h` déjà réglé (pas de chargement à froid) |
| `sbe-ml` unhealthy | broker injoignable ou modèle absent | `docker logs smart-building-sbe-ml` ; `bash deploy/compose.sh run --rm sbe-ml python train.py` |
| `hivemq` unhealthy | `MQTT_KEYSTORE_PASSWORD` ≠ keystore, `credentials.xml` absent | `infra/mqtt/README.md` (dépannage) |
| Pi d'étage : `Not authorized` | compte Edge absent de `credentials.xml` | `python3 infra/mqtt/gen_credentials.py` (HiveMQ relit en 60 s) |
| `mongodb` unhealthy | disque plein, volume corrompu | `docker logs smart-building-mongodb` ; `df -h` |
| Rien ne redémarre après Start | Docker pas `enabled` | `sudo systemctl enable --now docker` |
| Port interne visible sur Internet | `ports:` sans `127.0.0.1` | corriger `docker-compose.prod.yml` ; `python3 deploy/check_ports.py` |
| `compose up` refuse : `... manque dans .env` | secret obligatoire absent | voir le nom affiché, `gen_credentials.py --init-env` |
