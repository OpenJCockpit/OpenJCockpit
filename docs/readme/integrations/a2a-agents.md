# Agents: catalogue, configuration-driven agents and A2A

This page is an English overview of how agents are defined and served. The authoritative, detailed
operations guide (in Dutch) is
[`services/embabel-agent-service/docs/agent-integration/OPERATIONS.md`](../../../services/embabel-agent-service/docs/agent-integration/OPERATIONS.md).
When in doubt, that guide and the code win.

## The agent catalogue

Workflows are composed of references to agents in a central **agent catalogue**, visible in the
dashboard under **Workflow design → Agents** (`GET /api/agent-catalog`). The catalogue has one
section per source:

| Section | Source | Workflow reference |
| --- | --- | --- |
| **Local** | Markdown agent definitions in the repository's [`agents/`](../../../agents/README.md) folder (mounted at `/agents`, recursive; subfolders become the hierarchy shown in the dashboard). | `local:<agent-id>` |
| **One section per A2A provider** (locally: **LiteLLM**) | Agents served over the [Agent2Agent (A2A)](https://a2a-protocol.org/) protocol by a provider gateway or an agent runtime. **Details** fetches the agent card live. | `a2a:<provider>:<agent>`, e.g. `a2a:litellm:qa-engineer` |

Additional LiteLLM-compatible A2A gateways and agent runtimes can be added in the dashboard under
**Workflow designer → Configuration → A2A services**. Their secrets are stored encrypted (AES-GCM)
with `A2A_SERVICE_ENCRYPTION_SECRET` and `A2A_SERVICE_ENCRYPTION_SALT`; without that key nothing can
be stored (fail closed).

### Using the agents of an agent runtime

Agents published in an agent runtime (dashboard: **Runtime Management**) can be used in workflows without
registering each of them in LiteLLM. Add the runtime once as an A2A service of type **Agent runtime**:

| Field | Local stack |
| --- | --- |
| Id | for example `main`; workflows then refer to `a2a:main:<agent>` |
| Base URL | `http://embabel-agent-runtime:8082` |
| Caller token URL | `http://keycloak:8080/realms/openjcockpit/protocol/openid-connect/token` |
| Caller client id | `openjcockpit-a2a` |
| Caller client secret | the value of `A2A_CLIENT_SECRET` |

The agent service reads `GET /a2a` of the runtime, which lists the Agent Cards of the agents that are published
over A2A for the tenant in the caller's token (locally `local`) and are not disabled. A change there is visible in the
catalogue at once. Agents that only have a definition file, such as the seeded agents, are not listed; they stay
available through LiteLLM. Use the client `openjcockpit-a2a`: the runtime accepts the workflow run header, which
gives an agent its Git workspace, only from that client. In configuration the type is
`openjcockpit.a2a-providers[].type: agent-runtime`.

## Defining an agent

An agent is one Markdown file: YAML front matter followed by the agent's instructions.

```markdown
---
id: my-agent                 # required, lowercase kebab-case, unique across this folder
name: "My Agent"             # optional display name
version: "1.0.0"             # required
description: "What it does"  # optional
model: agent-chat            # required, a configured model alias
skills: []                   # optional skill ids
tools: []                    # optional tool ids (granted only server-side)
guardrails: [pii-protection] # optional
---
# Role
...
```

See [`agents/README.md`](../../../agents/README.md) for the local catalogue rules. Invalid files are
still listed in the dashboard, marked with the problem.

## Where A2A is served

Inbound A2A (`/a2a/{agentId}` and the Agent Cards under `/a2a/{agentId}/.well-known/`) is hosted by
**`embabel-agent-runtime`** (host port 8092 locally), not by `embabel-agent-service`. The advertised URL is
`A2A_PUBLIC_BASE_URL` (locally `http://embabel-agent-runtime:8082`); the `url` of each agent in
[`infrastructure/litellm/config.yaml`](../../../infrastructure/litellm/config.yaml) must equal
`A2A_PUBLIC_BASE_URL/a2a/<agent>`. Outbound A2A — the provider clients that list agents for the catalogue and
call `a2a:` agents in workflows — stays in `embabel-agent-service`. See [Agent runtime](../concepts/agent-runtime.md).

**Migration note.** Before the split the endpoints were at `http://embabel-agent-service:8081/a2a/...`
(host port 8091). Callers going through LiteLLM need no change; direct callers must use the runtime's
address. The protocol, card content, error codes and authentication are unchanged.

## Long-running agents: tasks, polling and Stop

An agent run can take longer than any sensible HTTP timeout. The workflow engine therefore starts A2A agents
as **tasks** and polls them, instead of holding one request open for the whole run:

1. `message/send` with `configuration.blocking=false`: the runtime stores a task (`submitted`) and answers at
   once; the agent runs on the runtime in the background.
2. `tasks/get` every `openjcockpit.agent-workflows.a2a-tasks.poll-interval` (2s) until the task is
   `completed` (the reply is the task's artifact), `failed` or `canceled`.
3. **Stop** on a workflow run, or an agent exceeding `a2a-tasks.timeout` (1h), sends `tasks/cancel`. The
   runtime interrupts the run at once and blocks every further tool call (no git write after a cancel). When
   the run cannot stop within a few seconds (a model call in flight), the task stays `working` with
   `metadata.stopping=CANCEL_REQUESTED` and a status message; the workflow records it as a `STOPPING` event,
   and the dashboard shows the agent as *Stopping…* until the run has really ended.
4. When the runtime shuts down, running tasks get a grace period (`metadata.stopping=RUNTIME_SHUTDOWN`, also
   shown as `STOPPING`); tasks still running afterwards fail with reason `RUNTIME_SHUTDOWN`. A task whose
   runtime instance died without shutting down fails with reason `RUNTIME_STOPPED` after the lease timeout.

Tasks live in the runtime's own database `agent_runtime` (table `a2a_tasks`), so any runtime replica answers
`tasks/get` and accepts `tasks/cancel`; the instance running the task picks up a cancel within one second.
A task is visible only to the tenant and caller identity that created it, through the agent it was sent to.
This works through the LiteLLM A2A gateway unchanged (it forwards `configuration.blocking` and the `tasks/*`
methods) and for direct callers alike. An agent without task support answers the non-blocking send directly,
which the engine accepts as before. Without `configuration.blocking=false`, `message/send` still blocks.

Engine settings (`embabel-agent-service`): `openjcockpit.agent-workflows.a2a-tasks.{poll-interval, timeout,
cancel-timeout, unreachable-timeout}`. Runtime settings: `openjcockpit.agent-definitions.a2a.tasks.*`
(`A2A_TASKS_*` environment variables; see the runtime's `application.yml`).

## The seeded agents

The local stack seeds four role-based agents, defined in
[`embabel-agent-runtime/agent-definitions/agents/`](https://github.com/OpenJCockpit/OpenJCockpit-Agent-Runtime/tree/main/embabel-agent-runtime/agent-definitions/agents)
of the OpenJCockpit-Agent-Runtime repository
(shipped in the `openjcockpit/embabel-agent-runtime` image) and served over A2A through LiteLLM by
`embabel-agent-runtime`:

| Agent | Role | Git tools |
| --- | --- | --- |
| `business-analyst` | Turns a business request into clear, testable requirements and acceptance criteria | `git.list_files`, `git.read_file` |
| `solution-architect` | Designs a solution for given requirements: components, boundaries, integrations and trade-offs | `git.list_files`, `git.read_file` |
| `software-developer` | Implements a designed change as small, reviewable code changes with tests | `git.list_files`, `git.read_file`, `git.write_file` |
| `qa-engineer` | Designs test strategy and test cases and assesses whether acceptance criteria are met | `git.list_files`, `git.read_file`, `git.write_file` |

A `customer-support` example agent with a `customer-lookup` skill is also included.

The default workflows use these agents. See
[Agents and workflows](../workflows/agents-and-workflows.md#default-workflows-automatically-imported).

## How a configuration-driven agent runs

```text
A2A client ──► LiteLLM A2A gateway (/a2a/<agent>)
                 ▼
embabel-agent-runtime  POST /a2a/{agentId}   (A2A 0.3, JSON-RPC: message/send, tasks/get, tasks/cancel)
  ├─ JWT validation → tenant from the configured tenant claim
  ├─ workflow run id header (engine identity only) → run scope from embabel-agent-service
  ├─ AgentDefinitionResolver (once per run)
  │    tenant binding (embabel-agent-service, internal API): enabled agents, tool allowlist, mandatory guardrails, pins
  │    source order: REMOTE → LAST_KNOWN_GOOD → LOCAL definition
  │    ⇒ immutable resolved definition: skills, tools (server registry ∩ allowlist), guardrails, model alias
  ├─ Embabel agent with the resolved prompt, skills, call-time-checked tools (OPA decision by
  │    embabel-agent-service per call) and guardrails
  └─ LLM call via the LiteLLM model gateway (model = alias)
```

Key properties, as documented in the operations guide:

- **Tools are granted server-side only.** Tool access requires both the agent definition and the
  tenant binding's allowlist, and each call is re-checked at call time (including OPA).
- **Guardrails fail closed.** A guardrail id without an operational executor blocks the run
  (`GUARDRAIL_MISSING`). The built-in `pii-protection` guardrail checks LLM input and output.
- **Snapshots cannot restore revoked rights.** Every chosen definition is validated against the
  *current* binding, tools, guardrails and model.
- The Embabel service calls LiteLLM's **model** route for its own LLM calls, never its own A2A route,
  so there is no loop.

## Limitations

From the operations guide (§11):

- LiteLLM has no API for agent Markdown or skill package content; remote content is `UNSUPPORTED`,
  so the local source provides content.
- A2A: only version 0.3; `message/send` (blocking or as a task), `tasks/get` and `tasks/cancel`. No
  streaming, `tasks/resubscribe` or push notifications, no authenticated extended card. A cancelled run stops
  at its next model-call boundary at the latest; a model call already in flight is not aborted mid-response
  by every provider.
- The tenant claim exists only for the local service client `openjcockpit-a2a` (hard-coded
  `tenant_id=local`). Real users and tenants still need a Keycloak mapper per tenant.
- `logging.level.com.embabel.agent: DEBUG` (existing setting) can log prompt content; `INFO` is
  recommended in production.
- `LiteLlmPolicyGuardrailExecutor` proves attachment configuration via `/policies/resolve`, not actual
  per-call execution; whether the policy engine is available in the LiteLLM edition used has not been
  live-verified.

## Try it

With the stack running:

```bash
./scripts/a2a-roundtrip.sh        # calls the four seeded agents through the LiteLLM A2A gateway (:4100)
```

## Related

- [Agents and workflows](../workflows/agents-and-workflows.md)
- [Policy enforcement](../governance/policy-enforcement.md)
- [LLM providers](llm-providers.md)
- [Skills Hub](skills-marketplace.md)
