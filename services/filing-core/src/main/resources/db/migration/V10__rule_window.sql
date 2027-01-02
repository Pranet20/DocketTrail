ALTER TABLE rule_revision
    ADD COLUMN valid_from date,
    ADD COLUMN valid_until date,
    ADD CONSTRAINT rule_window CHECK (valid_from IS NULL OR valid_until IS NULL OR valid_from < valid_until);
