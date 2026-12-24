--liquibase formatted sql

--changeset simplehearing:155-inquiry-closed-at-from-activity-log
-- Re-derive the close date of already-closed inquiries from their activity log, which holds the real moment:
--   CONVERTED            -> the "Converted to Case" entry
--   DROPPED/DISCONTINUED -> the latest "Status changed ... to X" / "Status: ... -> X" entry for the status it is in now
-- Anything with no matching entry keeps the value migration 154 gave it.
UPDATE inquiries i
SET closed_at = COALESCE(
    CASE WHEN i.status = 'CONVERTED' THEN
        (SELECT MAX(l.created_at) FROM inquiry_logs l
          WHERE l.inquiry_id = i.id AND l.log_type = 'CONVERTED')
    END,
    (SELECT MAX(l.created_at) FROM inquiry_logs l
      WHERE l.inquiry_id = i.id AND l.log_type = 'STATUS_CHANGED' AND l.notes LIKE '%' || i.status),
    i.closed_at,
    i.updated_at)
WHERE i.status IN ('CONVERTED', 'DISCONTINUED', 'DROPPED');

--rollback SELECT 1;
