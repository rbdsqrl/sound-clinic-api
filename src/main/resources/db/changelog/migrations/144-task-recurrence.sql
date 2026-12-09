--liquibase formatted sql

--changeset simplehearing:144-task-recurrence
-- A repeating task: the rule plus what each occurrence copies (title, assignees…). The task the creator makes is the first
-- occurrence; an hourly job creates each later one as an ordinary task on its day, until the series is stopped or ends.
CREATE TABLE IF NOT EXISTS task_recurrences (
    id                    UUID          NOT NULL PRIMARY KEY,
    org_id                UUID          NOT NULL,
    created_by            UUID          NOT NULL,
    title                 VARCHAR(255)  NOT NULL,
    description           TEXT,
    priority              VARCHAR(20)   NOT NULL DEFAULT 'MEDIUM',
    assignee_ids          TEXT          NOT NULL,          -- comma-separated user ids
    frequency             VARCHAR(20)   NOT NULL,          -- DAILY | WEEKLY | MONTHLY_DATE | MONTHLY_WEEKDAY
    weekdays              VARCHAR(40),                     -- comma-separated MONDAY..SUNDAY (WEEKLY, MONTHLY_WEEKDAY)
    month_days            VARCHAR(120),                    -- comma-separated 1..31 (MONTHLY_DATE)
    week_positions        VARCHAR(40),                     -- comma-separated 1,2,3,4,-1 = last (MONTHLY_WEEKDAY)
    start_date            DATE          NOT NULL,          -- due date of the first occurrence
    end_date              DATE,
    last_generated_date   DATE,
    active                BOOLEAN       NOT NULL DEFAULT TRUE,
    created_at            TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_task_recurrences_active ON task_recurrences (active);

ALTER TABLE tasks ADD COLUMN IF NOT EXISTS recurrence_id UUID REFERENCES task_recurrences (id) ON DELETE SET NULL;

--rollback ALTER TABLE tasks DROP COLUMN IF EXISTS recurrence_id;
--rollback DROP TABLE IF EXISTS task_recurrences;
