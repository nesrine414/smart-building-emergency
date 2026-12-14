# AGENTS.md — Smart Building Emergency (SBE)

> Compact reference for AI agents working in this repo. Only non-obvious, high-signal facts included.

---

## Repository Overview

Multi-component IoT platform for building emergency monitoring (fire, gas leaks). Three main pillars:

| Component | Tech | Location |
|-----------|------|----------|
| **Middleware** (2 WARs) | Java 21, Jakarta EE 11, WildFly 42, Maven | `middleware/` |
| **Frontends** (2 PWAs) | Angular 21, PWA, VAPID Push | `frontends/{frontoffice,backoffice}/` |
| **IoT / ML / LLM** | Python, MQTT (HiveMQ TLS), scikit-learn, Ollama | `iot/`, `infra/mqtt/` |

Production runs on **AWS EC2 (Ubuntu 24.04)** with **Nginx → WildFly/Undertow (HTTPS, TLS 1.3, HSTS preload)**.

---

## Key Commands

### Java / Maven (from `middleware/`)

```bash
# Run all tests (JUnit 5)
mvn -B -ntp verify

# Build WARs (api.war, iam.war) — tests already run
mvn -DskipTests package

# Single module test
mvn -B -ntp verify -pl core
mvn -B -ntp verify -pl api
mvn -B -ntp verify -pl iam
```

### Frontends (Angular 21, Node 22)

```bash
# Install deps (both apps)
cd frontends/frontoffice && npm ci
cd frontends/backoffice && npm ci

# Dev server
npm run start              # ng serve

# Production build (outputs to dist/<project>/browser/)
npm run build

# Verify production build (no network)
node frontends/tools/verify-build.mjs [output-dir]

# Run unit tests
npm run test               # ng test
npm run test:realtime      # node --test tests/*.test.ts
```

### Python (IoT / ML / LLM)

```bash
# ML anomaly detection (iot/mlops/)
cd iot/mlops
python -m venv .venv && source .venv/bin/activate
pip install -r requirements.txt
python -m pytest -q tests           # 27 tests
python train.py --notes "..."       # trains model, writes models/model-vN.joblib
python infer.py --tls               # publishes RISK scores to MQTT

# Simulator (iot/simulator/) — building-1, rooms 101/201/301 (never bld-01/room-*)
cd iot/simulator
pip install -r requirements.txt
python simulator.py --tls --scenario fire
python simulator.py --tls --edges --watch      # 3 MQTT accounts pi-etage-1/2/3 + plays files dropped in scenarios/inbox
                                               # actuator dashboard (relays K1/K2, servos S1/S2): http://localhost:8090
.\demo\multi-edge.ps1 [-Demo10min]             # same, against the production broker
python check_floors.py                         # on the server: readings per floor in MongoDB (exit 1 if a floor is silent)
python -m pytest -q tests                      # tests live on the `tests` branch (see CI below)

# LLM / Ollama check (iot/llm/)
python iot/llm/check_ollama.py --model qwen2.5:7b --runs 5
```

### MQTT / HiveMQ Security (infra/mqtt/)

```bash
# One-time setup (from repo root)
python infra/mqtt/gen_credentials.py --init-env   # creates .env with random secrets
powershell -ExecutionPolicy Bypass -File infra/mqtt/install-rbac.ps1
powershell -ExecutionPolicy Bypass -File infra/mqtt/gen-certs.ps1
python infra/mqtt/gen_credentials.py              # generates rbac/credentials.xml
docker compose -f docker-compose.yml -f docker-compose.secure.yml up -d --force-recreate hivemq
python infra/mqtt/check_mqtt_security.py          # 26 checks, must all pass
```

### Docker Compose (local dev vs prod)

