<p align="center">
  <img src="OpenJCockpit_logo_horizontal.png" alt="OpenJCockpit" width="620">
</p>

<h3 align="center">The open-source AI Software Factory</h3>

<p align="center">
  <strong>You are the pilot. AI is your crew. Quality is the destination.</strong>
</p>

<p align="center">
  <a href="docs/readme/getting-started/quickstart.md">Getting started</a> ·
  <a href="docs/readme/README.md">Documentation</a> ·
  <a href="https://openjcockpit.github.io/OpenJCockpit-docs/">Docs site</a> ·
  <a href="CONTRIBUTING.md">Contributing</a>
</p>

<p align="center">
  <a href="LICENSE"><img alt="License: Apache 2.0" src="https://img.shields.io/badge/license-Apache%202.0-blue.svg"></a>
  <a href="https://github.com/OpenJCockpit/OpenJCockpit/actions/workflows/ci-summary.yml"><img alt="CI" src="https://github.com/OpenJCockpit/OpenJCockpit/actions/workflows/ci-summary.yml/badge.svg"></a>
  <img alt="Java 25" src="https://img.shields.io/badge/Java-25-orange.svg">
</p>

---

**OpenJCockpit** is a self-hosted, open-source **AI Software Factory for governed agentic
software development**. Instead of one AI assistant writing code in isolation, it runs **teams of
specialised AI agents** (business analyst, solution architect, software developer, QA engineer) through
**specification-driven workflows**, with **policy checks, human approval gates and reviewable Git
delivery** built in. You decide what gets built, which agents may do what, and where a human must
approve. The agents do the work in a branch you review.

## How it works

```mermaid
flowchart LR
    A["💡 Idea or<br/>requirement"] --> B["📐 Spec<br/>(Business Analyst)"]
    B --> C["⚙️ Workflow run<br/>Architect → Developer → QA"]
    C --> D{"🙋 Approval gate<br/>(optional)"}
    D -- "accept with comments" --> C
    D -- accept --> E["🌿 Reviewed branch<br/>with checkpoints"]
    E --> F["✅ Pull request<br/>and merge"]
```

Every workflow start and tool call is checked by [Open Policy Agent](https://www.openpolicyagent.org/),
humans approve at gates you choose, and each run delivers a Git branch with a checkpoint commit per
agent. Default workflows never open pull requests or merge on their own.
→ [Overview](docs/readme/concepts/overview.md) · [Architecture](docs/readme/concepts/architecture.md)

## Deployment and operational readiness

OpenJCockpit runs on infrastructure your organisation controls. It is designed to support digital and
operational sovereignty over AI-assisted software development: policy-driven workflows, human approval
gates and Git delivery to your own repositories, instead of handing that process to an externally managed
AI development platform. OpenJCockpit is already deployed in a production environment.

- **Production profiles** for Kubernetes (preferred) and a single VM/VPS host share the same images,
  Spring `prod` profile, OPA policies and alert rules. The `prod` profile refuses placeholder secrets and
  the development profile, and OPA runs fail-closed with a locked configuration.
- **Published container images** on GHCR, one immutable set per release tag, built by
  [`release-images.yml`](.github/workflows/release-images.yml): non-root, scanned for critical
  vulnerabilities, and the only tags the deploy scripts accept. `git-mcp-server` is built from the release
  tag's source at deploy time.
- **Documented operations:** install, upgrade, rollback, backup and restore (with a restore drill), smoke
  tests and Prometheus alert rules ([`deploy/`](deploy/README.md)).
- **Your own model infrastructure:** agent chat and coding models run through a LiteLLM gateway on an
  Ollama-compatible endpoint you operate. OpenJCockpit is the application and governance layer next to
  that infrastructure; it does not schedule GPUs or replace your cluster or model-serving platform. The
  `best`/`cheapest` model aliases and embeddings still call the OpenAI API directly, and an OpenAI API key
  is required to boot ([LLM providers](docs/readme/integrations/llm-providers.md)).

Java application development is currently the primary focus.

Security, compliance and availability depend on how and where you deploy it. The production profiles were
reviewed internally, not independently penetration-tested or certified, and `ai-control-service` and
`embabel-agent-service` run as single replicas. Before deploying, read the
[Production runbook](docs/readme/operations/production-runbook.md), the
[Security review](docs/readme/governance/security-review.md) and the
[Known limitations](docs/readme/operations/known-limitations.md).

## Quickstart

**Prerequisites:** Docker with Docker Compose, [Ollama](https://ollama.com) on the host and an
**OpenAI API key**. The [Quickstart](docs/readme/getting-started/quickstart.md) lists the model to pull and
the seeded local sign-in.

```bash
cp .env.example .env                 # then set OPENAI_API_KEY in .env
docker compose up --build            # backend stack
git clone https://github.com/OpenJCockpit/OpenJCockpit-frontend.git ../OpenJCockpit-frontend \
  && cd ../OpenJCockpit-frontend && docker compose up --build   # dashboard on http://localhost:4000
```

Pull the Ollama model first and keep Ollama running; the exact steps are in the
[Quickstart](docs/readme/getting-started/quickstart.md). The agent runtime lives in the separate
[OpenJCockpit-Agent-Runtime](https://github.com/OpenJCockpit/OpenJCockpit-Agent-Runtime) repository; Compose pulls
its released image `ghcr.io/openjcockpit/embabel-agent-runtime:v0.1.11`.

## Documentation

**Which doc do I read?**

- **Learn by doing:** guided tutorials on the [docs site](https://openjcockpit.github.io/OpenJCockpit-docs/).
- **Look something up:** the [documentation index](docs/readme/README.md) (also published as Reference on the docs site).
- **Contribute:** [CONTRIBUTING.md](CONTRIBUTING.md).
- **AI assistants:** [`llms.txt`](llms.txt).

## Security and current limitations

OpenJCockpit is designed to support governed AI-driven software engineering. The Docker Compose stack
from the Quickstart (`docker-compose.yml`) is a **local development environment**: it uses publicly known
seed credentials, can expose the Docker daemon to a service, and publishes many ports, among other
limitations. Never expose it to a shared or production environment. Use the production profiles under
[`deploy/`](deploy/README.md) instead, and still make your own assessment of them against your security and
compliance requirements. In every deployment, authorization is role-based and not yet scoped per project
for runs, jobs and workflows.

- [Security considerations](docs/readme/governance/security-considerations.md)
- [Known limitations](docs/readme/operations/known-limitations.md)
- Found a vulnerability? Please report it privately; see [SECURITY.md](SECURITY.md).

## Community and contributing

OpenJCockpit is open source under the [Apache License 2.0](LICENSE) (see also [NOTICE](NOTICE)).
Contributions are welcome: bug reports, ideas for agents and workflows, documentation and code.

- Read the [contribution guide](CONTRIBUTING.md) and the [Code of Conduct](CODE_OF_CONDUCT.md).
- Report bugs or propose features in [GitHub Issues](https://github.com/OpenJCockpit/OpenJCockpit/issues).
- Set up your environment with [Local development](docs/readme/development/local-development.md).

If OpenJCockpit is useful to you or you like the direction, **try it, share feedback, and give the
project a ⭐ on GitHub**. It helps others discover governed agentic software development.
