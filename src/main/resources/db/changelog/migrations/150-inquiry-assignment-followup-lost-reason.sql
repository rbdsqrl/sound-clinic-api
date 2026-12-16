--liquibase formatted sql

--changeset simplehearing:150-inquiry-assignment-followup-lost-reason
-- assigned_to: the staff member handling the inquiry (reminders go to them + business owners).
-- follow_up_date: when it should next be chased. lost_reason: why it was dropped/discontinued.
ALTER TABLE inquiries ADD COLUMN IF NOT EXISTS assigned_to UUID REFERENCES users (id) ON DELETE SET NULL;
ALTER TABLE inquiries ADD COLUMN IF NOT EXISTS follow_up_date DATE;
ALTER TABLE inquiries ADD COLUMN IF NOT EXISTS lost_reason VARCHAR(30);

CREATE INDEX IF NOT EXISTS idx_inquiries_assigned_to ON inquiries (assigned_to);

--rollback DROP INDEX IF EXISTS idx_inquiries_assigned_to;
--rollback ALTER TABLE inquiries DROP COLUMN IF EXISTS lost_reason;
--rollback ALTER TABLE inquiries DROP COLUMN IF EXISTS follow_up_date;
--rollback ALTER TABLE inquiries DROP COLUMN IF EXISTS assigned_to;
