# Vérifier la partie d'Inès (Multi-Edge, Raspberry Pi, infra Docker, démo)

État au 14 décembre 2026. Ce fichier dit **ce qui a été fait** et **comment le revérifier soi-même**, commande par
commande, avec le résultat attendu. Les commandes PowerShell se lancent à la racine du dépôt sur le PC.

## 1. Ce qui a été livré

| Sujet | Où | Commits |
| --- | --- | --- |
| Comptes MQTT d'étage `pi-etage-1/2/3` (RBAC HiveMQ, une salle chacun, sans joker) | `infra/mqtt/gen_credentials.py` | `4ac28396` |
| Simulateur Multi-Edge : 3 clients MQTT, dossier surveillé, actionneurs relais/servos, tableau de bord | `iot/simulator/` | `b0ced105`, `9f60f695` |
| Raspberry Pi `sbe-ml-edge` : score RISK calculé en bordure | `iot/edge-pi/` | `3472d963`, `bcbd0a6b` |
| Pile Docker de production (JupyterLab, healthchecks, profils `ollama` et `mcp`) | `docker-compose.prod.yml`, `infra/jupyter/`, `deploy/DOCKER-PROD.md` | `d11435b1`, `056ef77f` |
| Déploiement : WAR vérifié au retour arrière, identifiant MQTT unique de `sbe-ml` | `deploy/server/deploy-app.sh`, `iot/mlops/infer.py` | `efd07f9e` |
| Scénarios de démo (10 min, plan B, rollback) | `docs/demo/` | `6d6fd387`, `7a4322ab` |
| Tests (branche `tests`) : 111 tests Python, dont 47 du simulateur | branche `tests` | `6bff9e1a` |

Corrections faites pendant les essais réels du 14/12 :
- `bcbd0a6b` : sur un clone neuf, le Pi redémarrait en boucle (`model-v2.joblib` introuvable). Le Pi entraîne
  maintenant son propre modèle dans `iot/edge-pi/models/` (ignoré par Git).
- `9f60f695` : après `retour-normal.json`, le réflexe local rallumait la sirène et la porte, et plus rien ne les éteignait.

## 2. Pipeline GitHub Actions

Ouvrir https://github.com/nesrine414/smart-building-emergency/actions

| Workflow | Branche | Attendu |
| --- | --- | --- |
| **Tests** | `main` et `tests` | vert (Maven et pytest) |
| **Livraison** | `main` | vert : job « Build (WAR + PWA) » puis « Déploiement sur le serveur » (runner `sbe-server`) |

Dernier état vérifié : `main` = `7a4322ab`, les trois runs verts (Tests main, Tests tests, Livraison).

> Si **Livraison** est rouge à l'étape de déploiement : regarder d'abord si le dépôt du serveur est modifié
> (voir § 4, `git status`). `deploy-app.sh` refuse de déployer sur un dépôt modifié.

## 3. Tests en local

```powershell
# Les tests sont sur la branche tests (dossier ..\sbe-tests) : comme le CI, on les copie sur le code de main
# (ces dossiers sont masqués par .git/info/exclude, ils ne seront pas commités par erreur)
Copy-Item -Recurse -Force ..\sbe-tests\iot\simulator\tests iot\simulator\
python -m pytest -q iot/simulator/tests                   # attendu : 47 passed
# Java (Docker n'est pas nécessaire)
mvn -B -ntp -f middleware/pom.xml verify                  # attendu : BUILD SUCCESS
```

## 4. Serveur AWS (accès SSH uniquement)

```powershell
ssh -i "$env:USERPROFILE\.ssh\sbe-cle.pem" ubuntu@100.95.230.53
```

Sur le serveur :

| Commande | Attendu |
| --- | --- |
| `df -h /` | au moins 1,5 Go libres (disque de 28 Go presque plein, voir § 8) |
| `sudo -u sbe git -C /opt/sbe/smart-building-emergency log -1 --oneline` | le dernier commit de `main` |
| `sudo -u sbe git -C /opt/sbe/smart-building-emergency status --short` | **rien** (sinon les déploiements sont refusés) |
| `sudo bash /opt/sbe/smart-building-emergency/deploy/server/check-reboot.sh` | `RÉSULTAT : OK` (Ollama « non installé » est normal pour le Docker) |
| `sudo -u sbe sh -c 'cd /opt/sbe/smart-building-emergency && python3 infra/mqtt/check_mqtt_security.py --host localhost'` | `Tous les contrôles sont conformes au contrat 5.` |
| `sudo docker ps --format '{{.Names}} {{.Status}}'` | 5 conteneurs `healthy` : hivemq, mongodb, sbe-ml, jupyter, nodered |

Depuis le PC, contrôle public (lecture seule) :

```powershell
node frontends/tools/check-production.mjs    # attendu : 47 PASS, 3 WARN (redirections HTTP en 302, hors de ma partie)
```

## 5. Raspberry Pi `sbe-ml-edge`

```powershell
ssh pi
```

Si `Could not resolve hostname` : le nom `Raspberry4` ne se résout pas sur le réseau. Trouver l'IP du Pi :

```powershell
Get-NetNeighbor -AddressFamily IPv4 | Where-Object LinkLayerAddress -like 'E4-5F-01*'
```

puis mettre cette IP dans `C:\Users\iness\.ssh\config` (ligne `HostName` du bloc `Host pi`). Le 14/12 : `10.167.28.171`.

Sur le Pi :

```bash
cd ~/smart-building-emergency/iot/edge-pi && bash check.sh
```

