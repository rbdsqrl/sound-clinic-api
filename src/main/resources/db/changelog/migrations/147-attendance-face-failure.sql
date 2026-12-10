--liquibase formatted sql

--changeset simplehearing:147-attendance-face-failure
-- Why a check-in's face check failed, and the photo taken at that moment. Both are only filled when the face did not match
-- (a successful check-in keeps no photo); they let a manager reviewing an unverified check-in see what happened.
ALTER TABLE attendance ADD COLUMN IF NOT EXISTS face_failure_reason TEXT;
ALTER TABLE attendance ADD COLUMN IF NOT EXISTS face_failure_image TEXT;

--rollback ALTER TABLE attendance DROP COLUMN IF EXISTS face_failure_image;
--rollback ALTER TABLE attendance DROP COLUMN IF EXISTS face_failure_reason;
