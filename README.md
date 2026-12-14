# 🏢 Smart Building Emergency System (SBE)

<div align="center">

![Project Status](https://img.shields.io/badge/status-production-success)
![SSL Rating](https://img.shields.io/badge/SSL-A+-brightgreen)
![TLS Version](https://img.shields.io/badge/TLS-1.3-blue)
![WildFly](https://img.shields.io/badge/WildFly-42.0.1.Final-red)
![Java](https://img.shields.io/badge/Java-21-orange)
![Angular](https://img.shields.io/badge/Angular-PWA-dd0031)
![MQTT](https://img.shields.io/badge/MQTT-HiveMQ%20TLS%208883-008080)
![MongoDB](https://img.shields.io/badge/Database-MongoDB-green)
![Ollama](https://img.shields.io/badge/AI-Ollama%20%7C%20LangChain4j-purple)

**Plateforme IoT cloud-native de surveillance et de gestion des urgences en bâtiment intelligent (Incendie & Fuite de Gaz), avec Passerelle Edge, MLOps, Agent IA local, OAuth2/OIDC PKCE et déploiement automatisé sur AWS.**

*Module : Cloud of Things (COT) · SUP'COM 2026/2027*

[Front Office](https://www.sbe-team.me) • [Back Office](https://admin.sbe-team.me) • [OIDC Discovery](https://iam.sbe-team.me/iam/api/oauth2/.well-known/openid-configuration) • [API Docs](#api-documentation)

</div>

---

## 📋 Table of Contents

- [Overview](#overview)
- [Team & Roles](#team--roles)
- [Architecture](#architecture)
- [Technology Stack](#technology-stack)
- [Live Deployment](#live-deployment)
- [Project Structure](#project-structure)
- [API Documentation](#api-documentation)
- [Authentication & Authorization](#authentication--authorization)
- [IoT Integration & Edge](#iot-integration--edge)
- [Security](#security)
- [Deployment & CI/CD](#deployment--cicd)
- [Testing](#testing)
- [Contributing](#contributing)

---

## 🌟 Overview

**Smart Building Emergency (SBE)** is an enterprise-grade, distributed IoT platform designed to detect, analyze, and manage critical building emergencies (fires, toxic gas leaks, abnormal temperature/smoke spikes) in real time across multi-floor smart buildings.

### Key Highlights

- 📊 **Real-time Monitoring** — Live sensor telemetry and incident streaming via WebSocket (`/api/ws/events`)
- 🔔 **Smart Alerts & Web Push** — Instant incident alerts + browser Push Notifications (VAPID)
- 🔐 **Enterprise Security** — OAuth 2.0 / OIDC Authorization Code Flow with **PKCE (S256)** & **RS256** asymmetric JWT signing
- 📱 **Dual Angular PWAs** — Dedicated **Front Office** (Occupants) and **Back Office** (Admins) installable offline-ready apps
- 🔌 **Secure MQTT v5 / TLS** — HiveMQ broker on port `8883` with CA verification & File RBAC topic isolation
- 🤖 **MLOps & Local AI Agent** — Anomaly detection (`sbe-ml`) + LangChain4j & Ollama (`llama3.2:3b`) assistant for emergency analysis
- 🚀 **CI/CD on AWS EC2** — Automated Maven + Angular builds and zero-downtime deployment with automatic rollback

---

## 👥 Team & Roles

| Member | Role | Responsibilities |
| :--- | :--- | :--- |
| **Inès Besbes** | Personne 1 | IoT Edge (Raspberry Pi / Node-RED), HiveMQ TLS & RBAC, MLOps (`sbe-ml`), AWS Infrastructure, CI/CD & Self-hosted Runner |
| **Nesrine Hamrouni** | Personne 2 | Middleware Jakarta EE (WildFly 42), Security IAM (OAuth2 PKCE / OIDC RS256), REST APIs, WebSocket, LLMOps (LangChain4j / Ollama) |
| **Rihem Ben Souissi** | Personne 3 | Angular PWAs (Front Office & Back Office), Interactive Building Map, OIDC PKCE Client Integration, Web Push UI, Nginx SSL |

---

## 🏗️ Architecture

```
┌─────────────────────────────────────────────────────────────────┐
│                         User Clients                            │
│        Front Office PWA                  Back Office PWA        │
│       (www.sbe-team.me)                 (admin.sbe-team.me)     │
└───────────────┬─────────────────────────────────┬───────────────┘
                │                                 │
                └────────────────┬────────────────┘
                                 │
                           HTTPS (TLS 1.3 + HSTS)
                                 │
                ┌────────────────▼────────────────┐
                │      Nginx Reverse Proxy        │
                │   SSL Termination (Let's Encrypt)│
                └────────────────┬────────────────┘
                                 │
        ┌────────────────────────┼────────────────────────┐
        │                        │                        │
┌───────▼────────┐      ┌────────▼────────┐      ┌────────▼────────┐
│  Static PWAs   │      │   IAM Service   │      │   API Service   │
│  /var/opt/     │      │  (WildFly 42)   │      │  (WildFly 42)   │
│  wildfly/www   │      │  /iam (RS256)   │      │  /api + /ws     │
└────────────────┘      └────────┬────────┘      └────────┬────────┘
                                 │                        │
                    ┌────────────┴────────────────────────┼───────────┐
                    │                                     │           │
           ┌────────▼────────┐                   ┌────────▼───┐  ┌────▼──────┐
           │    MongoDB      │                   │   HiveMQ   │  │  sbe-ml   │
           │  127.0.0.1:27017│                   │ TLS :8883  │  │  / Ollama │
           └─────────────────┘                   └──────▲─────┘  └───────────┘
                                                        │
                                                 MQTT / TLS 8883
                                                        │
                                                 ┌──────┴──────┐
                                                 │ Edge / Pi   │
                                                 │  Node-RED   │
                                                 └─────────────┘
```

---

## 🛠️ Technology Stack

### Backend & Middleware
| Technology | Version | Purpose |
| :--- | :--- | :--- |
| **WildFly** | 42.0.1.Final | Jakarta EE 10 application server |
| **Java** | 21 | Runtime & compilation |
| **JAX-RS (RESTEasy)** | 3.1 | RESTful web services |
| **Eclipse JNoSQL** | — | MongoDB integration |
| **Eclipse Paho** | — | MQTT TLS client (`MqttListener`) |
| **LangChain4j / Ollama** | `llama3.2:3b` | Local AI agent & incident explanation |
| **WebSocket (JSR 356)** | — | Real-time event broadcasting (`/ws/events`) |

### Frontend
| Technology | Purpose |
| :--- | :--- |
| **Angular** | Front Office & Back Office SPAs |
| **PWA / Service Workers** | Offline capability & VAPID Web Push notifications |
| **Web Crypto API** | Client-side OAuth2 PKCE (`S256`) |

### Data, Messaging & Infrastructure
| Service | Purpose |
| :--- | :--- |
| **MongoDB** | NoSQL database (`localhost:27017`, authenticated) |
| **HiveMQ** | MQTT broker over TLS (`8883`) with File RBAC |
| **Nginx** | Reverse proxy, SSL termination & HSTS (`A+` rating) |
| **Let's Encrypt (Certbot)** | Automated SSL/TLS certificates |
| **AWS EC2 (`eu-north-1`)** | Ubuntu Server (`m7i-flex.large`, Elastic IP `13.62.97.65`) |
| **GitHub Actions** | Automated CI/CD (`tests.yml` & `deploy.yml` + `sbe-server` runner) |

---

## 🌐 Live Deployment

### Production URLs

| Service | URL | Status |
| :--- | :--- | :--- |
| **Front Office (Occupants)** | https://www.sbe-team.me | ![Status](https://img.shields.io/badge/status-online-success) |
| **Back Office (Admins)** | https://admin.sbe-team.me | ![Status](https://img.shields.io/badge/status-online-success) |
| **API Service** | https://api.sbe-team.me/api | ![Status](https://img.shields.io/badge/status-online-success) |
| **IAM / OIDC Provider** | https://iam.sbe-team.me/iam | ![Status](https://img.shields.io/badge/status-online-success) |
| **MQTT Broker (TLS)** | `mqtt.sbe-team.me:8883` | ![Status](https://img.shields.io/badge/status-online-success) |

### Infrastructure Summary
- **Cloud**: AWS EC2 (`13.62.97.65` Elastic IP)
- **SSL/TLS Grade**: **A+** on Qualys SSL Labs (`www.sbe-team.me` & `admin.sbe-team.me`)
- **Open Ports**: `80` (HTTP redirect), `443` (HTTPS), `8883` (MQTTS). Internal ports (`8080`, `9990`, `27017`, `1883`, `11434`) remain closed to the Internet.

---

## 📁 Project Structure

```
SmartBuildingEmergency/
├── middleware/
│   ├── api/                         # Core API WAR (buildings, sensors, incidents, AI, WS, Push)
│   └── iam/                         # IAM WAR (OAuth2 PKCE, OIDC Discovery, JWKS, RS256)
├── frontends/
│   ├── frontoffice/                 # Occupant Angular PWA
│   └── backoffice/                  # Admin Angular PWA
├── infra/
│   └── mqtt/                        # HiveMQ RBAC config, TLS certificates & tls-report scripts
├── ml/                              # sbe-ml anomaly detection service & Ollama checks
├── deploy/
│   ├── ci/                          # build-artifacts.sh
│   ├── server/                      # bootstrap.sh, install-wildfly.sh, install-runner.sh, deploy-app.sh, add-ssh-key.sh
│   ├── wildfly-config/              # JBoss CLI scripts & *-prod.properties
│   ├── audit_securite.py            # Automated HTTPS, HSTS, CAA & MQTT TLS audit
│   ├── check_ports.py               # Public/internal port verification
│   ├── CI-CD.md                     # CI/CD pipeline documentation
│   └── README.md                    # Infrastructure & deployment guide
├── .github/workflows/
│   ├── tests.yml                    # Automated test suite
│   └── deploy.yml                   # Build & deploy pipeline (sbe-server runner)
├── pom.xml                          # Parent Maven POM
├── CONTRIBUTING.md                  # Team & contribution guidelines
└── README.md                        # This file
```

---

## 📡 API Documentation

### IAM / OIDC Endpoints (`https://iam.sbe-team.me/iam/api/oauth2`)

| Method | Endpoint | Description | Auth |
| :--- | :--- | :--- | :--- |
| `GET` | `/.well-known/openid-configuration` | OpenID Connect Discovery | Public |
| `GET` | `/jwks` | RSA Public Keys (`RS256`) | Public |
| `GET` | `/authorize` | OAuth2 Authorization (PKCE `S256`) | Public |
| `POST` | `/token` | Token exchange (`code_verifier`) | Public |
| `POST` | `/revoke` | Token revocation | Public |

### API Service Endpoints (`https://api.sbe-team.me/api`)

| Method | Endpoint | Description | Auth |
| :--- | :--- | :--- | :--- |
| `GET` | `/buildings` | List buildings | Bearer JWT (`401` if missing) |
| `GET` | `/buildings/{id}/rooms` | List rooms in building | Bearer JWT |
| `GET` | `/buildings/{id}/status` | Building emergency status | Bearer JWT |
| `GET` | `/sensors` | List sensors | Bearer JWT |
| `GET` | `/readings` | Sensor readings | Bearer JWT |
| `GET` | `/incidents` | List incidents | Bearer JWT |
| `PUT` | `/incidents/{id}` | Update incident status | Bearer JWT (Admin) |
| `GET` | `/push/public-key` | VAPID Public Key for Web Push | Public |
| `POST` | `/push/subscriptions` | Register PWA Push subscription | Bearer JWT |
| `POST` | `/ai/explain-incident` | AI incident explanation | Bearer JWT |
| `POST` | `/ai/ask` | Ask AI assistant | Bearer JWT |
| `WS` | `/ws/events` | Real-time telemetry & alerts | WebSocket |

---

## 🔐 Authentication & Authorization

The platform implements **OAuth 2.0 Authorization Code Flow with PKCE (`S256`)** and asymmetric **RS256** JWT signing:

1. The Angular PWA generates a `code_verifier` and `code_challenge` (`SHA-256`) and redirects to `https://iam.sbe-team.me/iam/api/oauth2/authorize`.
2. After login, the user is redirected back to `/callback` (`https://www.sbe-team.me/callback` or `https://admin.sbe-team.me/callback`) with an authorization `code`.
3. The PWA exchanges `code` + `code_verifier` at `/token` for a signed `RS256` JWT.
4. `api.war` validates incoming JWTs against `/jwks` and enforces role-based access (`ADMIN` vs `OCCUPANT`).
5. **Production Key Management**: The RSA keystore (`/opt/sbe/secrets/oidc-keystore.p12`) is generated directly on the AWS server (`chmod 600`, owned by `wildfly`) and loaded via environment variables (`/opt/sbe/wildfly-app.env`). No private keys are stored in Git.

---

## 🔌 IoT Integration & Edge

- **Broker**: HiveMQ running in Docker, exposed exclusively over **TLS 8883** (`mqtt.sbe-team.me:8883`).
- **Authentication & Isolation**: HiveMQ File RBAC gives each floor Edge its own account (`pi-etage-1/2/3`), limited to its own room (`building-1/101`, `201`, `301`), isolated from the backend (`sbe-backend`) and ML (`sbe-ml`) accounts.
- **Edge Processing**: Raspberry Pi / Node-RED gateways pre-process sensor telemetry (`smartbuilding/#`) before forwarding to the broker.
- **Edge ML (`sbe-ml-edge`)**: a Raspberry Pi receives the 3 floors' readings and publishes the ML risk score back to the broker (`iot/edge-pi/`).
- **Simulator & actuators**: `iot/simulator/` plays the 3 Edge clients, runs scenario files dropped in a watched folder, and drives the relay (siren, ventilation) and servo (gas valve, emergency exit) actuators, with a live dashboard on `http://localhost:8090`. Demo runbooks: `docs/demo/`.

---

## 🛡️ Security

- ✅ **SSL Labs `A+` Rating** on both `www.sbe-team.me` and `admin.sbe-team.me`
- ✅ **TLS 1.3** & **HSTS** (`Strict-Transport-Security: max-age=63072000; includeSubDomains; preload`, sent by Undertow; preload-list submission pending, see `deploy/README.md`)
- ✅ **DNS CAA Records** restricting certificate issuance to `letsencrypt.org`
- ✅ **OAuth2 PKCE (`S256`) + RS256** asymmetric token verification
- ✅ **401 Enforcement** on all protected REST endpoints
- ✅ **Network Isolation**: WildFly binds only to `127.0.0.1:8080`; MongoDB binds to `127.0.0.1:27017`
- ✅ **Private SSH Tunneling**: Per-person Ed25519 SSH keys (`add-ssh-key.sh`) & Tailscale access

---

## 🚀 Deployment & CI/CD

Automated builds and deployments are managed by GitHub Actions (`.github/workflows/deploy.yml`):

1. **Build (`ubuntu-latest`)**:
   - `mvn -B -ntp package` builds `api.war` and `iam.war` and runs JUnit tests.
   - `deploy/ci/build-artifacts.sh` compiles both Angular PWAs (`frontoffice` and `backoffice`).
2. **Deploy (`[self-hosted, sbe-server]`)**:
   - Triggered on `main` when `SBE_DEPLOY_ENABLED == 'true'`.
   - `deploy/server/deploy-app.sh` deploys the WARs into WildFly's scanner, updates PWAs, checks HTTP health, and **automatically rolls back** to the previous release on any failure.



---

## 🧪 Testing

### Automated tests (workflow « Tests », `.github/workflows/tests.yml`)

Test files live on the **`tests`** branch only (supervisor's rule); the workflow takes the code of
`main`, lays the `tests` branch on top, then runs Maven and pytest. To run the same thing locally:

```bash
# Java (JUnit 5), from the repository root
mvn -B -ntp -f middleware/pom.xml verify

# Python (pytest), with the tests of the "tests" branch laid on the code
git worktree add ../sbe-tests tests            # once
cp -r ../sbe-tests/{infra,iot,deploy} .        # or: git checkout tests -- infra/mqtt/tests iot/*/tests deploy/tests (then git reset)
python -m pip install -r iot/mlops/requirements-docker.txt "pytest==9.2.0"
python -m pytest -q infra/mqtt/tests iot/mlops/tests iot/llm/tests iot/simulator/tests deploy/tests
```

`deploy/tests` (deploy-app.sh, rollback) only runs on Linux (bash, git, curl, flock); it is skipped on Windows.

### Production checks

```powershell
# OIDC Discovery & JWKS
curl.exe -sS https://iam.sbe-team.me/iam/api/oauth2/.well-known/openid-configuration
curl.exe -sS https://iam.sbe-team.me/iam/api/oauth2/jwks

# Protected API check (must return 401 Unauthorized)
curl.exe -i https://api.sbe-team.me/api/buildings
curl.exe -i https://api.sbe-team.me/api/incidents

# Public VAPID key check (must return 200 OK)
curl.exe -i https://api.sbe-team.me/api/push/public-key
```

---

