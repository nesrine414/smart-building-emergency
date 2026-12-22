# Smart Building Emergency

Smart Building Emergency (SBE) is a cloud-connected IoT platform for monitoring building conditions, detecting incidents, and helping occupants and administrators respond. It combines three-floor sensor telemetry, Edge processing, machine-learning risk scores, an AI assistant, and two Angular Progressive Web Apps.

The project was built for the Cloud of Things module at SUP'COM (2026–2027).

<div align="center">

![Java 21](https://img.shields.io/badge/Java-21-orange)
![WildFly 42](https://img.shields.io/badge/WildFly-42.0.1.Final-red)
![Angular](https://img.shields.io/badge/Angular-21-dd0031)
![MQTT](https://img.shields.io/badge/MQTT-HiveMQ%20TLS-008080)
![Database](https://img.shields.io/badge/Database-MongoDB-green)
![AI](https://img.shields.io/badge/AI-Ollama%20%2B%20MCP-purple)

[Occupant app](https://www.sbe-team.me) · [Administrator app](https://admin.sbe-team.me) · [API](https://api.sbe-team.me/api) · [OIDC discovery](https://iam.sbe-team.me/iam/api/oauth2/.well-known/openid-configuration)

</div>

## What the platform does

- Receives sensor measurements from three Edge locations and stores them in MongoDB.
- Streams readings, incidents, and actuator state to the web applications.
- Calculates an ML risk score and displays it as a score for awareness. The score is not, by itself, an official hazard classification.
- Offers role-specific occupant and administrator interfaces, including incident handling and push notifications.
- Provides an AI assistant that can read current measurements, active incidents, and stored ML scores through read-only tools.
- Includes a JupyterLab notebook for presenting MongoDB data and model-training data.
- Builds and deploys the applications through GitHub Actions, with health checks and automatic rollback on deployment failure.

## Production services

| Service | Address | Purpose |
| --- | --- | --- |
| Occupant PWA | [www.sbe-team.me](https://www.sbe-team.me) | Building status, readings, incidents, and occupant assistance |
| Administrator PWA | [admin.sbe-team.me](https://admin.sbe-team.me) | Monitoring, incident management, actuator state, and AI assistant |
| REST API | [api.sbe-team.me/api](https://api.sbe-team.me/api) | Building, reading, incident, push, and AI endpoints |
| IAM / OIDC | [iam.sbe-team.me/iam](https://iam.sbe-team.me/iam) | Login, OAuth 2.0, OIDC discovery, and signing keys |
| MQTT broker | mqtt.sbe-team.me:8883 | TLS-protected sensor and actuator messages |

## Architecture

~~~mermaid
flowchart LR
    subgraph Edge["Building Edge"]
        PI["Raspberry Pi / Node-RED"]
        SIM["Three-Edge simulator"]
        EML["Optional Raspberry Pi ML inference"]
    end

    BROKER["HiveMQ<br/>MQTT over TLS 8883"]
    API["WildFly 42<br/>api.war + iam.war"]
    DB[("MongoDB")]
    ML["sbe-ml<br/>cloud inference"]
    OLLAMA["Ollama<br/>local model on AWS"]
    MCP["MCP server<br/>read-only MongoDB tools"]
    FO["Front Office PWA"]
    BO["Back Office PWA"]
    JUPYTER["JupyterLab<br/>private tunnel"]

    PI --> BROKER
    SIM --> BROKER
    BROKER --> API
    BROKER --> ML
    ML --> BROKER
    EML --> BROKER
    API <--> DB
    API --> OLLAMA
    API --> MCP
    MCP --> DB
    FO <--> API
    BO <--> API
    JUPYTER --> DB
~~~

In production, WildFly and Undertow serve the API, IAM service, and static PWAs. MongoDB, JupyterLab, Ollama, Node-RED, and the MCP server run on the AWS host or in Docker and are not exposed as public services. JupyterLab is reached through a private SSH tunnel or a configured Tailscale Serve endpoint.

## Building and message conventions

The identifiers are consistent across the simulator, Edge messages, backend, database, and user interfaces:

| Building | Room | Edge account | Floor |
| --- | --- | --- | --- |
| building-1 | 101 | pi-etage-1 | 1 |
| building-1 | 201 | pi-etage-2 | 2 |
| building-1 | 301 | pi-etage-3 | 3 |

MQTT topic format:

~~~text
smartbuilding/{buildingId}/{roomId}/{type}
smartbuilding/building-1/101/GAS
~~~

Common reading types are GAS, SMOKE, TEMPERATURE, HUMIDITY, MOTION, and RISK. Sensor messages carry an edge ID, sensor ID, value, unit, and millisecond timestamp. The ML service publishes RISK readings with a value between 0 and 1. The applications show this value as a gauge; they do not infer a safety level from an undocumented threshold.

## Main capabilities

### Web applications

- **Front Office** for occupants: current building information, readings, incident details, notifications, and AI assistance.
- **Back Office** for administrators: building and room monitoring, incident workflows, actuator state, push notifications, and AI assistance.
- Both apps are Angular 21 installable PWAs. Their current user-facing interface is in English.
- OAuth 2.0 Authorization Code with PKCE is used for browser login.

### API and IAM

- Java 21, Jakarta EE, and WildFly 42.0.1.Final.
- REST APIs for buildings, rooms, sensors, readings, incidents, actuators, push notifications, and AI.
- WebSocket event delivery at /api/ws/events.
- OAuth 2.0 / OpenID Connect with PKCE S256 and RS256-signed JWTs.
- Role checks and building scoping protect authorized data and incident operations.

### IoT, Edge, and actuators

- HiveMQ uses TLS on port 8883 and File RBAC to isolate backend, device, ML, and per-floor Edge accounts.
- The simulator can act as the three floor Edges, publish normal or emergency scenarios, and show actuator behavior.
- Raspberry Pi clients can publish their floor's readings using the same building and room IDs.
- The system supports actuator commands and confirmations for devices such as sirens, ventilation, gas valves, and emergency exits. A local Edge failsafe can respond when backend commands are unavailable.
- Node-RED is available for gateway and demonstration flows.

### Machine learning

- The Python MLOps pipeline trains and versions a Random Forest model for continuous risk scores.
- The cloud inference service subscribes to sensor readings and publishes RISK messages over MQTT.
- An optional Raspberry Pi inference deployment is documented under iot/edge-pi.
- A risk score is decision-support information. The assistant and UI must not turn a score into a safety classification without an approved threshold.

### AI assistant and MCP

- The Java API uses LangChain4j and an Ollama model. On the AWS instance, Ollama is installed as a native service; a Docker profile is also available for other setups. The deployment has used llama3.2:3b, and model and timeout settings are configurable.
- When configured with MCP_SERVER_URL and MCP_AUTH_TOKEN, api.war connects to the MCP server at http://127.0.0.1:8765/mcp. If MCP is not configured or unavailable, the Java agent can use its local tools.
- The Python MCP server reads MongoDB through a dedicated read-only account. It exposes:
  - Tools: get_latest_readings, get_active_incidents, get_ml_risk_score.
  - Resources for latest readings, active incidents, and latest risk scores.
- MCP requires a bearer token. MongoDB credentials and the MCP token belong in server environment files, never in Git.

### MongoDB BI presentation

JupyterLab is packaged with pandas, PyMongo, and plotting libraries. The notebooks in infra/jupyter/notebooks include:

- 00-controle-connexion.ipynb — checks the read-only MongoDB connection and data collections.
- 01-presentation-mongodb.ipynb — presents recent readings and RISK values, incidents, and the smoke-detection training dataset in tables and charts.

The notebook collection snapshot includes smoke_detection_dataset (62,630 documents). Database contents can change after new measurements or data updates. MongoDB Compass can also be used through a private tunnel; MongoDB port 27017 must remain closed to the public Internet.

## Technology stack

| Area | Technologies |
| --- | --- |
| Applications | Angular 21, TypeScript, PWA service workers |
| Middleware | Java 21, Jakarta EE, WildFly 42.0.1.Final, Maven |
| Identity | OAuth 2.0, OpenID Connect, PKCE S256, RS256 |
| Messaging | HiveMQ, MQTT, TLS, File RBAC |
| Database | MongoDB 7 |
| ML | Python, pandas, scikit-learn, MQTT inference |
| AI | Ollama, LangChain4j, FastMCP |
| BI | JupyterLab, pandas, PyMongo, matplotlib |
| Deployment | AWS EC2, Docker Compose, GitHub Actions, self-hosted runner |

## Repository layout

~~~text
SmartBuildingEmergency/
├── middleware/
│   ├── core/                  # Shared domain, persistence, and security code
│   ├── api/                   # REST API, WebSocket, push, and AI
│   └── iam/                   # OAuth2/OIDC and authentication
├── frontends/
│   ├── frontoffice/           # Occupant PWA
│   ├── backoffice/            # Administrator PWA
│   └── tools/                 # Build and production checks
├── iot/
│   ├── simulator/             # Three-floor Edge and actuator simulator
│   ├── mlops/                 # Training and cloud ML inference
│   ├── edge-pi/               # Raspberry Pi ML inference
│   ├── mcp/                   # Read-only MongoDB MCP server
│   ├── llm/                   # Ollama checks
│   └── esp32-node/            # ESP32 device project
├── infra/
│   ├── mqtt/                  # Broker TLS, RBAC, and security tools
│   └── jupyter/               # BI image and MongoDB notebooks
├── nodered/                   # Node-RED gateway flows and runtime directory
├── wot/                       # Web of Things descriptions and schemas
├── deploy/                    # CI/CD, audits, deployment, and operations
├── docs/                      # Architecture, handover, and demo material
└── docker-compose*.yml        # Development, secure broker, and production config
~~~

## API overview

All protected API routes require a valid Bearer JWT. The actual response and role permissions are defined by the API implementation.

| Method | Route | Purpose |
| --- | --- | --- |
| GET | /api/buildings | List or inspect buildings |
| GET | /api/buildings/{id}/rooms | Rooms in a building |
| GET | /api/buildings/{id}/status | Building status |
| GET | /api/sensors | Sensor inventory |
| GET | /api/readings | Readings |
| GET | /api/readings/latest | Latest readings |
| GET | /api/incidents | Incident list |
| PUT | /api/incidents/{id} | Update an incident |
| GET / POST | /api/rooms/{roomId}/actuators | Read or command actuator state |
| GET | /api/push/public-key | Public VAPID key |
| POST | /api/push/subscriptions | Register a push subscription |
| POST | /api/ai/ask | Ask the AI assistant |
| POST | /api/ai/explain-incident | Request an incident explanation |
| WS | /api/ws/events | Live event stream |

OIDC endpoints are served under /iam/api/oauth2: /.well-known/openid-configuration, /jwks, /authorize, /token, and /revoke. The browser applications use the OIDC flow with PKCE.

## Security and network exposure

- MQTT clients use TLS on port 8883 and are restricted by topic-level RBAC.
- API and IAM access uses signed JWTs; private signing keys remain on the server.
- MongoDB uses authentication and is bound to host loopback in production.
- JupyterLab, Ollama, Node-RED, and MCP are bound to host loopback. Use a private tunnel for administration and BI access.
- Production ingress is intended for HTTP/HTTPS (80/443) and MQTT TLS (8883). MongoDB 27017, Ollama 11434, MCP 8765, JupyterLab 8888, Node-RED 1880, and WildFly management ports must not be publicly reachable.
- Keep .env files, passwords, access tokens, private keys, certificates, and generated database credentials out of Git.

## Build and development

### Prerequisites

- JDK 21 and Maven.
- Node.js 22 and npm.
- Python 3.12 for IoT, ML, and MCP components.
- Docker and Docker Compose for the local infrastructure.

### Verify the Java middleware

From the repository root:

~~~bash
mvn -B -ntp -f middleware/pom.xml verify
~~~

### Build or test a PWA

Run the commands in each app directory:

~~~bash
cd frontends/frontoffice
npm ci
npm run build
npm run test
~~~

Repeat in frontends/backoffice. Production build checks are available through frontends/tools/verify-build.mjs.

### Simulator

Install the simulator requirements, configure local MQTT credentials, and run a scenario:

~~~bash
cd iot/simulator
python -m pip install -r requirements.txt
python simulator.py --tls --scenario normal
~~~

Use --edges to simulate the three individual floor accounts. Use --scenario fire or --scenario gas-leak to run a demo scenario. See iot/simulator/README.md for account setup, options, and actuator behavior.

### Python test suites

The repository has two separate GitHub Actions workflows:

- **Tests** runs Maven verification and Python tests. Python test files are maintained on the separate tests branch and overlaid onto main by that workflow.
- **Livraison** builds the WARs and PWAs from main and deploys when SBE_DEPLOY_ENABLED is true. It is a separate workflow; the Python Tests workflow does not itself gate Livraison.

See .github/workflows/tests.yml before trying to reproduce the full Python suite locally.

## Deployment and operations

The GitHub Actions workflow named Livraison builds both WARs and both PWAs. On main, it can deploy the artifact on the self-hosted sbe-server runner when the repository variable SBE_DEPLOY_ENABLED is true. The deployment script checks service health and restores the previous release if a deployment check fails.

The deployment workflow and server procedures are documented in:

- deploy/CI-CD.md — build, runner, deploy, rollback, and troubleshooting.
- deploy/DOCKER-PROD.md — Docker services, profiles, Jupyter access, Ollama, and MCP.
- deploy/README.md — server setup and operations.
- docs/demo/ — multi-Edge and rollback demonstrations.

Useful checks:

~~~bash
python deploy/check_ports.py sbe-team.me --expect-closed 1883 8000 8080 9990 27017 11434 8765 8888
python deploy/audit_securite.py
bash deploy/server/check-reboot.sh
~~~

These checks inspect the current deployment; they do not deploy code. Confirm the target and environment before running server-side maintenance commands.

### Read-only production smoke checks

From PowerShell, these requests check OIDC discovery, JWKS, protected API behavior, and the public push key:

~~~powershell
curl.exe -sS https://iam.sbe-team.me/iam/api/oauth2/.well-known/openid-configuration
curl.exe -sS https://iam.sbe-team.me/iam/api/oauth2/jwks
curl.exe -i https://api.sbe-team.me/api/buildings
curl.exe -i https://api.sbe-team.me/api/push/public-key
~~~

Expected results: discovery and JWKS return JSON, the unauthenticated buildings request returns 401, and the public VAPID key returns 200. These commands do not modify production data.

## Project documentation

- docs/CONTRIBUTING.md — contribution workflow and project conventions.
- docs/PASSATION_NESRINE_RIHEM_2026-12-19.md — handover notes.
- docs/demo/DEMO-MULTI-EDGE.md — multi-floor sensor and actuator demo.
- docs/demo/DEMO-ROLLBACK.md — release rollback demo.
- infra/mqtt/README.md — MQTT credentials, TLS, and RBAC.
- iot/mlops/README.md — training data, validation, model versions, and inference.
- iot/edge-pi/README.md — Raspberry Pi ML inference.
- iot/mcp/README.md — MCP tools, resources, and server configuration.
- iot/simulator/README.md — simulator options and scenarios.
- deploy/reports/ — saved security audit output, when present.

## Team

| Member | Main contribution |
| --- | --- |
| Inès Besbes | IoT Edge, Raspberry Pi, Node-RED, MQTT security, MLOps, AWS infrastructure, and CI/CD |
| Nesrine Hamrouni | Java middleware, IAM/OIDC, AI assistant, Ollama, MCP, and MongoDB BI |
| Rihem Ben Souissi | Front Office and Back Office PWAs, UX, OIDC client integration, and web push |

