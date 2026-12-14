"""Le haché doit être identique à celui de l'outil officiel de l'extension HiveMQ File RBAC."""
import xml.etree.ElementTree as ET

import pytest

import gen_credentials as G

# Exemple officiel du README de l'extension (mot de passe "pass1"), reproduit aussi avec
# java -jar hivemq-file-rbac-extension-4.6.19.jar -p pass1 -s XSPQPtRLc3N1kHRGPP4hn92JW7emp8n9 -i 100
OFFICIAL_SALT = "XSPQPtRLc3N1kHRGPP4hn92JW7emp8n9"
OFFICIAL_HASH = ("WFNQUVB0UkxjM04xa0hSR1BQNGhuOTJKVzdlbXA4bjk=:100:FY12nwpUEbBK9EKQ/Aw/rQKSoA7jXsC0HKELwU2mLCVU"
                 "39bJVK0zf4NemuFeDOHPO4BW1nOjxi6NporkC6rUog==")

PASSWORDS = {"sbe-backend": "backend-secret-1", "sbe-device": "device-secret-22", "sbe-ml": "ml-secret-333",
             "pi-etage-1": "edge-secret-0001", "pi-etage-2": "edge-secret-0002", "pi-etage-3": "edge-secret-0003"}

READINGS = ("GAS", "SMOKE", "TEMPERATURE", "HUMIDITY", "MOTION")
# Contrat 5 complété (Multi-Edge) : un compte par Raspberry Pi, limité à UNE salle d'UN bâtiment.
# Identifiants harmonisés (Nesrine, 2026-12-10) : building-1 et salles 101, 201, 301 (plus de bld-01/room-*).
EDGES = {"pi-etage-1": ("edge_etage_1", "building-1", "101"),
         "pi-etage-2": ("edge_etage_2", "building-1", "201"),
         "pi-etage-3": ("edge_etage_3", "building-1", "301")}


def _roles(root):
    return {role.findtext("id"): {(p.findtext("activity"), p.findtext("topic")) for p in role.iter("permission")}
            for role in root.iter("role")}


def _room_permissions(building, room):
    return ({("PUBLISH", f"smartbuilding/{building}/{room}/{t}") for t in READINGS}
            | {("PUBLISH", f"smartbuilding/{building}/{room}/actuator"),
               ("SUBSCRIBE", f"smartbuilding/{building}/{room}/cmd")})


def test_identique_a_l_outil_officiel():
    assert G.hash_password("pass1", iterations=100, salt=OFFICIAL_SALT) == OFFICIAL_HASH


def test_verification_comme_hivemq():
    assert G.verify_password("pass1", OFFICIAL_HASH)
    assert not G.verify_password("pass2", OFFICIAL_HASH)
    assert not G.verify_password("pass1", "pas:un:hache")


def test_sel_aleatoire_a_chaque_hachage():
    assert G.hash_password("x" * 12, iterations=1000) != G.hash_password("x" * 12, iterations=1000)


def test_credentials_conformes_au_contrat_5():
    root = ET.fromstring(G.build_credentials_xml(PASSWORDS, iterations=1000).encode("utf-8"))
    users = {u.findtext("name"): u for u in root.iter("user")}
    assert set(users) == {"sbe-backend", "sbe-device", "sbe-ml", "pi-etage-1", "pi-etage-2", "pi-etage-3"}
    for name, user in users.items():
        assert G.verify_password(PASSWORDS[name], user.findtext("password"))
        assert PASSWORDS[name] not in G.build_credentials_xml(PASSWORDS, iterations=1000)

    roles = {}
    for role in root.iter("role"):
        roles[role.findtext("id")] = {(p.findtext("activity"), p.findtext("topic")) for p in role.iter("permission")}
    assert roles["backend"] == {("PUBLISH", "smartbuilding/+/+/cmd"), ("SUBSCRIBE", "smartbuilding/#")}
    assert ("PUBLISH", "smartbuilding/+/+/actuator") in roles["device"]
    assert ("SUBSCRIBE", "smartbuilding/+/+/cmd") in roles["device"]
    assert ("PUBLISH", "smartbuilding/+/+/cmd") not in roles["device"]
    assert roles["ml"] >= {("PUBLISH", "smartbuilding/+/+/RISK"), ("SUBSCRIBE", "smartbuilding/+/+/GAS")}
    assert not any(activity == "PUBLISH" and not topic.endswith("RISK") for activity, topic in roles["ml"])
    # Aucune publication "retained" autorisée
    for permission in root.iter("permission"):
        if permission.findtext("activity") == "PUBLISH":
            assert permission.findtext("retain") == "NOT_RETAINED"


def test_comptes_edge_limites_a_leur_salle_et_leur_batiment():
    root = ET.fromstring(G.build_credentials_xml(PASSWORDS, iterations=1000).encode("utf-8"))
    user_roles = {u.findtext("name"): u.findtext("roles/id") for u in root.iter("user")}
    roles = _roles(root)
    for account, (role, building, room) in EDGES.items():
        assert user_roles[account] == role
        # Exactement les droits de sa salle : ni joker, ni autre salle, ni commande, ni RISK.
        assert roles[role] == _room_permissions(building, room), account
        assert not any("+" in topic or "#" in topic for _, topic in roles[role])
    # Deux Edge ne partagent aucun topic.
    edge_roles = [roles[role] for role, _, _ in EDGES.values()]
    assert all(not (a & b) for i, a in enumerate(edge_roles) for b in edge_roles[i + 1:])


