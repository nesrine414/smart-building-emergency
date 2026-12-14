# Scénarios à déposer

`simulator.py --watch` surveille `inbox/` : chaque fichier `.json` ou `.csv` **nouveau ou modifié**
est lu et joué aussitôt sur les 3 étages (le Raspberry Pi `sbe-ml-edge` reçoit les mesures et renvoie
le score RISK). Les fichiers de `inbox/` ne sont pas commités. Un fichier invalide est ignoré avec la
raison dans la console : le simulateur continue.

```powershell
Copy-Item iot\simulator\scenarios\incendie-etage-2.json iot\simulator\scenarios\inbox\
```

| Fichier | Effet |
| --- | --- |
| `demo-10min.json` | soutenance : normal 2 min → fumée étage 2 → incident 3 min → retour normal, actionneurs au repos |
| `incendie-etage-2.json` | incendie salle 201 pendant 2 min |
| `fuite-gaz-etage-3.json` | fuite de gaz salle 301 pendant 2 min |
| `deux-alertes.json` | incendie 101 et fuite de gaz 301 en même temps |
| `retour-normal.json` | 3 étages normaux, actionneurs remis au repos |
| `mesures-fumee-201.csv` | rejoue 25 mesures réelles de fumée et de température en 201 |

## Format `.json` : scénario par étage, en phases

```json
{
  "name": "Mon scénario",
  "then": "normal",
  "phases": [
    {"label": "Calme", "duration": 60, "floors": {"101": "normal", "201": "normal", "301": "normal"}},
    {"label": "Feu au 2e", "duration": 120, "floors": {"201": "fire"}},
    {"label": "Fin", "duration": 30, "floors": {"201": "normal"}, "resetActuators": true}
  ]
}
```

- `floors` : salle → `normal`, `gas-leak` ou `fire`. Salle écrite `201`, `room-201`, `pi-etage-2`
  ou `etage-2`. Une salle absente garde son scénario.
- `duration` en secondes (converties en cycles selon `--interval`) ; `0` = tenu jusqu'au fichier suivant.
- `resetActuators: true` remet sirène, ventilation, vanne et porte au repos (et le confirme au backend).
- `then` : à la fin des phases, `hold` (défaut) garde le dernier état, `normal` remet les 3 étages au calme.
- Forme courte, une seule phase : `{"duration": 120, "floors": {"201": "fire"}}`.

## Format `.csv` : mesures à rejouer

```csv
room,type,value
201,SMOKE,320
201,TEMPERATURE,47.5
```

Chaque cycle publie la valeur suivante de chaque (salle, type) ; les autres capteurs restent simulés.
Une fois tout rejoué, les valeurs reviennent à la normale progressivement.
