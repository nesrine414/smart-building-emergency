# Clé VAPID : constat et plan de rotation (2026-12-06, NON exécuté)

## Constat (vérifié sans afficher aucune valeur secrète)

| Vérification | Résultat |
|---|---|
| `VAPID_PRIVATE_KEY` de `.env.example` | 32 octets base64url, scalaire P-256 valide : vraie clé |
| Cohérence de la paire | la clé publique dérivée de la privée = `VAPID_PUBLIC_KEY` du même fichier |
| Autre fichier suivi contenant la clé privée | `middleware/core/src/main/resources/META-INF/microprofile-config.properties` (`vapid.private.key`) : **embarquée dans le WAR** |
| Historique Git | 6 commits (2026-11-15 → 2026-12-02) ; présente dans `main`, `origin/main`, `origin/test`, `origin/fix/deploy-app-restauration` et deux branches locales |
| Dépôt GitHub | `nesrine414/smart-building-emergency` **public** |
| Production | `GET https://api.sbe-team.me/api/push/public-key` (route publique, lecture seule) renvoie la **même clé publique** (empreinte SHA-256 `d72d6c6873580229`) : la production utilise la paire publiée |
| `.env` local | paire différente de `.env.example` |

Portée du risque : avec la clé privée, un tiers peut signer des notifications « au nom » du serveur. Pour en
envoyer, il lui faut aussi les abonnements (endpoint, p256dh, auth), stockés dans MongoDB et non publiés. Le
risque est donc limité mais réel (fuite de la base, journaux), et la clé ne peut plus être considérée secrète.

## Plan de rotation (à exécuter seulement après autorisation)

1. **Nouvelle paire**, générée hors du dépôt sur le poste de l'administrateur :
   `npx web-push generate-vapid-keys --json` (ou `openssl ecparam -name prime256v1 -genkey`). Stockage : gestionnaire de secrets de l'équipe.
2. **Backend** : fournir `VAPID_PUBLIC_KEY`, `VAPID_PRIVATE_KEY`, `VAPID_SUBJECT` à WildFly par l'environnement
   (fichier d'environnement chargé par `wildfly.service`, droits 600). MicroProfile Config : les variables
   d'environnement (ordinal 300) priment sur `microprofile-config.properties` (100). Vérifier avant tout retrait :
   `curl -s https://api.sbe-team.me/api/push/public-key` doit renvoyer la NOUVELLE clé publique.
3. **Retirer les valeurs du dépôt** (commit séparé) : `vapid.public.key=`, `vapid.private.key=` vides dans
   `microprofile-config.properties` ; `VAPID_PRIVATE_KEY=` et `VAPID_PUBLIC_KEY=` vides dans `.env.example`.
   L'historique n'est pas réécrit : l'ancienne clé reste lisible, d'où la rotation obligatoire.
4. **Abonnements Push** : un abonnement est lié à la clé publique utilisée à sa création ; les services Push
   refusent (401/403) les envois signés par la nouvelle clé. À prévoir dans les deux PWA (avant la rotation) :
   au démarrage, comparer `subscription.options.applicationServerKey` à la clé publique du serveur ; si elles
   diffèrent : `unsubscribe()`, nouvel abonnement, `POST /api/push/subscriptions`
   (`frontoffice/.../push-notification.service.ts`, `backoffice/.../push.service.ts`). Côté backend, supprimer
   l'abonnement sur 401/403/404/410 (aujourd'hui conservé : `PushService`, journal « conservation de
   l'enregistrement »).
5. **Transition** : déployer d'abord les PWA avec la comparaison de clé, puis la nouvelle paire. Les utilisateurs
   qui ouvrent l'application sont réabonnés automatiquement ; les autres ne reçoivent plus de notification
   jusqu'à leur prochaine visite (à annoncer). Pas de double signature possible : une seule clé par envoi.
6. **Vérifications** : clé publique servie = nouvelle ; un abonnement de test (compte de test hors production)
   reçoit une notification d'incident ; journaux WildFly sans « Clés VAPID absentes » ; nombre d'abonnements
   MongoDB avant/après ; les envois à d'anciens abonnements sont rejetés puis supprimés.
7. **Retour arrière** : remettre l'ancienne paire dans l'environnement (les nouveaux abonnements seraient alors
   invalides : à éviter après l'étape 5).
