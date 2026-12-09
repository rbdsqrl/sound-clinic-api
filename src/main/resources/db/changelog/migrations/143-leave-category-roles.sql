--liquibase formatted sql

--changeset simplehearing:143-leave-category-roles
-- Per-role rules for a leave category: whether people in a role can use it at all, and (optionally) how many
-- working days per leave year that role gets instead of the category default. No row = enabled with the default,
-- so every existing category keeps working for everyone exactly as before.
CREATE TABLE IF NOT EXISTS leave_category_roles (
    id           UUID          NOT NULL PRIMARY KEY,
    org_id       UUID          NOT NULL,
    category_id  UUID          NOT NULL REFERENCES leave_categories (id) ON DELETE CASCADE,
    role         VARCHAR(30)   NOT NULL,
    enabled      BOOLEAN       NOT NULL DEFAULT TRUE,
    annual_days  INT,                                   -- NULL = use the category's default
    CONSTRAINT uq_leave_category_role UNIQUE (category_id, role)
);
CREATE INDEX IF NOT EXISTS idx_leave_category_roles_org ON leave_category_roles (org_id);

--rollback DROP TABLE IF EXISTS leave_category_roles;
