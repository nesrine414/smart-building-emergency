"""Simulateur des 3 Edge : messages harmonisés, scénarios déposés dans un dossier, actionneurs et réflexe local."""
import importlib.util
import json
import os
import time
from argparse import Namespace
from pathlib import Path

import pytest

import simulator as S

ROOMS = ["101", "201", "301"]
REPO = Path(__file__).resolve().parents[3]


class Clock:
    def __init__(self, now=1_000_000.0):
        self.now = now

    def __call__(self):
        return self.now


def make_sim(clock=None, failsafe_delay=10.0):
    return S.Simulation("building-1", ROOMS, S.ROOM_EDGE, failsafe_delay=failsafe_delay, interval=2.0,
                        clock=clock or Clock(), echo=False)


def run(sim, cycles, failsafe=True, clock=None, step_seconds=2.0):
    """Joue des cycles comme la boucle principale ; renvoie les actions du réflexe local."""
    local = []
    for _ in range(cycles):
        for room in sim.order:
            for sensor_type in S.SENSOR_TYPES:
                sim.next_value(room, sensor_type)
            for actuator, action in sim.evaluate(room, failsafe):
                sim.apply_command(room, actuator, action, "réflexe local")
                local.append((room, actuator, action))
        sim.step += 1
        if clock is not None:
            clock.now += step_seconds
    return local


# ---------- Contrat des messages ----------

def test_message_harmonise_avec_edge_id():
    message = S.build_message("SMOKE", "201", 412.46, "pi-etage-2", now_ms=1)
    assert message == {"edgeId": "pi-etage-2", "sensorId": "smoke-201", "type": "SMOKE", "value": 412.5,
                       "unit": "ppm", "timestamp": 1}
    assert "edgeId" not in S.build_message("GAS", "101", 300, None)
    assert S.build_message("MOTION", "101", 0.7)["value"] == 1.0


def test_topics_au_format_building_1_sans_prefixe_room():
    link = S.EdgeLink(make_sim(), "pi-etage-1", "x" * 12, ["101"])
    assert link.topic("101", "GAS") == "smartbuilding/building-1/101/GAS"
    assert link.topic("101", "cmd") == "smartbuilding/building-1/101/cmd"
    assert S.DEFAULT_BUILDING == "building-1" and S.DEFAULT_ROOMS == "101,201,301"


def test_edges_identiques_au_rbac_du_broker():
    spec = importlib.util.spec_from_file_location("gen_credentials", REPO / "infra" / "mqtt" / "gen_credentials.py")
    gen = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(gen)
    assert {a: (room, var) for a, (_, var, room, _) in gen.EDGE_ACCOUNTS.items()} == S.EDGES
    assert {b for (_, _, _, b) in gen.EDGE_ACCOUNTS.values()} == {S.DEFAULT_BUILDING}


@pytest.mark.parametrize("text, room", [("101", "101"), ("room-201", "201"), ("pi-etage-3", "301"),
                                        ("etage-2", "201"), (" 301 ", "301"), ("a b", None), ("", None)])
def test_normalize_room(text, room):
    assert S.normalize_room(text) == room


def test_parse_floors():
    assert S.parse_floors("201=fire, room-301=gas-leak", ROOMS) == {"201": "fire", "301": "gas-leak"}
    assert S.parse_floors("", ROOMS) == {}
    for invalid in ("201", "999=fire", "201=explosion"):
        with pytest.raises(ValueError):
            S.parse_floors(invalid, ROOMS)


# ---------- Fichiers de scénario ----------

def write(path, content):
    path.write_text(content if isinstance(content, str) else json.dumps(content), encoding="utf-8")
    return path


def test_programme_json_en_phases(tmp_path):
    program = S.load_program(write(tmp_path / "demo.json", {
        "name": "Démo", "then": "normal",
        "phases": [{"label": "normal", "duration": 4, "floors": {"101": "normal"}},
                   {"label": "feu", "duration": 3, "floors": {"pi-etage-2": "fire"}, "resetActuators": True}]}),
        ROOMS, interval=2.0)
    assert [p.cycles for p in program.phases] == [2, 2]
    assert program.phases[1].floors == {"201": "fire"} and program.phases[1].reset_actuators
    assert program.then == "normal"