def test_mot_de_passe_edge_obligatoire(monkeypatch):
    for variable in ("MQTT_PI_ETAGE_1_PASSWORD", "MQTT_PI_ETAGE_2_PASSWORD", "MQTT_PI_ETAGE_3_PASSWORD"):
        monkeypatch.delenv(variable, raising=False)
    _, problems = G.collect_passwords({"MQTT_BACKEND_PASSWORD": "b" * 12, "MQTT_DEVICE_PASSWORD": "d" * 12,
                                       "MQTT_ML_PASSWORD": "m" * 12})
    assert "MQTT_PI_ETAGE_1_PASSWORD est vide" in " ".join(problems)


def test_portee_sbe_device_facultative():
    # Sans portée : droits historiques du contrat 5 (inchangés).
    default = _roles(ET.fromstring(G.build_credentials_xml(PASSWORDS, iterations=1000).encode("utf-8")))
    assert ("PUBLISH", "smartbuilding/+/+/actuator") in default["device"]
    # Avec portée : uniquement les salles listées, sans joker.
    scope = G.parse_device_scope("building-1/101, building-1/201")
    limited = _roles(ET.fromstring(G.build_credentials_xml(PASSWORDS, iterations=1000, device_scope=scope)
                                   .encode("utf-8")))
    assert limited["device"] == _room_permissions("building-1", "101") | _room_permissions("building-1", "201")
    assert G.parse_device_scope("") == []
    for invalid in ("building-1/+", "building-1/#", "+/101", "building-1", "building-1/101/GAS", "a b/101"):
        with pytest.raises(ValueError):
            G.parse_device_scope(invalid)


def test_comptes_edge_identiques_au_registre_du_backend():
    # Même table que EdgeRegistry.LOCATIONS_BY_EDGE (middleware/api) : edgeId -> bâtiment/salle.
    assert {name: f"{building}/{room}" for name, (_, _, room, building) in G.EDGE_ACCOUNTS.items()} == {
        "pi-etage-1": "building-1/101", "pi-etage-2": "building-1/201", "pi-etage-3": "building-1/301"}


def test_scope_invalide_dans_env_refuse(tmp_path):
    env = tmp_path / ".env"
    env.write_text("".join(f"{v}={c * 16}\n" for v, c in (
        ("MQTT_BACKEND_PASSWORD", "b"), ("MQTT_DEVICE_PASSWORD", "d"), ("MQTT_ML_PASSWORD", "m"),
        ("MQTT_PI_ETAGE_1_PASSWORD", "1"), ("MQTT_PI_ETAGE_2_PASSWORD", "2"), ("MQTT_PI_ETAGE_3_PASSWORD", "3")))
        + "MQTT_DEVICE_SCOPE=building-1/#\n", encoding="utf-8")
    out = tmp_path / "c.xml"
    assert G.main(["--env-file", str(env), "--output", str(out), "--iterations", "10000"]) == 1
    assert not out.exists()


def test_mots_de_passe_refuses_si_vides_courts_ou_identiques(monkeypatch):
    for variable in ("MQTT_BACKEND_PASSWORD", "MQTT_DEVICE_PASSWORD", "MQTT_ML_PASSWORD"):
        monkeypatch.delenv(variable, raising=False)
    _, problems = G.collect_passwords({"MQTT_BACKEND_PASSWORD": "court", "MQTT_DEVICE_PASSWORD": "",
                                       "MQTT_ML_PASSWORD": "court"})
    text = " ".join(problems)
    assert "MQTT_DEVICE_PASSWORD est vide" in text
    assert "moins de 12" in text
    assert "même mot de passe" in text


def test_init_env_ne_remplace_pas_les_valeurs_existantes(tmp_path):
    (tmp_path / ".env.example").write_text("# commentaire\nMQTT_DEVICE_PASSWORD=\nMQTT_ML_PASSWORD=\nAUTRE=\n",
                                           encoding="utf-8")
    env = tmp_path / ".env"
    G.init_env(env, tmp_path / ".env.example")
    first = G.read_env_file(env)
    assert len(first["MQTT_DEVICE_PASSWORD"]) == 24 and first["AUTRE"] == ""
    G.init_env(env, tmp_path / ".env.example")
    assert G.read_env_file(env) == first
    assert env.read_text(encoding="utf-8").startswith("# commentaire")


def test_lecture_env_avec_guillemets(tmp_path):
    env = tmp_path / ".env"
    env.write_text('A="valeur 1"\nB=\'deux\'\n# C=non\nD = quatre\n', encoding="utf-8")
    assert G.read_env_file(env) == {"A": "valeur 1", "B": "deux", "D": "quatre"}


def test_iterations_trop_faibles_refusees(tmp_path):
    with pytest.raises(SystemExit):
        G.main(["--iterations", "100", "--env-file", str(tmp_path / ".env"), "--output", str(tmp_path / "c.xml")])
