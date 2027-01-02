CREATE TABLE client_share (
    firm_id uuid,
    id uuid,
    matter_id uuid NOT NULL,
    document_id uuid NOT NULL,
    issuer text NOT NULL,
    recipient text NOT NULL CHECK (recipient<>issuer),
    purpose varchar(200) NOT NULL CHECK (length(trim(purpose))>0),
    hours int NOT NULL CHECK (hours BETWEEN 1 AND 168),
    created timestamptz NOT NULL DEFAULT clock_timestamp(),
    expires timestamptz NOT NULL,
    revoked timestamptz,
    response text CHECK (response IN ('CONFIRM','CORRECT')),
    comment varchar(500),
    responded timestamptz,
    reviewed_by text,
    reviewed_at timestamptz,
    PRIMARY KEY(firm_id,id),
    FOREIGN KEY(firm_id,matter_id,document_id) REFERENCES document_version(firm_id,matter_id,id)
);
CREATE INDEX client_inbox ON client_share(firm_id,recipient,expires) WHERE revoked IS NULL;
CREATE INDEX share_review ON client_share(firm_id,matter_id,created);
CREATE TABLE intake_request (
    firm_id uuid REFERENCES firm,
    id uuid,
    applicant text NOT NULL,
    category text NOT NULL CHECK (category IN ('NEW','FOLLOWUP')),
    summary varchar(400) NOT NULL,
    state text NOT NULL DEFAULT 'UNVERIFIED' CHECK (state IN ('UNVERIFIED','VERIFIED','DECLINED')),
    reviewer text CHECK (reviewer<>applicant),
    created timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY(firm_id,id)
);
CREATE TABLE portfolio (
    firm_id uuid,
    matter_id uuid,
    department varchar(60) NOT NULL,
    subject text,
    PRIMARY KEY(firm_id,matter_id,department,subject),
    FOREIGN KEY(firm_id,matter_id) REFERENCES matter(firm_id,id),
    FOREIGN KEY(firm_id,subject) REFERENCES membership(firm_id,subject) ON DELETE CASCADE
);
CREATE TABLE notice_job (
    firm_id uuid REFERENCES firm,
    id uuid DEFAULT gen_random_uuid(),
    recipient text NOT NULL,
    kind varchar(32) NOT NULL,
    source_id uuid NOT NULL,
    due timestamptz NOT NULL DEFAULT clock_timestamp(),
    attempts int NOT NULL DEFAULT 0 CHECK (attempts BETWEEN 0 AND 3),
    state text NOT NULL DEFAULT 'PENDING' CHECK (state IN ('PENDING','DONE','DEAD','CANCELLED')),
    PRIMARY KEY(firm_id,id),
    UNIQUE(firm_id,recipient,kind,source_id)
);
CREATE INDEX due_notice ON notice_job(firm_id,due,id) WHERE state='PENDING';
CREATE TABLE notification (
    firm_id uuid,
    id uuid,
    recipient text NOT NULL,
    kind varchar(32) NOT NULL,
    created timestamptz NOT NULL DEFAULT clock_timestamp(),
    read_at timestamptz,
    PRIMARY KEY(firm_id,id),
    FOREIGN KEY(firm_id,id) REFERENCES notice_job(firm_id,id)
);
CREATE INDEX personal_feed ON notification(firm_id,recipient,created DESC);
DO $$
DECLARE t text;
BEGIN
    FOREACH t IN ARRAY ARRAY['client_share','intake_request','portfolio','notice_job','notification'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY',t);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY',t);
        EXECUTE format('CREATE POLICY tenant ON %I USING (firm_id=nullif(current_setting(''docket.firm'',true),'''')::uuid)',t);
    END LOOP;
END $$;
GRANT SELECT,INSERT ON client_share,intake_request,portfolio,notice_job,notification TO docket_app;
GRANT UPDATE(revoked,response,comment,responded,reviewed_by,reviewed_at) ON client_share TO docket_app;
GRANT UPDATE(state,reviewer) ON intake_request TO docket_app;
GRANT DELETE ON portfolio TO docket_app;
GRANT UPDATE(state,due,attempts) ON notice_job TO docket_app;
GRANT UPDATE(read_at) ON notification TO docket_app;

CREATE FUNCTION portal_lifecycle() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_TABLE_NAME='assignment' THEN
        UPDATE client_share SET revoked=clock_timestamp()
        WHERE firm_id=OLD.firm_id AND matter_id=OLD.matter_id AND issuer=OLD.subject AND revoked IS NULL;
    ELSIF TG_TABLE_NAME='matter' THEN
        UPDATE client_share SET revoked=clock_timestamp()
        WHERE firm_id=NEW.firm_id AND matter_id=NEW.id AND revoked IS NULL;
    ELSIF TG_TABLE_NAME='packet' THEN
        INSERT INTO notice_job(firm_id,recipient,kind,source_id)
        SELECT NEW.firm_id,subject,'CORRECTION',NEW.id FROM assignment
        WHERE firm_id=NEW.firm_id AND matter_id=NEW.matter_id ON CONFLICT DO NOTHING;
    ELSIF TG_TABLE_NAME='dispatch' THEN
        INSERT INTO notice_job(firm_id,recipient,kind,source_id)
        VALUES(NEW.firm_id,NEW.recipient,'DELIVERY',NEW.id) ON CONFLICT DO NOTHING;
    ELSIF TG_TABLE_NAME='money_order' THEN
        INSERT INTO notice_job(firm_id,recipient,kind,source_id)
        VALUES(NEW.firm_id,NEW.requester,'FINANCE_'||NEW.state,NEW.id) ON CONFLICT DO NOTHING;
    END IF;
    RETURN NULL;
END $$;
CREATE TRIGGER disable_issuer AFTER DELETE ON assignment FOR EACH ROW EXECUTE FUNCTION portal_lifecycle();
CREATE TRIGGER disable_closed AFTER UPDATE OF status ON matter FOR EACH ROW
    WHEN (NEW.status='CLOSED') EXECUTE FUNCTION portal_lifecycle();
CREATE TRIGGER notify_return AFTER UPDATE OF stage ON packet FOR EACH ROW
    WHEN (NEW.stage='RETURNED') EXECUTE FUNCTION portal_lifecycle();
CREATE TRIGGER notify_dispatch AFTER INSERT ON dispatch FOR EACH ROW EXECUTE FUNCTION portal_lifecycle();
CREATE TRIGGER notify_finance AFTER UPDATE OF state ON money_order FOR EACH ROW EXECUTE FUNCTION portal_lifecycle();
