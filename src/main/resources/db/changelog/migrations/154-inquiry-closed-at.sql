--liquibase formatted sql

--changeset simplehearing:154-inquiry-closed-at
-- When an inquiry was closed (converted, discontinued or dropped); NULL while it is open.
ALTER TABLE inquiries ADD COLUMN IF NOT EXISTS closed_at TIMESTAMP WITH TIME ZONE;

-- Existing closed inquiries: the time of their last status change / conversion, falling back to the last update.
UPDATE inquiries i
SET closed_at = COALESCE(
    (SELECT MAX(l.created_at) FROM inquiry_logs l
      WHERE l.inquiry_id = i.id AND l.log_type IN ('STATUS_CHANGED', 'CONVERTED')),
    i.updated_at)
WHERE i.status IN ('CONVERTED', 'DISCONTINUED', 'DROPPED') AND i.closed_at IS NULL;

--rollback ALTER TABLE inquiries DROP COLUMN IF EXISTS closed_at;