```bash
# Local dev (all ports exposed)
docker compose up -d

# Production stack (MongoDB on 127.0.0.1, HiveMQ TLS-only 8883, sbe-ml service)
docker compose -f docker-compose.yml -f docker-compose.secure.yml -f docker-compose.prod.yml up -d
# Shortcut:
bash deploy/compose.sh up -d
```

---

## Build / Test Order (CI Pipeline)

From `.github/workflows/deploy.yml` (mirrored in `deploy/CI-CD.md`):

1. **Tests** (parallel):
   - `mvn -B -ntp verify` (JDK 21)
   - `pytest` on `infra/mqtt/tests`, `iot/mlops/tests`, `iot/llm/tests`, `deploy/tests`
   - Test files live **only on the `tests` branch** (worktree e.g. `../sbe-tests`); CI overlays them on main's code.
     `.git/info/exclude` hides the test dirs in main's tree: use `git add -f` when committing on `tests`.
     The test list is in `.github/workflows/tests.yml` (also `iot/simulator/tests`).
2. **Build** (only if tests pass):
   - `mvn -DskipTests package` → `api.war`, `iam.war`
   - `npm ci && npm run build -- --configuration production` (both PWAs)
3. **Deploy** (on `main` only, self-hosted runner `sbe-server`):
   - `deploy/server/deploy-app.sh` → atomic deploy with auto-rollback

> **Never skip tests before build.** CI fails fast on any test failure.

### Server deploy gotchas (learned 2026-12-14)
- Server checkout: `/opt/sbe/smart-building-emergency` (user `sbe`), `.env` -> `/opt/sbe/.env`. deploy-app.sh refuses
  to run if `git status` is dirty there (`core.fileMode false` is set: chmod alone no longer counts).
- A push to main that touches `docker-compose*.yml` or `iot/mlops/` runs `compose up -d --build` on the server
  (all non-profile services). `infra/mqtt` changes are NOT applied: run `gen_credentials.py` by hand (HiveMQ reloads in 60 s).
- **Disk is 28 GB and nearly full** (100 % on 2026-12-14 evening, 1.8 GB free after removing an old rotated
  `/var/log/syslog.1`). Never add a big image to the default services: the Docker Ollama (8-9 GB) stays behind the
  `ollama` profile until the EBS volume is enlarged (AWS console: Nesrine only); MCP server is behind the `mcp` profile.
  WildFly's stdout is duplicated into syslog, so syslog grows fast during deploy trouble. Check `df -h /` first.
- Every push to `main` deploys (no paths filter): with a dirty server checkout the deploy job fails. Push docs to a
  branch while the server checkout is dirty.
- `iot/mlops/models/registry.json` is tracked (current = v2) but `.joblib` files are not: `model-v2.joblib` exists
  only on the server. Do not retrain there (it rewrites registry.json → dirty checkout → deploys refused).
