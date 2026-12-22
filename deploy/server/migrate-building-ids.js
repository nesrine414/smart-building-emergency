// Migration des droits OCCUPANT vers l'identifiant de bâtiment harmonisé (bld-01 -> building-1).
//
// Contexte : depuis l'harmonisation (commit 2f0fc279), Edge, backend et PWA utilisent building-1 / 101, 201, 301.
// Une base initialisée avant (production du 6 décembre) garde User.buildingIds = ["bld-01"] : l'OCCUPANT ne voit
// alors plus rien (périmètre refusé par défaut). Ce script AJOUTE building-1 à chaque compte qui avait bld-01.
// Il ne retire rien, ne supprime aucune donnée et ne touche pas aux mesures historiques (buildingId bld-01).
// Le bâtiment building-1 lui-même est créé au démarrage de api.war (BuildingManager, par identifiant).
//
// Exécution (serveur, après sauvegarde MongoDB) :
//   DRY_RUN=1 : affiche seulement ce qui serait modifié (défaut) ; DRY_RUN=0 : applique.
//   docker exec -i -e DRY_RUN=1 -e MU=... -e MP=... -e MA=... smart-building-mongodb sh -c \
//     'mongosh --quiet -u "$MU" -p "$MP" --authenticationDatabase "$MA" --file /dev/stdin' < migrate-building-ids.js
// Retour arrière : $pull de building-1 sur les comptes listés par la simulation (ou restauration de la sauvegarde).
const dryRun = (typeof process !== 'undefined' && process.env.DRY_RUN === '0') ? false : true;
const d = db.getSiblingDB('smartbuilding');
const filter = { buildingIds: 'bld-01', role: { $ne: 'ADMIN' } };
const before = d.User.find(filter, { _id: 1, username: 1, role: 1, buildingIds: 1 }).toArray();

print(`Comptes concernés (${before.length}) :`);
before.forEach(u => print(`  ${u.username} (${u.role}) ${JSON.stringify(u.buildingIds)} -> + building-1`));
print(`Bâtiment building-1 présent : ${d.Building.countDocuments({ _id: 'building-1' }) === 1}`);
print(`Salles de référence : ${JSON.stringify(d.Room.find({ _id: { $in: ['101', '201', '301'] } }, { _id: 1, buildingId: 1, floor: 1 }).toArray())}`);

if (dryRun) {
  print('DRY_RUN : aucune modification (DRY_RUN=0 pour appliquer).');
} else {
  const r = d.User.updateMany(filter, { $addToSet: { buildingIds: 'building-1' } });
  print(`Appliqué : matched=${r.matchedCount} modified=${r.modifiedCount}`);
  d.User.find({ _id: { $in: before.map(u => u._id) } }, { _id: 0, username: 1, buildingIds: 1 })
    .forEach(u => print(`  ${u.username} ${JSON.stringify(u.buildingIds)}`));
}