Attendu : `sbe-ml-edge  Up ... (healthy)`, `unless-stopped`, une ligne `RISK` par salle (101, 201, 301) quand le
simulateur tourne, aucune erreur. Le dépôt du Pi suit `main` (`git -C ~/smart-building-emergency status` : propre).

## 6. Chaîne complète (PC → broker AWS → Pi → backend)

```powershell
# 1. Les 3 étages publient, le Pi et le serveur renvoient le RISK (lancer le simulateur dans un autre terminal)
demo\multi-edge.cmd
python iot/simulator/check_floors.py --mqtt --tls --host mqtt.sbe-team.me --cafile infra/mqtt/certs-serveur/ca.pem --seconds 30 --username sbe-backend
```

Attendu : `OK : les 3 étages publient avec leur Edge`, et pour chaque salle `edgeId : pi-etage-N=..., sbe-ml-cloud=..., sbe-ml-edge=...`.

2. Incendie : copier `iot\simulator\scenarios\incendie-etage-2.json` dans `iot\simulator\scenarios\inbox\`.
   Attendu dans la console du simulateur et sur http://localhost:8090 :
   - `INCENDIE détecté(e) par l'Edge pi-etage-2` ;
   - **`SIREN ON (backend : réaction à l'incident)`** et **`EMERGENCY_EXIT OPEN (backend ...)`** dans la même seconde ;
   - sur le Pi (`docker logs -f sbe-ml-edge`), le RISK de 201 monte jusqu'à environ **0,72**.
3. Retour à la normale : copier `retour-normal.json` dans `inbox\`. Attendu : `SIREN OFF`, `EMERGENCY_EXIT CLOSE`,
   et ils **restent** au repos (`K1=OFF ... S2=CLOSE`), le RISK redescend vers 0,2.
4. Variante gaz : `fuite-gaz-etage-3.json` → `VENTILATION ON` (K2) et `GAS_VALVE CLOSE` (S1), le gaz redescend.
5. Démo complète : `demo\multi-edge.cmd -Demo10min` (10 minutes, 4 phases).

> **Si le backend n'envoie aucune commande** (seulement « réflexe local de l'Edge (backend muet) ») : un incident du
> même type est encore ouvert dans cette salle. Le backend n'en garde qu'un actif par salle et par type. Le résoudre
> dans le Back Office (https://admin.sbe-team.me), puis rejouer. **Faire ce ménage avant chaque répétition.**

RBAC (un Edge ne peut écrire que dans sa salle) : déjà vérifié en direct le 14/12, `pi-etage-1` → 101 accepté,
→ 201 `Not authorized`. Le contrôle complet est `check_mqtt_security.py` (§ 4).

## 7. Résultats obtenus le 14/12 (référence)

| Contrôle | Résultat |
| --- | --- |
| GitHub Actions sur `7a4322ab` | Tests main ✅, Tests tests ✅, Livraison ✅ (déployé) |
| `check-production.mjs` | 47 PASS, 3 WARN |
| `check-reboot.sh`, `check_mqtt_security.py` | OK, tous conformes |
| Démo 10 min sur la production | 4 phases jouées ; RISK du Pi 0,25 → 0,72 → 0,20 ; actionneurs au repos à la fin |
| Réaction du backend (incident 201) | commandes envoyées dans la même seconde que la détection |
| Incidents ouverts après les essais | 0 (tous résolus) |

## 8. Ce qui ne dépend pas de moi (à suivre)

| Sujet | Qui | Détail |
| --- | --- | --- |
| Agrandir le disque EBS (30 → 40-50 Go) | Nesrine (console AWS) | puis sur le serveur : `sudo growpart /dev/nvme0n1 1 && sudo resize2fs /dev/root` |
| Ollama / Assistant IA | Nesrine | installé **en natif** le 14/12 (`systemctl status ollama`, modèles `llama3.2:1b`, `qwen2.5:1.5b`) ; ses bibliothèques CUDA (2,5 Go, `/usr/local/lib/ollama/cuda_v12` et `cuda_v13`) sont inutiles sans GPU |
| Modification à la main sur le serveur | Nesrine | `iot/llm/check_ollama.py` : `git checkout -- iot/llm/check_ollama.py`, sinon les déploiements sont refusés |
| Tailscale Serve pour JupyterLab | propriétaire du tailnet | en attendant : `ssh -i "$env:USERPROFILE\.ssh\sbe-cle.pem" -L 8888:127.0.0.1:8888 ubuntu@100.95.230.53` puis http://localhost:8888 |
| Test Stop/Start de la VM | Nesrine (console AWS) | puis `check-reboot.sh` (procédure : `deploy/DOCKER-PROD.md` § 4) |
| Démo rollback chronométrée, captures | équipe, répétitions du 1er au 6 janvier | `docs/demo/DEMO-ROLLBACK.md` |
| Clé `sbe-cle.pem` | Nesrine | elle a été copiée dans une conversation : à remplacer (nouvelle paire AWS, `authorized_keys`) |

## 9. Documents utiles

- `docs/demo/DEMO-MULTI-EDGE.md` : scénario minuté, checklist J-1 / 30 min avant, plan B.
- `docs/demo/DEMO-ROLLBACK.md` : démo du WAR cassé et du retour arrière automatique.
- `iot/edge-pi/README.md` : installation et dépannage du Pi.
- `iot/simulator/README.md` : simulateur, scénarios, actionneurs.
- `deploy/DOCKER-PROD.md` : services Docker de production, test Stop/Start.
- `AGENTS.md` : pièges connus du serveur et du déploiement.
