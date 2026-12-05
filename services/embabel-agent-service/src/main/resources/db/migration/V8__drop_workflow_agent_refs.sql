-- ADR 002 / workflow-graph-backend-spec P5.2: a workflow's agents and approval gate live in its graph
-- (the workflow definition file), not in this linking table.
--
-- IRREVERSIBLE, and only safe after the graph migration has been applied: a workflow definition file
-- without a graph has lost its agent order once this table is gone. Apply the graph migration with the previous release
-- (graph-migration=apply) and check its report first, and take a backup of this table
-- (deploy/scripts/backup.sh on compose, a PVC/database snapshot on Kubernetes) before deploying this version.
DROP TABLE workflow_agent_refs;
