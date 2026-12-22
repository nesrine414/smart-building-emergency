# Smart Building Emergency (SBE)

<div align="center">

![Java](https://img.shields.io/badge/Java-21-orange)
![WildFly](https://img.shields.io/badge/WildFly-42.0.1.Final-red)
![Angular](https://img.shields.io/badge/Angular-21-dd0031)
![MQTT](https://img.shields.io/badge/MQTT-HiveMQ%20TLS%208883-008080)
![Database](https://img.shields.io/badge/Database-MongoDB-green)
![AI](https://img.shields.io/badge/AI-Ollama%20%2B%20MCP-purple)

**An IoT platform for monitoring building conditions, managing incidents, and supporting emergency response.**

[Occupant app](https://www.sbe-team.me) · [Administrator app](https://admin.sbe-team.me) · [API](https://api.sbe-team.me/api) · [OIDC discovery](https://iam.sbe-team.me/iam/api/oauth2/.well-known/openid-configuration)

Cloud of Things project · SUP'COM 2026-2027

</div>

## Table of Contents

- [Overview](#overview)
- [Features](#features)
- [Architecture](#architecture)
- [Technology Stack](#technology-stack)
- [Production Services](#production-services)
- [Getting Started](#getting-started)
- [Project Structure](#project-structure)
- [API Documentation](#api-documentation)
- [Authentication and Authorization](#authentication-and-authorization)
- [IoT Integration](#iot-integration)
- [Machine Learning and AI](#machine-learning-and-ai)
- [Database](#database)
- [Security](#security)
- [Deployment and CI/CD](#deployment-and-cicd)
- [Testing](#testing)
- [Project Status](#project-status)
- [Contributing](#contributing)
- [License](#license)
- [Acknowledgments](#acknowledgments)
- [Team](#team)

## Overview

Smart Building Emergency (SBE) collects sensor readings from three building floors, stores and streams the data, detects incidents, and presents the current state to occupants and administrators. The platform combines MQTT Edge devices, a Java API and identity service, Angular PWAs, machine-learning inference, and an AI assistant.

### Key Highlights

- Live readings, incidents, and actuator state in two role-specific web applications.
- Three Edge locations use the shared identifiers `building-1` and rooms `101`, `201`, and `301`.
- MQTT over TLS with per-client topic permissions.
- Continuous ML risk scores published as `RISK` readings.
- OAuth 2.0 and OpenID Connect login with PKCE and RS256-signed tokens.
- AI tools for latest readings, active incidents, and stored risk scores.
- JupyterLab notebooks for read-only MongoDB exploration and presentation.
- Automated builds and production deployment with health checks and rollback.

## Features

### Occupant app

- View building and room information, readings, and incidents.
- Receive live updates and browser push notifications.
- Ask the AI assistant for information based on available building data.
- Sign in through the OIDC authorization code flow with PKCE.

### Administrator app

- Monitor building readings, incidents, and actuator states.
- Review and update incidents according to the user's permissions.
- Use the AI assistant and view its data sources.
- Manage browser push notification registration.

### Platform features

- REST API and WebSocket event stream.
- MQTT-based ingestion from Edge devices and the simulator.
- Cloud ML inference and optional Raspberry Pi inference.
- Read-only MCP access to selected MongoDB data.
- MongoDB BI notebooks and Compass support through private access.

## Architecture

The diagram is plain text so it remains visible in GitHub Markdown without a Mermaid renderer.

~~~text
 Raspberry Pi Edges -----\
 Three-Edge simulator ----+---- MQTT TLS 8883 ---- [HiveMQ broker] <----> [Node-RED]
                          |                              |   |
                          |                              |   +----> [sbe-ml]
                          |                              |              |
                          |                              |         RISK readings
                          |                              |              |
                          +------------------------------+<-------------+
                                                         |
                                                         v
 Browsers -- HTTPS 443 --> [WildFly 42 / Undertow: static PWAs, api.war, iam.war]
                                      |                 |
                                      |                 +----> [Ollama]
                                      |                 |
                                      |                 +----> [MCP server] -- read-only --> [MongoDB]
                                      |
                                      +------------------------------------------> [MongoDB]

 JupyterLab -- private SSH/Tailscale access -- read-only MongoDB account -------> [MongoDB]
~~~

### Service responsibilities

| Service | Responsibility |
| --- | --- |
| Front Office PWA | Occupant-facing building and incident experience |
| Back Office PWA | Administrator monitoring and incident workflows |
| `api.war` | REST endpoints, MQTT integration, WebSocket events, push, and AI |
| `iam.war` | Login, OAuth 2.0/OIDC, PKCE, and signing keys |
| HiveMQ | MQTT broker with TLS and File RBAC |
| `sbe-ml` | Cloud inference; publishes room-level `RISK` readings |
| Node-RED | Gateway and demonstration flows; management port is private |
| MCP server | Read-only tools and resources backed by MongoDB |
| JupyterLab | MongoDB tables and charts for the BI presentation |

## Technology Stack

### Backend and identity

| Technology | Use |
| --- | --- |
| Java 21, Maven | Middleware build and runtime |
| Jakarta EE | REST, dependency injection, and application services |
| WildFly 42.0.1.Final | Hosts `api.war`, `iam.war`, and static PWA files through Undertow |
| Eclipse JNoSQL and MongoDB driver | Persistence |
| OAuth 2.0 / OIDC, PKCE S256, RS256 | Browser authentication and signed tokens |
| Eclipse Paho | MQTT client used by the backend |
| WebSocket | Live events at `/api/ws/events` |

### Frontend

| Technology | Use |
| --- | --- |
| Angular 21 and TypeScript | Front Office and Back Office |
| PWA service workers | Installable applications and static asset caching |
| Web Crypto API | PKCE verifier and challenge |
| VAPID Web Push | Browser notifications |

### IoT, data, and AI

| Technology | Use |
| --- | --- |
| HiveMQ and MQTT | Sensor, risk, command, and actuator messages |
| MongoDB 7 | Application readings and domain data |
| Python and scikit-learn | Model training and inference |
| Ollama and LangChain4j | AI assistant and tool calling |
| FastMCP | Read-only MongoDB tools and resources |
| JupyterLab, pandas, PyMongo, matplotlib | BI notebook |

### Infrastructure

| Technology | Use |
| --- | --- |
| AWS EC2, Ubuntu | Production host |
| Docker Compose | MongoDB, HiveMQ, Node-RED, ML, MCP, and Jupyter services |
| GitHub Actions | Tests, artifact build, and production delivery |
| Let's Encrypt | Web TLS certificates |
| Tailscale or SSH forwarding | Private JupyterLab access |

## Production Services

| Service | Address | Purpose |
| --- | --- | --- |
| Front Office | [www.sbe-team.me](https://www.sbe-team.me) | Occupant PWA |
| Back Office | [admin.sbe-team.me](https://admin.sbe-team.me) | Administrator PWA |
| API | [api.sbe-team.me/api](https://api.sbe-team.me/api) | Application REST API |
| IAM | [iam.sbe-team.me/iam](https://iam.sbe-team.me/iam) | OAuth 2.0 and OIDC provider |
| MQTT | `mqtt.sbe-team.me:8883` | TLS-protected broker |

The EC2 instance can be stopped when it is not needed, so endpoint availability depends on the instance state. Check GitHub Actions and the AWS instance before treating a link as a live health check.

## Getting Started

### Prerequisites

- JDK 21 and Maven.
- Node.js 22 and npm.
- Python 3.12 for the simulator, ML, MCP, and audit tools.
- Docker and Docker Compose for local infrastructure.
- Git access to this repository.

### Clone and build

~~~bash
git clone https://github.com/nesrine414/smart-building-emergency.git
cd smart-building-emergency

# Verify Java modules
mvn -B -ntp -f middleware/pom.xml verify

# Build the Front Office PWA
cd frontends/frontoffice
npm ci
npm run build
cd ../..

# Build the Back Office PWA
cd frontends/backoffice
npm ci
npm run build
cd ../..
~~~

### Run the complete local stack

Local IAM keys, MQTT credentials, and database settings need local configuration. Do not copy production secrets into the repository or commit them. Follow the dedicated instructions:

- [`deploy/local/README.md`](deploy/local/README.md) for the local WildFly and PWA chain.
- [`infra/mqtt/README.md`](infra/mqtt/README.md) for MQTT TLS, credentials, and RBAC.
- [`deploy/DOCKER-PROD.md`](deploy/DOCKER-PROD.md) for Docker service behavior and private BI access.

To publish normal sample readings after the simulator is configured:

~~~bash
python iot/simulator/simulator.py --tls --rooms 101,201,301 --scenario normal
~~~

See [`iot/simulator/README.md`](iot/simulator/README.md) for Edge accounts, scenario options, and actuator demonstrations.

## Project Structure

~~~text
SmartBuildingEmergency/
├── middleware/
│   ├── core/                 # Shared entities, repositories, services, and security
│   ├── api/                  # REST API, WebSocket, push, MQTT, and AI
│   └── iam/                  # Authentication and OAuth2/OIDC
├── frontends/
│   ├── frontoffice/          # Occupant Angular PWA
│   ├── backoffice/           # Administrator Angular PWA
│   └── tools/                # Build and production checks
├── iot/
│   ├── simulator/            # Three-floor sensor and actuator simulator
│   ├── mlops/                # Model training and cloud inference
│   ├── edge-pi/              # Raspberry Pi ML inference
│   ├── mcp/                  # Read-only MongoDB MCP server
│   ├── llm/                  # Ollama verification
│   └── esp32-node/           # ESP32 firmware project
├── infra/
│   ├── mqtt/                 # HiveMQ TLS, RBAC, certificates, and checks
│   └── jupyter/              # Jupyter image and BI notebooks
├── nodered/                  # Node-RED project/runtime directory
├── wot/                      # Web of Things descriptions and schemas
├── deploy/                   # Build, deployment, audit, and operations scripts
├── docs/                     # Contribution, handover, and demo documents
└── docker-compose*.yml       # Development, secure, and production Compose files
~~~

## API Documentation

Base API URL: `https://api.sbe-team.me/api`. Protected routes require a Bearer JWT. Available operations depend on the authenticated role and building scope.

### API endpoints

| Method | Endpoint | Description |
| --- | --- | --- |
| `GET` | `/buildings` | List buildings |
| `GET` | `/buildings/{id}/rooms` | List rooms in a building |
| `GET` | `/buildings/{id}/status` | Building status |
| `GET` | `/sensors` | Sensor inventory |
| `GET` | `/readings` | Query readings |
| `GET` | `/readings/latest` | Latest readings |
| `GET` | `/incidents` | List incidents |
| `PUT` | `/incidents/{id}` | Update an incident |
| `GET`, `POST` | `/rooms/{roomId}/actuators` | Read or command actuator state |
| `GET` | `/push/public-key` | Public VAPID key |
| `POST` | `/push/subscriptions` | Register a push subscription |
| `POST` | `/ai/ask` | Ask the AI assistant |
| `POST` | `/ai/explain-incident` | Request an incident explanation |
| `WS` | `/ws/events` | Live event stream |

### IAM endpoints

Base IAM URL: `https://iam.sbe-team.me/iam/api/oauth2`.

| Method | Endpoint | Description |
| --- | --- | --- |
| `GET` | `/.well-known/openid-configuration` | OIDC discovery document |
| `GET` | `/jwks` | Public RSA signing keys |
| `GET`, `POST` | `/authorize` | Authorization and login |
| `POST` | `/token` | Authorization-code or refresh-token exchange |
| `POST` | `/revoke` | Token revocation |

## Authentication and Authorization

The browser applications use the OAuth 2.0 Authorization Code flow with PKCE S256:

1. A PWA creates a `code_verifier` and SHA-256 `code_challenge`.
2. The browser opens the IAM `/authorize` endpoint.
3. After login, IAM redirects to the PWA callback with an authorization code.
4. The PWA exchanges the code and verifier at `/token`.
5. The API validates the RS256 token and applies role and building-scope checks.

The project uses `ADMIN` and `OCCUPANT` roles. The exact operation permissions are enforced by the API and IAM code. Private signing keys and server credentials are stored outside Git.

## IoT Integration

### Building and room identifiers

The canonical IDs are shared by the simulator, Edge clients, MQTT, backend, MongoDB, and frontends.

| Building | Room | Edge account | Floor |
| --- | --- | --- | --- |
| `building-1` | `101` | `pi-etage-1` | 1 |
| `building-1` | `201` | `pi-etage-2` | 2 |
| `building-1` | `301` | `pi-etage-3` | 3 |

### MQTT topic and payload

Topic format:

~~~text
smartbuilding/{buildingId}/{roomId}/{type}
smartbuilding/building-1/101/GAS
~~~

Example reading:

~~~json
{
  "edgeId": "pi-etage-1",
  "sensorId": "gas-101",
  "type": "GAS",
  "value": 412.5,
  "unit": "ppm",
  "timestamp": 1762354800000
}
~~~

Supported reading types include `GAS`, `SMOKE`, `TEMPERATURE`, `HUMIDITY`, `MOTION`, and `RISK`. HiveMQ File RBAC separates the backend, device, ML, and floor Edge accounts. Production MQTT uses TLS on port `8883`.

### Simulator and actuators

The simulator can publish normal readings or demonstration scenarios for each floor. It can model actuator commands and acknowledgements for sirens, ventilation, gas valves, and emergency exits. The detailed actuator behavior and runbooks are in [`iot/simulator/README.md`](iot/simulator/README.md) and [`docs/demo/DEMO-MULTI-EDGE.md`](docs/demo/DEMO-MULTI-EDGE.md).

## Machine Learning and AI

### ML risk score

The Python MLOps pipeline trains and versions a Random Forest model. The cloud inference service consumes sensor messages and publishes a continuous `RISK` score to MQTT. Raspberry Pi inference is documented under [`iot/edge-pi/`](iot/edge-pi/README.md).

The score is decision-support data. A numeric score alone does not establish that a room is safe or unsafe. The UI and assistant must not invent a classification threshold.

### AI assistant and MCP

The Java API uses LangChain4j and an Ollama model. The MCP server is configured at `http://127.0.0.1:8765/mcp` and exposes read-only tools backed by a dedicated MongoDB account:

- `get_latest_readings`
- `get_active_incidents`
- `get_ml_risk_score`

It also exposes read-only resources for latest readings, active incidents, and risk scores. MCP access uses a bearer token. MongoDB credentials and the MCP token must stay in server environment files and out of Git. See [`iot/mcp/README.md`](iot/mcp/README.md).

### MongoDB BI notebooks

JupyterLab includes pandas, PyMongo, and plotting libraries. The notebooks under `infra/jupyter/notebooks/` are:

- `00-controle-connexion.ipynb` - read-only MongoDB connectivity and collection check.
- `01-presentation-mongodb.ipynb` - tables and charts for readings, risk scores, incidents, and the smoke-detection dataset.

The dataset snapshot contains 62,630 documents in `smoke_detection_dataset`; production data may change. Access JupyterLab through SSH forwarding or Tailscale. Do not expose MongoDB port `27017` to the Internet.

## Database

MongoDB database: `smartbuilding`.

| Collection | Purpose |
| --- | --- |
| `Building` | Building reference data |
| `Room` | Room and floor reference data |
| `Sensor` | Sensor inventory |
| `readings` | Sensor readings and ML risk scores |
| `incidents` | Detected and managed incidents |
| `User` | Application user records |
| `AiInteraction` | AI interaction and feedback records |
| `PushSubscription` | Browser push subscriptions |
| `smoke_detection_dataset` | ML training dataset snapshot |

The exact fields are defined by the Java entities, services, and Python MCP queries. The BI notebook is a presentation and exploration tool; use the application API for normal application operations.

## Security

- TLS is used for public web traffic and MQTT.
- OAuth 2.0/OIDC PKCE and RS256 protect browser authentication and API access.
- Building scope and roles are checked for protected operations.
- HiveMQ File RBAC restricts each MQTT account by topic.
- MongoDB, Node-RED, Ollama, MCP, and JupyterLab use loopback-only host bindings in production.
- JupyterLab is accessed through a private SSH tunnel or Tailscale, not a public port.
- The intended public inbound ports are `80`, `443`, and `8883`. MongoDB `27017`, Node-RED `1880`, Ollama `11434`, MCP `8765`, JupyterLab `8888`, and WildFly management ports must remain closed to the public Internet.
- `.env` files, database passwords, MCP tokens, private keys, keystores, and generated certificates are not committed.

## Deployment and CI/CD

The GitHub Actions workflow named **Livraison** builds `api.war`, `iam.war`, and both Angular PWAs. On `main`, it deploys through the self-hosted `sbe-server` runner when the repository variable `SBE_DEPLOY_ENABLED` is `true`. The deployment script checks the new release and automatically restores the previous release if deployment checks fail.

The separate **Tests** workflow runs Maven verification and Python tests. Python test files are maintained on the `tests` branch and overlaid onto `main` by that workflow. The Tests workflow does not itself gate Livraison.

Deployment and operations guides:

- [`deploy/CI-CD.md`](deploy/CI-CD.md) - workflow, server runner, release, and rollback.
- [`deploy/DOCKER-PROD.md`](deploy/DOCKER-PROD.md) - production containers, private profiles, Jupyter, Ollama, and MCP.
- [`deploy/README.md`](deploy/README.md) - server and infrastructure procedures.
- [`docs/demo/DEMO-ROLLBACK.md`](docs/demo/DEMO-ROLLBACK.md) - rollback demonstration.

## Testing

### Java middleware

From the repository root:

~~~bash
mvn -B -ntp -f middleware/pom.xml verify
~~~

### Frontend checks

Run in either `frontends/frontoffice/` or `frontends/backoffice/`:

~~~bash
npm ci
npm run build
npm run test:realtime
~~~

The production build contract can be checked with `frontends/tools/verify-build.mjs`. Production health checks are available in `frontends/tools/check-production.mjs`.

### Python tests

The Python test directories are on the `tests` branch and are run by GitHub Actions. See `.github/workflows/tests.yml` for the exact overlay and pytest commands.

### Read-only production checks

PowerShell examples:

~~~powershell
curl.exe -sS https://iam.sbe-team.me/iam/api/oauth2/.well-known/openid-configuration
curl.exe -sS https://iam.sbe-team.me/iam/api/oauth2/jwks
curl.exe -i https://api.sbe-team.me/api/buildings
curl.exe -i https://api.sbe-team.me/api/push/public-key
python deploy/check_ports.py sbe-team.me --expect-closed 1883 8000 8080 9990 27017 11434 8765 8888
python deploy/audit_securite.py
~~~

Expected results for the two API requests: `/api/buildings` returns `401` without a token, and `/api/push/public-key` returns `200`. Port and TLS audits inspect the deployment; they do not deploy code.

## Project Status

The repository contains the application, infrastructure, AI/MCP, BI notebook, and deployment work for the current course project. The configured production URLs and server state can change when the AWS instance is stopped or updated. For the latest deployment result, check the GitHub Actions workflow named **Livraison** and the AWS instance state.

The ML risk score and AI assistant are decision-support features. They are not a substitute for official building procedures, alarms, or emergency responders.

## Contributing

Read [`docs/CONTRIBUTING.md`](docs/CONTRIBUTING.md) before making changes. Keep credentials out of Git, work in a focused branch, run the relevant checks, and use a pull request for changes to `main`.

## License

This repository does not currently contain a `LICENSE` file. Refer to the course and team agreements before reusing or redistributing project code.

## Acknowledgments

- SUP'COM and the Cloud of Things course.
- The maintainers of the open-source frameworks and tools used by this project.
- The project team members listed below.

## Team

| Member | Main areas |
| --- | --- |
| Ines Besbes | IoT Edge, Raspberry Pi, Node-RED, MQTT security, MLOps and CI/CD |
| Nesrine Hamrouni | Java middleware, IAM/OIDC, AI assistant, Ollama, MCP, AWS infrastructure and MongoDB BI |
| Rihem Ben Souissi | Front Office and Back Office PWAs, UX, OIDC client integration, and web push |

## 📈 Project Status

- ✅ **Core Features**: Complete
- ✅ **Production Deployment**: Live
- ✅ **SSL/TLS**: A+ Rating