def test_programme_forme_courte_et_exemples_du_depot(tmp_path):
    program = S.load_program(write(tmp_path / "f.json", {"duration": 0, "floors": {"301": "gas-leak"}}), ROOMS, 2)
    assert len(program.phases) == 1 and program.phases[0].cycles == 0
    examples = sorted((REPO / "iot" / "simulator" / "scenarios").glob("*.*"))
    assert len(examples) >= 4
    for path in examples:
        if path.suffix in (".json", ".csv"):
            S.load_program(path, ROOMS, 2.0)   # aucun exemple invalide


def test_programme_csv_rejoue_les_mesures(tmp_path):
    path = write(tmp_path / "m.csv", "room,type,value\n201,SMOKE,350\n201,SMOKE,420\nroom-201,temperature,50\n")
    sim = make_sim()
    sim.start_program(S.load_program(path, ROOMS, 2.0))
    assert sim.next_value("201", "SMOKE") == 350 and sim.next_value("201", "SMOKE") == 420
    assert sim.next_value("201", "TEMPERATURE") == 50
    assert sim.next_value("201", "SMOKE") < 60      # fin du rejeu : valeurs normales
    sim.tick_program()
    assert sim.program is None


@pytest.mark.parametrize("name, content", [
    ("a.json", "{pas du json"), ("b.json", "[1, 2]"), ("c.json", {"phases": []}),
    ("d.json", {"floors": {"999": "fire"}}), ("e.json", {"floors": {"201": "explosion"}}),
    ("f.json", {"duration": -1, "floors": {}}), ("g.json", {"then": "boucle", "floors": {}}),
    ("h.csv", "salle,type,valeur\n201,GAS,3\n"), ("i.csv", "room,type,value\n201,GAZ,3\n"),
    ("j.csv", "room,type,value\n201,GAS,beaucoup\n"), ("k.csv", "room,type,value\n"), ("l.txt", "x")])
def test_fichiers_invalides_refuses(tmp_path, name, content):
    with pytest.raises(ValueError):
        S.load_program(write(tmp_path / name, content), ROOMS, 2.0)


def test_dossier_surveille_detecte_les_nouveaux_fichiers(tmp_path):
    clock = Clock(time.time() + 10)
    write(tmp_path / "ancien.json", {"floors": {}})
    watcher = S.FolderWatcher(tmp_path, clock=clock)
    assert watcher.poll() == []                              # déjà présent au démarrage : ignoré
    new = write(tmp_path / "nouveau.json", {"floors": {"201": "fire"}})
    write(tmp_path / "notes.txt", "ignoré")
    write(tmp_path / ".cache.json", "{}")
    assert watcher.poll() == [new]
    assert watcher.poll() == []                              # une seule fois
    os.utime(new, (time.time() + 5, time.time() + 5))       # modifié : rejoué
    assert watcher.poll() == [new]
    assert S.FolderWatcher(tmp_path, include_existing=True, clock=clock).poll()[0].name == "ancien.json"


def test_fichier_en_cours_d_ecriture_attend(tmp_path):
    clock = Clock(time.time())
    watcher = S.FolderWatcher(tmp_path, settle=5, clock=clock)
    write(tmp_path / "x.json", {"floors": {}})
    assert watcher.poll() == []
    clock.now += 10
    assert len(watcher.poll()) == 1


def test_programme_avance_de_phase_puis_retour_normal(tmp_path):
    sim = make_sim()
    sim.start_program(S.load_program(write(tmp_path / "p.json", {
        "then": "normal", "phases": [{"label": "feu", "duration": 4, "floors": {"201": "fire"}},
                                     {"label": "gaz", "duration": 2, "floors": {"301": "gas-leak"}}]}), ROOMS, 2.0))
    assert sim.rooms["201"].scenario == "fire"
    sim.tick_program()
    assert sim.program.index == 0
    sim.tick_program()
    assert sim.rooms["301"].scenario == "gas-leak" and sim.program.index == 1
    sim.tick_program()
    assert sim.program is None and {s.scenario for s in sim.rooms.values()} == {"normal"}


# ---------- Actionneurs ----------

def test_description_relais_et_servo():
    assert S.describe_action("SIREN", "ON").startswith("relais K1 FERMÉ")
    assert "EN MARCHE" in S.describe_action("VENTILATION", "ON")
    assert S.describe_action("GAS_VALVE", "CLOSE") == "servo S1 à 90° : vanne de gaz FERMÉE"
    assert S.describe_action("EMERGENCY_EXIT", "OPEN") == "servo S2 à 90° : porte de l'issue de secours OUVERTE"
    assert S.servo_angle("EMERGENCY_EXIT", "CLOSE") == 0 and S.servo_angle("SIREN", "ON") is None


