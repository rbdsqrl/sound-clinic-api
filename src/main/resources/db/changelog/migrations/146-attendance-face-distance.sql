--liquibase formatted sql

--changeset simplehearing:146-attendance-face-distance
-- How far the submitted face was from the enrolled one at check-in / verify (smaller = closer; the match threshold is
-- app.face.match-threshold, 0.6 by default). Recorded so mismatches on particular devices can be understood and the threshold tuned
-- from real data. Null when no face was checked or the record predates this.
ALTER TABLE attendance ADD COLUMN IF NOT EXISTS face_distance DOUBLE PRECISION;

--rollback ALTER TABLE attendance DROP COLUMN IF EXISTS face_distance;
