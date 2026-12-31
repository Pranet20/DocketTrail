CREATE TABLE client (
    firm_id uuid NOT NULL REFERENCES firm,
    id uuid DEFAULT gen_random_uuid(),
    name varchar(120) NOT NULL CHECK (length(trim(name)) > 0),
    version bigint NOT NULL DEFAULT 1 CHECK (version > 0),
    PRIMARY KEY (firm_id, id)
);
CREATE TABLE matter (
    firm_id uuid NOT NULL REFERENCES firm,
    id uuid DEFAULT gen_random_uuid(),
    client_id uuid NOT NULL,
    client_name text NOT NULL,
    title varchar(160) NOT NULL CHECK (length(trim(title)) > 0),
    profile_id text NOT NULL,
    filing_type text NOT NULL CHECK (filing_type IN ('NEW','SUBSEQUENT')),
    parent_ref varchar(100),
    parties jsonb NOT NULL CHECK (jsonb_array_length(parties) > 0),
    author text NOT NULL,
    lead text,
    status text NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN','CLOSED')),
    version bigint NOT NULL DEFAULT 1 CHECK (version > 0),
    CHECK (filing_type = 'NEW' OR coalesce(length(trim(parent_ref)),0) > 0),
    PRIMARY KEY (firm_id, id),
    FOREIGN KEY (firm_id, client_id) REFERENCES client(firm_id, id)
);
CREATE INDEX lead_queue ON matter(firm_id, lead, id);
CREATE TABLE assignment (
    firm_id uuid NOT NULL,
    matter_id uuid NOT NULL,
    subject text NOT NULL,
    PRIMARY KEY (firm_id, matter_id, subject),
    FOREIGN KEY (firm_id, matter_id) REFERENCES matter(firm_id, id)
);
CREATE INDEX assigned ON assignment(firm_id, subject, matter_id);
CREATE TABLE audit_event (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    firm_id uuid NOT NULL REFERENCES firm,
    actor text NOT NULL,
    action text NOT NULL,
    object_id uuid NOT NULL,
    occurred_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
DO $$
DECLARE rel text;
BEGIN
    FOREACH rel IN ARRAY ARRAY['client','matter','assignment','audit_event'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', rel);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', rel);
        EXECUTE format('CREATE POLICY tenant ON %I USING (firm_id = nullif(current_setting(''docket.firm'', true), '''')::uuid)', rel);
    END LOOP;
END $$;
GRANT SELECT, INSERT, UPDATE ON client, matter TO docket_app;
GRANT SELECT, INSERT, DELETE ON assignment TO docket_app;
GRANT INSERT ON audit_event TO docket_app;
