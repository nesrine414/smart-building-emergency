# Audit de sécurité TLS : sbe-team.me

- Date : 2026-12-19 19:35 UTC
- Cible : résolution DNS normale
- Résultat : conforme

| Partie | Cible | Contrôle | Résultat | Détail |
| --- | --- | --- | --- | --- |
| DNS | sbe-team.me | CAA autorise Let's Encrypt | OK | 0 issue "letsencrypt.org" |
| Web | www.sbe-team.me | Certificat et chaîne complète (TLS-CA) | OK | émis par Let's Encrypt / YE1, 4 certificats envoyés ; vérifié avec : racines certifi |
| Web | www.sbe-team.me | Validité (au moins 14 jours) | OK | 69 jours restants |
| Web | www.sbe-team.me | Version TLS | OK | TLSv1.3 |
| Web | www.sbe-team.me | HSTS | OK | max-age=63072000; includeSubDomains; preload |
| Web | www.sbe-team.me | Port 80 redirige vers HTTPS | OK | 302 https://www.sbe-team.me/ |
| Web | admin.sbe-team.me | Certificat et chaîne complète (TLS-CA) | OK | émis par Let's Encrypt / YE1, 4 certificats envoyés ; vérifié avec : racines certifi |
| Web | admin.sbe-team.me | Validité (au moins 14 jours) | OK | 69 jours restants |
| Web | admin.sbe-team.me | Version TLS | OK | TLSv1.3 |
| Web | admin.sbe-team.me | HSTS | OK | max-age=63072000; includeSubDomains; preload |
| Web | admin.sbe-team.me | Port 80 redirige vers HTTPS | OK | 302 https://admin.sbe-team.me/ |
| Web | api.sbe-team.me | Certificat et chaîne complète (TLS-CA) | OK | émis par Let's Encrypt / YE1, 4 certificats envoyés ; vérifié avec : racines certifi |
| Web | api.sbe-team.me | Validité (au moins 14 jours) | OK | 69 jours restants |
| Web | api.sbe-team.me | Version TLS | OK | TLSv1.3 |
| Web | api.sbe-team.me | HSTS | OK | max-age=63072000; includeSubDomains; preload |
| Web | api.sbe-team.me | Port 80 redirige vers HTTPS | OK | 302 https://api.sbe-team.me/ |
| Web | iam.sbe-team.me | Certificat et chaîne complète (TLS-CA) | OK | émis par Let's Encrypt / YE1, 4 certificats envoyés ; vérifié avec : racines certifi |
| Web | iam.sbe-team.me | Validité (au moins 14 jours) | OK | 69 jours restants |
| Web | iam.sbe-team.me | Version TLS | OK | TLSv1.3 |
| Web | iam.sbe-team.me | HSTS | OK | max-age=63072000; includeSubDomains; preload |
| Web | iam.sbe-team.me | Port 80 redirige vers HTTPS | OK | 302 https://iam.sbe-team.me/ |
| MQTT | mqtt.sbe-team.me:8883 | Certificat et chaîne (CA du projet) | OK | émis par SupCom / Smart Building Emergency Local CA, 2 certificats envoyés |
| MQTT | mqtt.sbe-team.me:8883 | Validité (au moins 14 jours) | OK | 803 jours restants |
| MQTT | mqtt.sbe-team.me:8883 | Version TLS | OK | TLSv1.3 |
| MQTT | mqtt.sbe-team.me:1883 | MQTT en clair fermé | OK | refusé ou filtré |

Généré par deploy/audit_securite.py (étape 6).
