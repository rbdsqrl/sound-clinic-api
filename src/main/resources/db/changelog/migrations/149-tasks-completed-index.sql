--liquibase formatted sql

--changeset simplehearing:149-tasks-completed-index
-- Backs the Tasks board (completed tasks finished in the last few days) and the completed-task archive, both of which
-- filter an organisation's tasks by status and order / bound them by when they were completed.
CREATE INDEX IF NOT EXISTS idx_tasks_org_status_completed ON tasks (org_id, status, completed_at DESC);

--rollback DROP INDEX IF EXISTS idx_tasks_org_status_completed;
