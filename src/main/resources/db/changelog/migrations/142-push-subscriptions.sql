--liquibase formatted sql

--changeset simplehearing:142-push-subscriptions
-- One row per browser/device a user has allowed notifications on (Web Push). A user can have several
-- (laptop + phone); the endpoint is the browser vendor's unique address for that device.
CREATE TABLE IF NOT EXISTS push_subscriptions (
    id          UUID PRIMARY KEY,
    user_id     UUID         NOT NULL,
    endpoint    TEXT         NOT NULL,
    p256dh      VARCHAR(255) NOT NULL,
    auth        VARCHAR(255) NOT NULL,
    user_agent  VARCHAR(255),
    created_at  TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX IF NOT EXISTS uq_push_subscriptions_endpoint ON push_subscriptions (endpoint);
CREATE INDEX IF NOT EXISTS idx_push_subscriptions_user ON push_subscriptions (user_id);

--rollback DROP TABLE IF EXISTS push_subscriptions;