- Rollback restores WARs/PWAs first, then Docker; `put_war` verifies the copy (a full disk once produced an empty iam.war).
- Post-deploy checks: `bash deploy/server/check-reboot.sh`, `python infra/mqtt/check_mqtt_security.py --host localhost`.
- **One unresolved incident per room and type** (`IncidentDetectionService.applyDetection`): while one is OPEN or
  ACKNOWLEDGED, a new detection of the same type sends NO actuator command (only the Edge's 10 s local reflex reacts).
  Resolve rehearsal incidents in the Back Office before a demo. WildFly log: `/opt/wildfly/standalone/log/server.log` (UTC).

---

## Critical Conventions & Gotchas

### Java / WildFly
- **Java version**: 21 (compile target 17 in parent POM, but runtime is 21)
- **WildFly 42.0.1.Final** provides Jakarta EE 11, RESTEasy, Yasson, MicroProfile at runtime — **do not bundle** these in WARs (scope `provided` or `test` only).
- **Core module** (`middleware/core/`) is a shared JAR dependency for both `api.war` and `iam.war`.
- **MongoDB**: Eclipse JNoSQL (Jakarta Data) + MongoDB sync driver. Connection string uses `authSource=admin`.
- **MQTT**: Eclipse Paho client in `api.war` connects to `ssl://localhost:8883` with truststore. Env vars loaded via `infra/mqtt/backend-env.ps1` (or `.sh`).
- **OIDC / JWT**: RS256 asymmetric signing. Keystore at `/opt/sbe/secrets/oidc-keystore.p12` (generated on server, **never in Git**). JWKS endpoint at `/iam/api/oauth2/jwks`.

### Frontends (Angular PWAs)
- **Static builds only** — no SSR, no server target. Verified by `verify-build.mjs` (checks `build.options.server/ssr/prerender` absent).
- **Production URLs hardcoded** in `environment.prod.ts`: `https://api.sbe-team.me/api`, `https://iam.sbe-team.me/iam/api`, `wss://api.sbe-team.me/api/ws/events`.
- **PKCE S256** logic embedded in bundle (`code_challenge_method`, `S256`, `SHA-256`, `code_verifier`, `state`).
- **No relative `/api` or `/iam/api` paths** in production bundle — must be absolute HTTPS/WSS URLs.
- **Undertow SPA fallback** serves `/index.html` for extensionless paths. Build must not output files without extensions (checked by `verify-build.mjs`).
- **Service Worker** (`ngsw.json`) must precache `index.html` and `manifest.webmanifest`, **no API data groups**.
- **VAPID public key** fetched from `/api/push/public-key` (public endpoint).

### MQTT / HiveMQ
- **Port 8883 only in production** (TLS). Port 1883 is transitional.
- **File RBAC extension** isolates three accounts:
  - `sbe-backend` → pub `smartbuilding/+/+/cmd`, sub `smartbuilding/#`
  - `sbe-device` → pub measurements + `actuator`, sub `smartbuilding/+/+/cmd`
  - `sbe-ml` → pub `smartbuilding/+/+/RISK`, sub 5 measurement types
  - `pi-etage-1/2/3` → one Edge per floor, exact topics of `building-1/101`, `/201`, `/301` only (no wildcards).
    Defined in `EDGE_ACCOUNTS` (gen_credentials.py), mirrored by `EdgeRegistry.LOCATIONS_BY_EDGE` (Java; a test checks both match).
  - `MQTT_DEVICE_SCOPE` (.env, optional) limits `sbe-device` to listed rooms; keep `bld-test/room-check` in it
    (used by `check_mqtt_security.py`).
- MQTT client IDs must be unique: two clients with the same ID kick each other off in a loop
  (infer.py uses `sbe-ml-infer-<edgeId>-<random>`).
- **Certificates**: Local CA (`infra/mqtt/certs/ca.pem`), broker cert with SANs for `localhost` and `mqtt.<domain>`. Truststore for Java clients at `infra/mqtt/certs/truststore.jks`.
- **Secrets in `.env`** (never committed): `MQTT_KEYSTORE_PASSWORD`, `MQTT_DEVICE_PASSWORD`, `MQTT_ML_PASSWORD`, `MONGO_ROOT_PASSWORD`, etc. Generated by `gen_credentials.py --init-env`.

### ML (iot/mlops/)
- **Time-series split**: 10-min blocks, 20% test, 60s gap around test blocks (no leakage).
- **Monotonic RandomForest** (scikit-learn ≥1.4): more gas/smoke/heat → never lower risk.
- **Model versioning**: `models/model-vN.joblib`, `metrics-vN.json`, `registry.json` (tracks `current`). Never commit `.joblib`; regenerate via `train.py` (fixed `random_state=42`).
- **Inference service** (`infer.py`) runs in Docker (`sbe-ml` container) with healthcheck writing timestamp to `/tmp/sbe-ml-health`.
- `edgeId` on RISK messages: `sbe-ml-cloud` (server) or `sbe-ml-edge` (Raspberry Pi, `iot/edge-pi/`: install.sh, check.sh).
  The Pi keeps its own model in `iot/edge-pi/models/` (git-ignored, trained on the Pi by install.sh when the `.joblib`
  is missing); never point it at `iot/mlops/models/` (tracked registry.json names a v2 that a fresh clone lacks).
- Raspberry Pi: `ssh pi` (user `ines`). Its hostname `Raspberry4` may not resolve on the LAN: find it with
  `Get-NetNeighbor -AddressFamily IPv4 | Where-Object LinkLayerAddress -like 'E4-5F-01*'` and put the IP in `~/.ssh/config`.

### LLM / Ollama (iot/llm/)
- **Model must support `tools` capability** (checked via `/api/show`). Recommended: `qwen2.5:7b` (16 GB RAM) or `llama3.2:3b` (8 GB).
- **Production**: the Docker Ollama (compose profile `ollama`) is NOT used (disk too small). On 2026-12-14 a teammate
  installed Ollama **natively** on the server (systemd `ollama`, 127.0.0.1:11434, models `llama3.2:1b`, `qwen2.5:1.5b`);
  work in progress, not documented in `deploy/DOCKER-PROD.md` yet. Its CUDA libs (`/usr/local/lib/ollama/cuda_v12|13`,
  2.5 GB) are useless on this GPU-less VM.
- **First call is slow** (model load). `check_ollama.py` measures cold/warm latency and suggests agent timeout (3× max latency, min 30s).
- **Three tools** exposed to agent: `getRecentReadings`, `getRoomEvacuationExit`, `getRiskScore`.

---

## Project Structure (High-Level)

```
SmartBuildingEmergency/
├── middleware/
│   ├── core/           # Shared JAR (entities, repos, services, security)
│   ├── api/            # REST API WAR (/api, /ws/events, AI, Push)
│   └── iam/            # IAM WAR (OAuth2 PKCE, OIDC, JWKS, RS256)
├── frontends/
│   ├── frontoffice/    # Occupant PWA (client-pwa) → www.sbe-team.me
│   └── backoffice/     # Admin PWA (admin-pwa)   → admin.sbe-team.me
├── iot/
│   ├── mlops/          # Anomaly detection (train/infer, Docker, pytest)
│   ├── simulator/      # MQTT sensor simulator (gas, fire scenarios)
│   └── llm/            # Ollama tool-calling verification
├── infra/mqtt/         # HiveMQ TLS, File RBAC, certs, gen_credentials
├── deploy/
│   ├── ci/build-artifacts.sh   # CI build script (Maven + npm)
│   ├── server/deploy-app.sh    # Atomic deploy with rollback
│   └── wildfly-config/         # JBoss CLI scripts for Undertow hosts
├── docker-compose.yml          # Local dev (MongoDB 27017, HiveMQ 1883, Node-RED 1880)
├── docker-compose.secure.yml   # HiveMQ TLS 8883 + RBAC extension
├── docker-compose.prod.yml     # Prod overrides (127.0.0.1 ports, sbe-ml service)
└── .github/workflows/          # deploy.yml, tests.yml (not in repo root!)
```

> **Note**: `.github/workflows/` exists in the real repo but may not appear in local glob due to gitignore. The CI/CD logic is documented in `deploy/CI-CD.md`.

---

## Environment & Secrets

| File | Purpose | Committed? |
|------|---------|------------|
| `.env` (repo root) | All runtime secrets (MQTT passwords, MongoDB, VAPID, etc.) | **No** — generated by `gen_credentials.py --init-env`, shared privately |
| `/opt/sbe/.env` (server) | Symlink to repo `.env` for Docker Compose | No |
| `/opt/sbe/wildfly-mqtt.env` | MQTT env vars for WildFly service | No |
| `/opt/sbe/wildfly-https.env` | HTTPS keystore password for WildFly | No |
| `/opt/sbe/secrets/oidc-keystore.p12` | RSA keystore for RS256 JWT signing | No |
| `/opt/sbe/secrets/wildfly-https.p12` | Let's Encrypt PKCS#12 for Undertow HTTPS | No |

---

## Testing Checklist (Manual Verification)

From `README.md` and `deploy/CI-CD.md`:

```bash
# OIDC Discovery & JWKS
curl -sS https://iam.sbe-team.me/iam/api/oauth2/.well-known/openid-configuration
curl -sS https://iam.sbe-team.me/iam/api/oauth2/jwks

# Protected API (must return 401)
curl -i https://api.sbe-team.me/api/buildings
curl -i https://api.sbe-team.me/api/incidents

# Public VAPID key (must return 200)
curl -i https://api.sbe-team.me/api/push/public-key

# Production health (read-only, no auth)
node frontends/tools/check-production.mjs [output-dir]
```

---

## Common Failure Modes & Fixes

| Symptom | Cause | Fix |
|---------|-------|-----|
| `mvn verify` fails | Test depends on MongoDB/MQTT not running | Run `docker compose up -d` first, or check testcontainers config |
| `npm ci` fails | `package-lock.json` out of sync | Run `npm install` in affected PWA dir, commit lockfile |
| HiveMQ won't start | `credentials.xml` missing or `MQTT_KEYSTORE_PASSWORD` mismatch | Re-run `gen_credentials.py` then `gen-certs.ps1 -Force`, recreate container |
| `PKIX path building failed` (Java) | `MQTT_TRUSTSTORE` not set | Source `infra/mqtt/backend-env.ps1` before starting WildFly |
| WildFly deployment fails (`api.war.failed`) | Previous WAR not undeployed, or scanner issue | `undeploy api.war` via jboss-cli, check `standalone/deployments` perms |
| `check-production.mjs` FAIL on API URLs | Old PWA build deployed | Rebuild PWAs with `npm run build`, redeploy |
| `sbe-ml` unhealthy | Broker unreachable or `--exit-if-disconnected` triggered | Check `docker logs smart-building-sbe-ml`, verify HiveMQ healthy |

---

## References (In-Repo Documentation)

- `README.md` — Architecture, APIs, live URLs, team roles
- `deploy/README.md` — Server bootstrap, broker/ML deploy, WildFly TLS config
- `deploy/CI-CD.md` — Pipeline details, runner setup, rollback procedure
- `deploy/DOCKER-PROD.md` — Prod Docker services (JupyterLab via Tailscale, Ollama/MCP profiles), start/stop, VM Stop/Start test
- `iot/simulator/README.md`, `iot/edge-pi/README.md` — Multi-Edge simulator, actuators, Raspberry Pi sbe-ml-edge
- `docs/demo/DEMO-MULTI-EDGE.md`, `docs/demo/DEMO-ROLLBACK.md` — demo scripts, checklists, plan B
- `infra/mqtt/README.md` — MQTT security setup, troubleshooting table
- `iot/mlops/README.md` — Model training, conversion, MLOps cycle
- `iot/llm/README.md` — Ollama model selection, tool-calling verification
- `frontends/tools/verify-build.mjs` — Production build contract (run before deploy)
- `frontends/tools/check-production.mjs` — Live production verification (read-only)

---

## TL;DR for New Sessions

1. **Start here**: `README.md` → `deploy/README.md` → `deploy/CI-CD.md`
2. **Run tests first**: `mvn -B -ntp verify` (middleware) + `pytest` (iot/*/tests)
3. **Build**: `mvn -DskipTests package` + `npm run build` (both PWAs)
4. **Verify builds**: `node frontends/tools/verify-build.mjs`
5. **Deploy**: Push to `main` with `SBE_DEPLOY_ENABLED=true` (or run `deploy/server/deploy-app.sh` manually on server)
6. **Secrets**: Never commit `.env`, keystores, or `.joblib` models. Regenerate via provided scripts.