def test_plans_d_urgence_identiques_au_backend():
    # MqttActuatorService : GAS_LEAK -> VENTILATION ON + GAS_VALVE CLOSE ; FIRE -> SIREN ON + EMERGENCY_EXIT OPEN
    assert S.EMERGENCY_PLANS == {"GAS_LEAK": [("VENTILATION", "ON"), ("GAS_VALVE", "CLOSE")],
                                 "FIRE": [("SIREN", "ON"), ("EMERGENCY_EXIT", "OPEN")]}


def test_commande_appliquee_et_confirmee():
    sim = make_sim()
    message = sim.apply_command("201", "SIREN", "ON", "backend : réaction à l'incident")
    assert message["actuator"] == "SIREN" and message["state"] == "ON" and isinstance(message["timestamp"], int)
    assert sim.rooms["201"].actuators["SIREN"]["state"] == "ON"
    assert sim.apply_command("201", "SIREN", "OPEN", "backend") is None      # action invalide
    assert sim.apply_command("201", "ASCENSEUR", "ON", "backend") is None
    assert sim.apply_command("999", "SIREN", "ON", "backend") is None        # salle non simulée


def test_incendie_detecte_et_reflexe_local_si_backend_muet():
    clock = Clock()
    sim = make_sim(clock, failsafe_delay=10)
    sim.set_scenario("201", "fire")
    local = run(sim, 40, clock=clock)
    assert sim.rooms["201"].alert == "FIRE"
    assert ("201", "SIREN", "ON") in local and ("201", "EMERGENCY_EXIT", "OPEN") in local
    assert all(room == "201" for room, _, _ in local)
    assert sim.rooms["201"].actuators["SIREN"]["origin"] == "réflexe local"


def test_pas_de_reflexe_local_si_le_backend_a_commande():
    clock = Clock()
    sim = make_sim(clock, failsafe_delay=10)
    sim.set_scenario("201", "fire")
    while sim.rooms["201"].alert is None:
        run(sim, 1, clock=clock)
    sim.apply_command("201", "SIREN", "ON", "backend : réaction à l'incident")
    sim.apply_command("201", "EMERGENCY_EXIT", "OPEN", "backend : réaction à l'incident")
    assert run(sim, 20, clock=clock) == []
    assert run(sim, 20, failsafe=False, clock=clock) == []


def test_retour_au_repos_pendant_l_alerte_pas_defait_par_le_reflexe():
    # Vu en démo : retour-normal.json remet la sirène et la porte au repos alors que les mesures sont
    # encore au niveau incendie ; le réflexe local les rallumait au même cycle, pour toujours.
    clock = Clock()
    sim = make_sim(clock, failsafe_delay=10)
    sim.set_scenario("201", "fire")
    run(sim, 40, clock=clock)
    assert sim.rooms["201"].actuators["SIREN"]["state"] == "ON"
    sim.set_scenario("201", "normal")
    sim.reset_actuators("scénario : retour au repos")
    assert run(sim, 30, clock=clock) == []
    assert sim.rooms["201"].alert is None
    assert sim.rooms["201"].actuators["SIREN"]["state"] == "OFF"
    assert sim.rooms["201"].actuators["EMERGENCY_EXIT"]["state"] == "CLOSE"
    # Un nouvel incendie après le retour au repos déclenche de nouveau le réflexe local.
    sim.set_scenario("201", "fire")
    assert ("201", "SIREN", "ON") in run(sim, 40, clock=clock)


def test_fuite_de_gaz_maitrisee_par_ventilation_et_vanne():
    clock = Clock()
    sim = make_sim(clock, failsafe_delay=4)
    sim.set_scenario("301", "gas-leak")
    run(sim, 25, clock=clock)
    assert sim.rooms["301"].actuators["VENTILATION"]["state"] == "ON"
    assert sim.rooms["301"].actuators["GAS_VALVE"]["state"] == "CLOSE"
    run(sim, 40, clock=clock)
    assert sim.rooms["301"].values["GAS"] < S.GAS_THRESHOLD_PPM
    assert sim.rooms["301"].alert is None


def test_sans_actionneur_la_fuite_reste_au_dessus_du_seuil():
    sim = make_sim()
    sim.set_scenario("301", "gas-leak")
    run(sim, 60, failsafe=False)
    assert sim.rooms["301"].values["GAS"] > 1800 and sim.rooms["301"].alert == "GAS_LEAK"


