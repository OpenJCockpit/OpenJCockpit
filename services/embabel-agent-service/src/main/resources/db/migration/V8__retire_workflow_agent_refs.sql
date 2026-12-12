-- ADR 002 / workflow-graph-backend-spec P5.2: a workflow's agents and approval gate live in its graph
-- (the workflow definition file), not in this linking table.
--
-- The table is renamed, not dropped: a workflow definition file written by the previous release carries
-- no graph and no agents, its agent order exists only here. The first read of such a file builds its
-- graph from this table (LegacyAgentLinks); the next write persists it. The table can be dropped in a
-- later release, once every install has run this version.
ALTER TABLE workflow_agent_refs RENAME TO workflow_agent_refs_legacy;
