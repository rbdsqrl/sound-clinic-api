--liquibase formatted sql

--changeset simplehearing:148-organisation-default-clinic
-- The clinic staff check in at when they aren't assigned to one. Nullable: with no default, the first clinic in the list is used.
ALTER TABLE organisations ADD COLUMN IF NOT EXISTS default_clinic_id UUID REFERENCES clinics (id) ON DELETE SET NULL;

--rollback ALTER TABLE organisations DROP COLUMN IF EXISTS default_clinic_id;
