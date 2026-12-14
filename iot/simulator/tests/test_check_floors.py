"""Script de contrôle « messages reçus par étage » (Multi-Edge)."""
import check_floors as C


def rows(*items):
    return [{"building": b, "room": r, "edgeId": e, "type": t, "count": n, "last": 1000} for b, r, e, t, n in items]


def test_trois_etages_avec_leur_edge():
    data = rows(*[("building-1", room, edge, t, 3) for room, (_, edge) in C.FLOORS.items() for t in C.MEASUREMENTS],
                ("building-1", "201", "sbe-ml-edge", "RISK", 2))
    lines, problems = C.summarize(data, 2000)
    assert problems == []
    assert any("RISK=2" in line for line in lines) and any("sbe-ml-edge=2" in line for line in lines)


def test_etage_muet_ou_mauvais_edge_signale():
    data = rows(("building-1", "101", "pi-etage-1", "GAS", 5), ("building-1", "201", None, "GAS", 5),
                ("bld-01", "room-301", None, "GAS", 1))
    lines, problems = C.summarize(data, 2000)
    text = " ".join(problems)
    assert "Étage 2 (201) : aucune mesure de son Edge pi-etage-2" in text
    assert "Étage 3 (301) : aucun message" in text
    assert any("bld-01/room-301" in line for line in lines)


def test_risk_seul_n_est_pas_une_mesure():
    data = rows(("building-1", "101", "sbe-ml-edge", "RISK", 4))
    _, problems = C.summarize(data, 2000)
    assert "Étage 1 (101) : aucune mesure de capteur" in problems
