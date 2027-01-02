CREATE TABLE signal_outbox (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    trace uuid NOT NULL,
    created timestamptz NOT NULL DEFAULT clock_timestamp(),
    published timestamptz
);
CREATE INDEX waiting_signal ON signal_outbox(created,id) WHERE published IS NULL;
CREATE TABLE signal_receipt (
    id uuid PRIMARY KEY REFERENCES signal_outbox,
    received timestamptz NOT NULL DEFAULT clock_timestamp()
);
GRANT INSERT,SELECT,UPDATE(published) ON signal_outbox TO docket_app;
GRANT SELECT,INSERT ON signal_receipt TO docket_app;

CREATE FUNCTION emit_signal() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    INSERT INTO signal_outbox(trace)
    VALUES(coalesce(nullif(current_setting('docket.trace',true),'')::uuid,gen_random_uuid()));
    RETURN NULL;
END $$;
CREATE TRIGGER signal_created AFTER INSERT ON notice_job FOR EACH ROW EXECUTE FUNCTION emit_signal();
