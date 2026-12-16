--liquibase formatted sql

--changeset simplehearing:151-backfill-inquiry-assignee
-- Inquiries that predate assignment: the person who first responded (the earliest activity-log entry written by
-- a user who still exists) becomes the assignee. Inquiries with no human activity stay unassigned.
UPDATE inquiries i
   SET assigned_to = (
         SELECT l.created_by
           FROM inquiry_logs l
           JOIN users u ON u.id = l.created_by
          WHERE l.inquiry_id = i.id
          ORDER BY l.created_at ASC, l.id ASC
          LIMIT 1)
 WHERE i.assigned_to IS NULL;

--rollback SELECT 1;
