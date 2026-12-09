# ControlTower: interview-first discovery

ControlTower turns an idea into small, dependency-aware specs that the [spec queue](spec-queue.md) can
implement one by one. It interviews people about a project or a feature, has an assistant ask follow-up
questions and split the requirements into at most six small, testable specs, validates their dependencies as
a DAG, publishes each approved spec to its own branch, and dispatches ready specs to the project's spec queue.

It was migrated from the separate OpenJControlTower service into `ai-control-service` (package
`nl.metafactory.aicontrol.controltower`). It works on OpenJCockpit **projects**: their Git repository and
credentials, their [spec folder](spec-driven-development.md) and their spec queue. There is no separate
repository registry, Git job container or service client any more.

```mermaid
flowchart LR
  T[Interview templates] --> P[Project interview]
  P --> F[Feature interviews]
  P --> G[Spec generation]
  F --> G
  G --> D[Draft specs + dependency DAG]
  D --> A{Approve<br/>OPA}
  A --> B[Branch spec/NNN-slug<br/>+ pull request]
  B --> M[Merged into base branch]
  M --> Q{Dispatch<br/>OPA}
  Q --> S[Spec queue]
  S --> X[DONE when merged]
```

## Flow

1. **Templates.** Interview templates are question sets of kind `PROJECT` or `FEATURE`; each question has a
   completion criterion and a follow-up budget (0-5). Spec templates are Markdown with the placeholders
   `{{SPEC_ID}}`, `{{WORKFLOW_ID}}`, `{{TITLE}}`, `{{SUMMARY}}`, `{{DEPENDENCIES}}` and
   `{{ACCEPTANCE_CRITERIA}}` (the first and last are required). A project template, a feature template and a
   default spec template are seeded as read-only built-ins. A template cannot change while an interview is in
   progress on it, or be deleted once an interview used it.
2. **Project interview first.** A feature interview needs a completed project interview of the same project;
   the project answers are the context for every later generation.
3. **Answers.** The assistant decides whether an answer meets the question's completion criterion. If not, it
   asks one follow-up, at most the question's budget, and then moves on.
4. **Generation.** A completed interview is decomposed into 1-6 DRAFT specs (`max-specs-per-generation`).
   Nothing the assistant returns is trusted: every spec needs a title, a summary and at least two acceptance
   criteria, dependencies may only point to earlier specs of the same answer or to specs the project already
   has, and the project's specs must stay a DAG. A refused plan leaves the interview `COMPLETE` with the reason,
   so generation can be retried.
5. **Approval.** Approving a DRAFT spec asks the policy engine (see below), then pushes a new branch
   `spec/NNN-<slug>` cut from the base branch, with `specs/NNN-<slug>/{spec,plan,tasks,review}.md` and a line
   in `specs/_index.md`, one commit per file. `NNN` is the next number after every spec folder on the base
   branch and every spec ControlTower already approved. The response carries the pull-request URL. Nothing is
   force-pushed and an existing branch is never reused.
6. **Merge.** Review and merge the spec branch into the base branch like any other pull request.
7. **Dispatch.** The dispatch proposal lists the *ready* specs (APPROVED and every dependency DONE), highest
   priority first and otherwise in dependency order. Dispatch adds them to the spec queue with the workflow
   you choose (for example `wf-spec-implement`). The spec queue only accepts a spec file that is on the base
   branch, so a spec whose branch is not merged yet is reported as `NOT_ON_BASE_BRANCH`. Dispatch stops at the
   first spec that is not queued.
8. **Done.** ControlTower follows the queue item: `MERGED` or `COMPLETED_NO_CHANGES` makes the spec DONE (and
   its dependants ready); `SKIPPED`, `CANCELLED` or `REMOVED` makes it APPROVED again so it can be dispatched
   anew. A `FAILED` item keeps the spec DISPATCHED until the queue's retry or skip decides.

## The assistant

With `CONTROLTOWER_ASSISTANT_MODE=embabel` (the default) assessment and decomposition run as agent workflows
in `embabel-agent-service`, like every other agent run:

| Workflow | Agent | Purpose |
| --- | --- | --- |
| `wf-discovery-assess` | `local:discovery-interviewer` | Is the answer adequate? If not, one follow-up question. |
| `wf-discovery-decompose` | `local:spec-decomposer` | 1-6 small specs with acceptance criteria and dependencies. |

The agents live in [`agents/controltower`](../../../agents/controltower), use the `agent-chat` model alias,
have **no tools** and return only JSON. The workflows are part of the default bundle (group *Discovery
(ControlTower)*). Each start is policy-checked by the agent service.

Agent runs are asynchronous. Answering or generating then returns the interview as `ASSESSING` or
`GENERATING`; reading the interview again (`GET .../interviews/{id}`) picks up the run's result. A run that
fails withdraws the answer (or leaves the interview `COMPLETE`) with the reason in `assistantMessage`. A run
whose result has not arrived after `CONTROLTOWER_ASSISTANT_RUN_TIMEOUT` (30 minutes) is given up the same way.

`CONTROLTOWER_ASSISTANT_MODE=demo` uses a deterministic assistant without an LLM: answers shorter than 25
characters get a follow-up, and every generation produces the same three illustrative specs. Do not treat
those as vetted requirements.