def test_retour_au_repos_et_retour_progressif_a_la_normale():
    clock = Clock()
    sim = make_sim(clock)
    sim.set_scenario("201", "fire")
    run(sim, 40, clock=clock)
    sim.set_scenario("201", "normal")
    confirmations = sim.reset_actuators("scénario : retour au repos")
    assert {(r, m["actuator"], m["state"]) for r, m in confirmations} == {("201", "SIREN", "OFF"),
                                                                       ("201", "EMERGENCY_EXIT", "CLOSE")}
    smoke = []
    for _ in range(30):
        run(sim, 1, failsafe=False)
        smoke.append(sim.rooms["201"].values["SMOKE"])
    assert smoke[0] > smoke[3] > smoke[6] and smoke[-1] <= 50     # décroissance, pas de saut brutal
    assert sim.rooms["201"].alert is None


def test_etat_du_tableau_de_bord_serialisable():
    sim = make_sim()
    sim.set_scenario("201", "fire")
    run(sim, 40)
    state = json.loads(json.dumps(sim.snapshot(), ensure_ascii=False))
    room = next(r for r in state["rooms"] if r["room"] == "201")
    assert room["edgeId"] == "pi-etage-2" and room["alert"] == "FIRE"
    assert [p["actuator"] for p in room["plan"]] == ["SIREN", "EMERGENCY_EXIT"]
    assert {a["channel"] for a in room["actuators"]} == {"K1", "K2", "S1", "S2"}
    assert state["thresholds"] == {"GAS": 1000.0, "SMOKE": 300.0, "TEMPERATURE": 45.0}


def test_tableau_de_bord_http(tmp_path):
    import urllib.request
    sim = make_sim()
    server = S.start_dashboard(sim, "127.0.0.1", 0)
    try:
        port = server.server_address[1]
        html = urllib.request.urlopen(f"http://127.0.0.1:{port}/", timeout=5).read().decode("utf-8")
        state = json.loads(urllib.request.urlopen(f"http://127.0.0.1:{port}/state.json", timeout=5).read())
        assert "actionneurs" in html and state["building"] == "building-1"
    finally:
        server.shutdown()


# ---------- Comptes MQTT ----------

def args(**kw):
    return Namespace(**{"edges": False, "username": None, "password": None, **kw})


def test_comptes_edges_un_par_etage():
    env = {"MQTT_PI_ETAGE_1_PASSWORD": "a" * 12, "MQTT_PI_ETAGE_2_PASSWORD": "b" * 12,
           "MQTT_PI_ETAGE_3_PASSWORD": "c" * 12}
    links = S.plan_links(args(edges=True), ROOMS, env)
    assert [(a, r) for a, _, r in links] == [("pi-etage-1", ["101"]), ("pi-etage-2", ["201"]), ("pi-etage-3", ["301"])]


def test_comptes_edges_repli_sur_sbe_device():
    env = {"MQTT_PI_ETAGE_1_PASSWORD": "a" * 12, "MQTT_DEVICE_PASSWORD": "d" * 12}
    links = S.plan_links(args(edges=True), ROOMS, env)
    assert [(a, r) for a, _, r in links] == [("pi-etage-1", ["101"]), ("sbe-device", ["201", "301"])]
    with pytest.raises(SystemExit):
        S.plan_links(args(edges=True), ROOMS, {})


def test_compte_unique():
    assert S.plan_links(args(), ROOMS, {"MQTT_DEVICE_PASSWORD": "d" * 12})[0][:1] == ("sbe-device",)
    assert S.plan_links(args(username="pi-etage-2"), ["201"], {"MQTT_PI_ETAGE_2_PASSWORD": "p" * 12})[0][2] == ["201"]
    for bad in (args(username="pi-etage-2"), args(username="sbe-backend")):
        with pytest.raises(SystemExit):
            S.plan_links(bad, ROOMS, {"MQTT_PI_ETAGE_2_PASSWORD": "p" * 12, "MQTT_BACKEND_PASSWORD": "b" * 12})
    with pytest.raises(SystemExit):
        S.plan_links(args(), ROOMS, {})


def test_options_par_defaut():
    parsed = S.parse_args([])
    assert parsed.rooms == "101,201,301" and parsed.building == "building-1" and parsed.port == 1883
    assert S.parse_args(["--tls", "--watch"]).watch.endswith("inbox") and S.parse_args(["--tls"]).port == 8883
    with pytest.raises(SystemExit):
        S.parse_args(["--interval", "0"])
