# Démo Rollback : WAR cassé → détection → retour automatique à la version stable

Feuille de route, Inès, tâche 5 (si le jury la demande). Cible : **moins de 3 minutes** entre la fusion
et le site revenu sur la version stable. Logique : `deploy/server/deploy-app.sh`, pipeline
`.github/workflows/deploy.yml` (job « Livraison »), détails dans `deploy/CI-CD.md` § 5.

## Principe

`deploy/ci/war-casse/jboss-deployment-structure.xml` demande à WildFly un module qui n'existe pas
(`org.sbe.module.inexistant.demo`). La compilation et `mvn verify` passent (les tests ne démarrent pas
WildFly), donc le pipeline livre le WAR ; WildFly le refuse (`api.war.failed`) ; `deploy-app.sh` le
détecte, remet en ligne les WAR, les PWA et le dépôt de la version précédente, refait les contrôles HTTP,
puis termine le job en **rouge** avec l'état `echec-retour-fait`. Le site ne s'arrête jamais :
l'ancienne version reste servie pendant tout ce temps.

## Préparation (la veille, une seule fois)

```bash
git switch main && git pull
git switch -c demo/war-casse
cp deploy/ci/war-casse/jboss-deployment-structure.xml middleware/api/src/main/webapp/WEB-INF/
git commit -am "test(ci): WAR volontairement cassé (démo rollback, NE PAS GARDER)"
git push -u origin demo/war-casse
# Ouvrir la pull request demo/war-casse -> main SANS la fusionner : les tests passent au vert.
```

Fenêtres à ouvrir : la pull request, l'onglet Actions (workflow « Livraison »), un terminal SSH sur le
serveur, et `https://admin.sbe-team.me` (doit rester en ligne pendant toute la démo).

## Pas-à-pas devant le jury (chronométré)

| t | Action | Ce qu'on montre |
| --- | --- | --- |
| 0:00 | Terminal serveur : `bash deploy/server/deploy-app.sh --list` | version en ligne (CURRENT, `ok`) |
| 0:10 | Fusionner la pull request `demo/war-casse` | le workflow « Livraison » démarre |
| 0:10 – ~2:00 | Actions : tests → build → deploy | `api.war` déposé dans le scanner |
| ~2:00 | Serveur : `tail -f /opt/sbe/releases/$(ls -t /opt/sbe/releases \| head -1)/deploy.log` | `api.war.failed` : « module org.sbe.module.inexistant.demo » → **retour** |
| ~2:30 | Job deploy rouge ; résumé : `echec-retour-fait` | le WAR précédent est redéployé, contrôles HTTP OK |
| ~2:40 | `curl -s -o /dev/null -w '%{http_code}' https://api.sbe-team.me/api/push/public-key` → `200` ; Back Office toujours fonctionnel | aucune interruption de service |
| ~2:50 | `bash deploy/server/deploy-app.sh --list` | nouvelle entrée `echec-retour-fait`, CURRENT inchangé |

Le temps est surtout celui du pipeline (tests + build) ; la détection et le retour eux-mêmes prennent
quelques secondes après que WildFly a écrit `api.war.failed`. Pour rester sous 3 min devant le jury,
lancer la fusion au début de l'explication et commenter pendant que les tests tournent.

## Remise en état (après la démo)

```bash
git switch main && git pull
git log --oneline -2              # HEAD doit être « Merge pull request ... demo/war-casse »
git revert --no-edit -m 1 HEAD    # annule la fusion (commit de fusion : -m 1 garde le côté main)
git push                          # par une pull request si main est protégée
```

Le déploiement suivant repart de la version stable. Supprimer la branche `demo/war-casse`.

## Répétitions et chronométrage

| Essai | Où | Résultat |
| --- | --- | --- |
| 1 à 5 (14/12/2026) | `deploy/tests/test_deploy_app.py::test_war_casse_retour_automatique` et `::test_commande_rollback`, Linux (Python 3.12, faux WildFly qui écrit `api.war.failed`) | 5/5 réussis, ≈ 10,5 s pour les deux scénarios (logique de détection + retour seule) |
| sur le serveur | pas-à-pas ci-dessus | à chronométrer lors des 2 répétitions générales (1 – 6 janvier) et noter ici |

Captures de secours à prendre pendant une répétition : pull request, job rouge avec le résumé,
`deploy.log` montrant `api.war.failed` puis le retour, `--list`, Back Office en ligne.
Les ranger dans `docs/demo/captures/`.

Retour manuel si besoin (en `sbe`) : `bash deploy/server/deploy-app.sh --rollback` remet la version
réussie précédente.
