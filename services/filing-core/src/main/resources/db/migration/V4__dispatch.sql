ALTER TABLE packet ADD COLUMN returned_at timestamptz;
GRANT UPDATE(returned_at) ON packet TO docket_app;

CREATE TABLE vendor (
    firm_id uuid REFERENCES firm,
    subject varchar(160),
    kind text CHECK (kind IN ('PHYSICAL','PROCESS')),
    label varchar(100) NOT NULL,
    active boolean NOT NULL DEFAULT true,
    PRIMARY KEY(firm_id,subject,kind)
);
CREATE TABLE dispatch (
    firm_id uuid,
    id uuid,
    matter_id uuid NOT NULL,
    packet_id uuid NOT NULL,
    kind text NOT NULL CHECK (kind IN ('ELECTRONIC','PHYSICAL','PROCESS')),
    recipient varchar(160) NOT NULL,
    vendor_kind text GENERATED ALWAYS AS (nullif(kind,'ELECTRONIC')) STORED,
    issuer text NOT NULL CHECK (issuer <> recipient),
    instructions varchar(300) NOT NULL,
    inventory varchar(500) NOT NULL CHECK ((kind='PHYSICAL')=(inventory<>'')),
    expires timestamptz NOT NULL DEFAULT (now()+interval '48 hours'),
    PRIMARY KEY(firm_id,id),
    FOREIGN KEY(firm_id,matter_id,packet_id) REFERENCES packet(firm_id,matter_id,id),
    FOREIGN KEY(firm_id,recipient,vendor_kind) REFERENCES vendor(firm_id,subject,kind)
);
CREATE INDEX worker_inbox ON dispatch(firm_id,recipient,expires);
CREATE INDEX matter_jobs ON dispatch(firm_id,matter_id);
CREATE TABLE dispatch_event (
    firm_id uuid,
    job uuid,
    revision int CHECK (revision>=0),
    actor text NOT NULL,
    action text NOT NULL,
    proof varchar(300) NOT NULL,
    recorded timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY(firm_id,job,revision),
    FOREIGN KEY(firm_id,job) REFERENCES dispatch(firm_id,id)
);
CREATE TABLE rule_revision (
    firm_id uuid REFERENCES firm,
    id uuid,
    profile text NOT NULL,
    author text NOT NULL,
    source varchar(1000) NOT NULL,
    extra boolean NOT NULL,
    publisher text CHECK (publisher<>author),
    published timestamptz,
    retired timestamptz CHECK (retired>=published),
    PRIMARY KEY(firm_id,id)
);
CREATE UNIQUE INDEX one_live ON rule_revision(firm_id,profile) WHERE published IS NOT NULL AND retired IS NULL;
CREATE UNIQUE INDEX one_draft ON rule_revision(firm_id,profile) WHERE published IS NULL;
CREATE TABLE matter_note (
    firm_id uuid,
    matter_id uuid,
    id uuid DEFAULT gen_random_uuid(),
    actor text NOT NULL,
    kind text NOT NULL CHECK (kind IN ('ORDER','HEARING')),
    event_date date NOT NULL,
    reference varchar(1000) NOT NULL,
    recorded timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY(firm_id,matter_id,id),
    FOREIGN KEY(firm_id,matter_id) REFERENCES matter(firm_id,id)
);
GRANT SELECT, INSERT ON matter_note TO docket_app;
GRANT SELECT, INSERT, UPDATE(publisher,published,retired) ON rule_revision TO docket_app;
DO $$
DECLARE t text;
BEGIN
    FOREACH t IN ARRAY ARRAY['vendor','dispatch','dispatch_event','rule_revision','matter_note'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', t);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', t);
        EXECUTE format('CREATE POLICY tenant ON %I USING (firm_id=nullif(current_setting(''docket.firm'',true),'''')::uuid)',t);
    END LOOP;
END $$;
GRANT SELECT, INSERT, UPDATE(active) ON vendor TO docket_app;
GRANT SELECT, INSERT ON dispatch,dispatch_event TO docket_app;
