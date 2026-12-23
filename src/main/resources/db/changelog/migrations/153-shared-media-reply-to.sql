--liquibase formatted sql

--changeset simplehearing:153-shared-media-reply-to
-- A reply is a normal post that points at the post it answers. No foreign key: deleting the original
-- leaves the reply in place and its quote reads "original deleted".
ALTER TABLE shared_media ADD COLUMN IF NOT EXISTS reply_to_id UUID;

--rollback ALTER TABLE shared_media DROP COLUMN IF EXISTS reply_to_id;
