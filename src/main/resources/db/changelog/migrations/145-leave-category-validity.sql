--liquibase formatted sql

--changeset simplehearing:145-leave-category-validity
-- What happens to a leave type's unused days: CYCLE_END = they expire when the leave year ends (the behaviour every existing
-- type already has), CARRY_OVER = they roll into the next leave year, CUSTOM_CYCLE = the allowance renews every cycle_months
-- months on its own cycle (anchored to the leave year start) instead of yearly.
ALTER TABLE leave_categories ADD COLUMN IF NOT EXISTS validity VARCHAR(20) NOT NULL DEFAULT 'CYCLE_END';
ALTER TABLE leave_categories ADD COLUMN IF NOT EXISTS cycle_months INT;

--rollback ALTER TABLE leave_categories DROP COLUMN IF EXISTS cycle_months;
--rollback ALTER TABLE leave_categories DROP COLUMN IF EXISTS validity;
