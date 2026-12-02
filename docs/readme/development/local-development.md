# Local development

How to build, run and verify OpenJCockpit from source. For contribution guidelines see
[CONTRIBUTING.md](../../../CONTRIBUTING.md).

## Requirements

- JDK 25
- Maven 3.9+
- Node.js 22 and npm, only for the dashboard, which lives in the separate [OpenJCockpit-frontend](https://github.com/OpenJCockpit/OpenJCockpit-frontend) repository
- Docker with Docker Compose, for running the full stack
- A local Ollama installation with `qwen3.6:27b`, see [LLM providers](../integrations/llm-providers.md)

## Repository layout

```text
services/
  ai-control-service/      Spring Boot: dashboard API, projects, credentials, spec queue, git-workspace jobs
  embabel-agent-service/   Spring Boot: workflows, agent catalogue, tenant bindings, policy, approval gates (management plane)
  embabel-agent-runtime/   Spring Boot + Embabel: agent execution, LLMs, agent tools, inbound A2A (execution plane)
  git-mcp-server/          Spring AI MCP server: Git and GitHub tools
  service-common/          Shared Java code
agents/                    Local agent catalogue (Markdown agent definitions)
infrastructure/            Keycloak realm + theme, LiteLLM, OPA policies, Postgres init, seeds, stubs
shared/contracts/          OpenAPI contract (openapi.yaml)
scripts/                   Stack start/stop/reset helpers, A2A roundtrip
docs-site/                 Static documentation site (GitHub Pages)
docs/readme/               This documentation
```

## Developer profile: start, reset, stop

The local stack is the **developer profile**: Spring profile `local`, seeded local users and public
placeholder secrets, demo projects and the spec-repository stub. It needs no production credentials
(only an `OPENAI_API_KEY` and a host Ollama, see the [Quickstart](../getting-started/quickstart.md)).

```bash
cp .env.example .env              # once; set OPENAI_API_KEY
./scripts/stack-start.sh          # build + start everything (idempotent); same as: docker compose up -d --build
./scripts/stack-stop.sh           # stop; all state is kept
docker compose down               # remove containers; named volumes are kept
docker compose down -v            # DESTRUCTIVE: also deletes every volume (fresh start next time)
```

### Upgrade the local database from PostgreSQL 18 to 19

The local Compose stack is pinned to PostgreSQL 19 and stores its data in the
`openjcockpit-postgres19-data` named volume. PostgreSQL major versions cannot use each other's data
directories. The upgrade script does not require the Compose stack to start: it locates the existing
PostgreSQL container's data volume, stops the database and any running app services, and temporarily
mounts that volume in a PostgreSQL 18 container to take the logical backup. PostgreSQL 18+ stores its
cluster below `/var/lib/postgresql/<major>/docker`; the script selects the volume mounted at
`/var/lib/postgresql` rather than a nested `/var/lib/postgresql/data` mount. It also checks for the
PostgreSQL 18 `PG_VERSION` marker before starting the temporary server, so it will refuse to initialize
an empty volume or migrate the wrong cluster. Run it from the repository root with Docker Desktop
running:

```bash
bash scripts/upgrade-local-postgres-18-to-19.sh
```

The script asks for confirmation, writes a permission-restricted full-cluster SQL backup under
`~/.openjcockpit/postgres-upgrades/`, restores into a fresh PostgreSQL 19 volume, and checks database
owners, roles, table names and row counts before switching Compose to the new volume. The original
PostgreSQL 18 volume is retained; the script never removes it or overwrites an existing target volume.
The SQL backup contains local database data and role password hashes: keep it private and do not commit
it. If an upgrade fails after creating the target volume, the original PostgreSQL 18 cluster remains
available; the script refuses to reuse that partial target volume.
If the application services were not running before the migration, start the full stack after it
finishes with:

```bash
docker compose up -d
```

If Compose no longer has a PostgreSQL container to inspect, pass the existing Docker volume explicitly:

```bash
bash scripts/upgrade-local-postgres-18-to-19.sh --source-volume <existing-postgres-volume>
```

List candidate volumes with `docker volume ls`. To see all mounts for the Compose container, run:

```bash
docker inspect openjcockpit-postgres --format='{{range .Mounts}}{{println .Name "->" .Destination}}{{end}}'
```

For PostgreSQL 18+, use the volume mounted at `/var/lib/postgresql`. If `--source-volume` points at a
nested `/var/lib/postgresql/data` mount, the script reports that it is using the parent data volume
instead.

The script prints the retained PostgreSQL 18 volume name and a rollback command. To return to that
cluster, use that volume name in place of `<retained-volume>`:

```bash
export POSTGRES_IMAGE='postgres:18-alpine@sha256:0115267ab5a509022df9319c77be365cef335adb71556c75f60f5360ee247e71'
export POSTGRES_DATA_VOLUME='<retained-volume>'
export POSTGRES_DATA_VOLUME_EXTERNAL=true
docker compose up -d --no-deps postgres
docker compose up -d postgres-init
docker compose up -d
unset POSTGRES_IMAGE POSTGRES_DATA_VOLUME POSTGRES_DATA_VOLUME_EXTERNAL
```

Run the disposable cross-major migration check with:

```bash
bash scripts/postgres-upgrade-drill.sh
```

The drill creates a temporary Compose project with disposable PostgreSQL 18 and 19 volumes,
checks restored databases and data, then removes only those temporary resources. It does not use or
modify the normal local PostgreSQL volume, so it can be run while the development stack is stopped.

Opt-in: `AGENTIC_CONTAINER_ENABLED=true docker compose --profile docker-jobs up -d` gives
`ai-control-service` access to the host Docker daemon for job containers (root-equivalent; see
[Security considerations](../governance/security-considerations.md)).

Production uses different files entirely (`deploy/`, Spring profile `prod`); see the
[Production runbook](../operations/production-runbook.md).

## Running parts of the stack

### Frontend (separate repository)

The dashboard and its federated remotes live in [OpenJCockpit-frontend](https://github.com/OpenJCockpit/OpenJCockpit-frontend), checked out next to this
repository (`../OpenJCockpit-frontend`). The two stacks are independent Compose projects that find each
other through ports published on the host: this stack publishes Keycloak on `8080` and `ai-control-service` on
`9080`; the frontend publishes the dashboard on `4000` and the remotes on `4403`-`4406`.

```bash
# this repository
docker compose up -d --build          # backend stack (or only: docker compose up -d postgres keycloak ai-control-service)

# OpenJCockpit-frontend
docker compose up -d --build          # production-like dashboard + remotes in containers, proxying /api to :9080
# or, for development with hot reload (Vite proxies /api to http://localhost:9080):
npm install && npm run start:hub
```

The containerised dashboard and the Vite dev server both bind port `4000` (a registered Keycloak redirect
URI), so run only one of them. The dashboard calls the backend APIs, so start `ai-control-service` (and what it
depends on) for anything beyond the login and landing hub. `./scripts/stack-start.sh --infra-only` starts only
`postgres` and `keycloak` and prints the extra command to run `ai-control-service` locally.

The dashboard is one shell app (`apps/dashboard`) composing feature libraries under `libs/` (`api`, `project`,
`skills-hub`, `spec-queue`, `spec-files`, `workflow`, plus `auth`, `ui`, `landing-hub`). Boundaries between
them are enforced by `@nx/enforce-module-boundaries`. Each library has its own README, for example [`frontend/libs/workflow/README.md`](https://github.com/OpenJCockpit/OpenJCockpit-frontend/blob/main/libs/workflow/README.md)
and [`frontend/libs/ui/README.md`](https://github.com/OpenJCockpit/OpenJCockpit-frontend/blob/main/libs/ui/README.md) (the self-authored animated/framed
UI); see also [`frontend/apps/dashboard/README.md`](https://github.com/OpenJCockpit/OpenJCockpit-frontend/blob/main/apps/dashboard/README.md).

### Running a Java service on the host

A host-run `embabel-agent-runtime` (for example `mvn -pl embabel-agent-runtime -am spring-boot:run` in the
[OpenJCockpit-Agent-Runtime](https://github.com/OpenJCockpit/OpenJCockpit-Agent-Runtime) checkout) uses `http://localhost:11434` for
Ollama by default, and stores workflow definitions in `${java.io.tmpdir}/embabel-workflow-definitions`
rather than the Compose volume. See
[LLM providers](../integrations/llm-providers.md#local-ollama-qwen-model-prerequisite-before-you-start-the-stack) and
[Runbooks](../operations/runbooks.md#local-non-docker-runs-use-a-different-storage-path).

## Verification

Backend verification (multi-module Maven, from the repo root):

```bash
mvn test
mvn verify

# or just this module:
mvn -pl services/embabel-agent-service -am test
mvn -pl services/embabel-agent-service -am verify
```

`mvn verify` includes the JaCoCo line-coverage gate enforced in CI. The contract tests in
`services/embabel-agent-service` (`ops` package) that compare this repository's Compose and LiteLLM wiring with
the agent runtime read the [OpenJCockpit-Agent-Runtime](https://github.com/OpenJCockpit/OpenJCockpit-Agent-Runtime) checkout next to this one (or
`AGENT_RUNTIME_DIR`); without it they are skipped locally, and backend CI always checks it out. The runtime itself is
verified in its own repository.

Frontend verification runs in the [OpenJCockpit-frontend](https://github.com/OpenJCockpit/OpenJCockpit-frontend) repository (see its README).

`shared/contracts/openapi.yaml` is owned by this repository, but the frontend generates its TypeScript types
from it. After changing the contract, run `npx nx run api:generate` in the frontend checkout (it reads
`../OpenJCockpit/shared/contracts/openapi.yaml`) and commit the result there. The frontend's CI fails when its
generated types are stale against this repository's `main`.

Compose configuration check (what the infra CI leg runs):

```bash
docker compose --env-file .env.example config
```

End-to-end tests: see [Testing](testing.md).

## Related

- [Testing](testing.md)
- [Continuous integration](continuous-integration.md)
- [Spec-driven development](../workflows/spec-driven-development.md)

## Running the agent service and the agent runtime

`docker compose up` starts both as separate containers (the runtime is the released image
`ghcr.io/openjcockpit/embabel-agent-runtime:v0.1.8` of the [OpenJCockpit-Agent-Runtime](https://github.com/OpenJCockpit/OpenJCockpit-Agent-Runtime) repository): `embabel-agent-service` on host port 8091 and
`embabel-agent-runtime` on host port 8092. They start independently (neither waits for the other); until
the runtime is reachable, local agents and definition drafts fail with "agent runtime unavailable".

The runtime serves the agent definitions and skills baked into its image. To edit them without a new runtime
release, clone the runtime repository next to this one (or set `AGENT_RUNTIME_DIR`) and add the opt-in overlay,
which mounts its `embabel-agent-runtime/agent-definitions` read-only; edits apply on the next lookup:

```bash
git clone https://github.com/OpenJCockpit/OpenJCockpit-Agent-Runtime.git ../OpenJCockpit-Agent-Runtime
docker compose -f docker-compose.yml -f docker-compose.agent-definitions.yml up -d
```

To run one of them on the host against the rest of the stack, point it at the other by URL:

```bash
# runtime on the host (from the OpenJCockpit-Agent-Runtime checkout), agent service in Compose
cd ../OpenJCockpit-Agent-Runtime
EMBABEL_AGENT_SERVICE_BASE_URL=http://localhost:8091 \
AGENT_RUNTIME_CLIENT_SECRET=openjcockpit-agent-runtime-local-secret \
KEYCLOAK_URL=http://localhost:8080 \
AGENT_DEFINITIONS_LOCAL_ROOT=embabel-agent-runtime/agent-definitions \
mvn -pl embabel-agent-runtime -am spring-boot:run
```

and set `EMBABEL_AGENT_RUNTIME_BASE_URL=http://host.docker.internal:8082` for the agent service container.