The frontend repository's reduced e2e stack (`npm run stack:reduced`) starts `ai-control-service` in demo mode, so
its Playwright spec `e2e/specs/controltower.spec.ts` can run an interview through to draft specs deterministically.
Without `embabel-agent-service` that stack also has no policy decision point, and the spec checks that approval then
fails closed.

## Policies

Approval and dispatch are governed steps. `ai-control-service` asks `embabel-agent-service`
(`POST /api/policy-decisions/discovery`), which decides with the platform's OPA settings, fail mode and audit
trail, like every workflow decision. If no decision can be obtained, the step is refused. The rules are in
[`infrastructure/opa/policies/discovery_decision.rego`](../../../infrastructure/opa/policies/discovery_decision.rego),
tuned in its `discovery_config`:

| Rule | Default |
| --- | --- |
| Approval and dispatch need `openjcockpit-operator` or `-admin` (defence in depth) | On |
| Four-eyes: whoever generated a spec may not approve it | Off |
| Minimum acceptance criteria (`- [ ]` items) per spec | 2 |
| A spec that looks like it contains a private key or access token cannot be approved | On |
| Dispatch freeze | Off |

The policy engine never receives spec text: `ai-control-service` counts the acceptance criteria and scans for
secrets itself and sends only the results. See [Policy enforcement](../governance/policy-enforcement.md).

## Ranking

Ready specs are ranked before dispatch. `CONTROLTOWER_RANKING_PROVIDER=deterministic` (the default) gives every
spec the same priority, so the dependency order decides. `laya` or `jev` asks that decision API
(`CONTROLTOWER_RANKING_ENDPOINT`, `CONTROLTOWER_RANKING_API_KEY`) for an urgency; it receives each ready spec's
title and first 1 200 characters. Opt in only after a data classification and vendor review. Ranking can never
make a spec ready, and any failure falls back to the deterministic priority.

## API

All endpoints are in the [OpenAPI contract](../../../shared/contracts/paths/controltower.yaml) (tag
`ControlTower`). Reads need `openjcockpit-viewer`, changes `openjcockpit-operator`; project routes also need
[project access](../governance/authorization-model.md).

| Endpoint | Purpose |
| --- | --- |
| `GET/POST /api/discovery-templates`, `PUT/DELETE /api/discovery-templates/{templateId}` | Interview templates |
| `GET/POST /api/discovery-spec-templates` | Spec templates |
| `GET/POST /api/projects/{projectId}/discovery/interviews` | List or start interviews |
| `GET /api/projects/{projectId}/discovery/interviews/{interviewId}` | Read an interview (picks up a finished run) |
| `POST .../interviews/{interviewId}/answers` | Answer the current question |
| `POST .../interviews/{interviewId}/generate` | Generate draft specs (optional spec template and workflow) |
| `GET /api/projects/{projectId}/discovery/specs`, `.../graph` | Specs and their dependency graph |
| `POST /api/projects/{projectId}/discovery/specs/{specId}/approve` | Approve and publish a draft spec |
| `GET .../discovery/dispatch-proposal`, `POST .../discovery/dispatch` | Ready specs, and dispatch to the spec queue |

## Configuration

| Variable | Default | Purpose |
| --- | --- | --- |
| `CONTROLTOWER_ASSISTANT_MODE` | `embabel` | `embabel` (agent workflows) or `demo` (no LLM) |
| `CONTROLTOWER_ASSESS_WORKFLOW_ID`, `CONTROLTOWER_DECOMPOSE_WORKFLOW_ID` | `wf-discovery-assess`, `wf-discovery-decompose` | Assistant workflows |
| `CONTROLTOWER_ASSISTANT_RUN_TIMEOUT` | `PT30M` | Give up a pending assistant run after this long |
| `CONTROLTOWER_DEFAULT_WORKFLOW_ID` | `wf-spec-implement` | `{{WORKFLOW_ID}}` when a generation names no workflow |
| `CONTROLTOWER_MAX_SPECS_PER_GENERATION` | `6` | Upper bound of specs per generation |
| `CONTROLTOWER_RANKING_PROVIDER` | `deterministic` | `deterministic`, `laya` or `jev` |
| `CONTROLTOWER_RANKING_ENDPOINT`, `CONTROLTOWER_RANKING_API_KEY` | Laya `/v1/systemone`, empty | Decision API for `laya`/`jev` |
| `CONTROLTOWER_RANKING_CONNECT_TIMEOUT`, `CONTROLTOWER_RANKING_READ_TIMEOUT` | `PT5S`, `PT30S` | Bounds of the decision API call |

## Differences from the standalone OpenJControlTower

- Repositories are OpenJCockpit projects; ControlTower's own repository registry, encrypted credentials and
  connection check are gone (use project management and its Git check).
- Approval pushes `spec/NNN-<slug>` with JGit in-process instead of `spec/<spec id>` from a Docker or
  Kubernetes job container. The spec number is assigned on approval.
- Dispatch calls the spec queue in-process instead of over HTTP with the `openjcontroltower-service` client;
  "repository published" is checked by the queue instead of confirmed by hand, and DONE follows the queue item
  instead of a manual acknowledgement.
- AI runs through Embabel agent workflows instead of a direct Spring AI call; ControlTower's own OPA settings
  page is replaced by the platform OPA configuration.
- Existing OpenJControlTower data is not migrated.
