--liquibase formatted sql

--changeset simplehearing:152-activity-assignment-enrollment
-- Lets a home activity be tied to one specific therapy (enrollment) so the therapy's plan can list it.
-- Optional: existing assignments stay unlinked.
ALTER TABLE activity_assignments ADD COLUMN IF NOT EXISTS enrollment_id UUID REFERENCES enrollments(id) ON DELETE SET NULL;
CREATE INDEX IF NOT EXISTS idx_activity_assignments_enrollment ON activity_assignments(enrollment_id);
