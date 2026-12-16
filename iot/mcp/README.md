# Smart Building MCP Server

Read-only MCP tools and resources over Streamable HTTP, backed by the production `smartbuilding`
MongoDB database. The server uses the `bi_reader` URI produced by
`deploy/server/create-bi-user.sh`; it must never receive the MongoDB root URI.

## Exposed data

Tools: `get_latest_readings`, `get_active_incidents`, `get_ml_risk_score`.

Resources: `smartbuilding://readings/latest/{building_id}/{room_id}`,
`smartbuilding://incidents/active/{building_id}`, and
`smartbuilding://risk/latest/{building_id}/{room_id}`.

Every query is bounded, uses an explicit projection, and only accepts canonical `building-N` IDs
from `MCP_ALLOWED_BUILDINGS` (default `building-1`). Room IDs are numeric (`101`, `201`, `301`);
the old `room-101` spelling is normalized before querying. Risk output contains the stored score,
unit, sensor and timestamp; it does not assign a level or explain the score without evidence.

The endpoint is `/mcp`. HTTP requests require `Authorization: Bearer <MCP_AUTH_TOKEN>`; `/health`
is an unauthenticated readiness probe. Production Compose binds port 8765 to host loopback only.
Use a random token of at least 32 characters and do not commit it or paste it into chat.

## Local container smoke test

Create a local `.env` value for `MCP_AUTH_TOKEN` and set `MONGO_BI_URI` to a MongoDB read-only
account. Then run from the repository root:

```bash
COMPOSE_PROFILES=mcp bash deploy/compose.sh up -d --build mcp-server
curl -fsS http://127.0.0.1:8765/health
curl -i http://127.0.0.1:8765/mcp
```

The unauthenticated MCP request should be rejected with HTTP 401. An MCP client must send the
bearer token to `http://127.0.0.1:8765/mcp`.
