CREATE TABLE invoice (
    firm_id uuid,
    id uuid DEFAULT gen_random_uuid(),
    matter_id uuid NOT NULL,
    packet_id uuid NOT NULL,
    base bigint NOT NULL CHECK (base BETWEEN 0 AND 1000000000),
    pages int NOT NULL CHECK (pages BETWEEN 1 AND 20000),
    rate bigint NOT NULL CHECK (rate BETWEEN 0 AND 1000000),
    total bigint GENERATED ALWAYS AS (base+pages*rate) STORED,
    issued timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY(firm_id,id),
    UNIQUE(firm_id,matter_id,packet_id),
    FOREIGN KEY(firm_id,matter_id,packet_id) REFERENCES packet(firm_id,matter_id,id)
);
CREATE TABLE money_order (
    firm_id uuid,
    id uuid,
    invoice_id uuid NOT NULL,
    kind text NOT NULL CHECK (kind IN ('PAY','REFUND','WAIVER')),
    component text NOT NULL CHECK (component IN ('BASE','PAGES','TOTAL')),
    amount bigint NOT NULL CHECK (amount>0),
    requester text NOT NULL,
    reviewer text CHECK (reviewer<>requester),
    state text NOT NULL CHECK (state IN ('PENDING','APPROVED','UNKNOWN','SETTLED','DECLINED','FAILED')),
    created timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY(firm_id,id),
    FOREIGN KEY(firm_id,invoice_id) REFERENCES invoice(firm_id,id),
    CHECK ((kind='REFUND')=(component<>'TOTAL'))
);
CREATE UNIQUE INDEX one_payment ON money_order(firm_id,invoice_id)
    WHERE kind<>'REFUND' AND state NOT IN ('DECLINED','FAILED');
CREATE INDEX refund_lookup ON money_order(firm_id,invoice_id,component);
CREATE TABLE money_event (
    firm_id uuid,
    id uuid,
    order_id uuid NOT NULL,
    actor text NOT NULL,
    outcome text NOT NULL,
    reference varchar(100) NOT NULL,
    currency varchar(8) NOT NULL,
    reported bigint NOT NULL,
    result text NOT NULL,
    recorded timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY(firm_id,id),
    FOREIGN KEY(firm_id,order_id) REFERENCES money_order(firm_id,id)
);
CREATE UNIQUE INDEX final_reference ON money_event(firm_id,reference) WHERE result IN ('SETTLED','FAILED');
CREATE UNIQUE INDEX one_final ON money_event(firm_id,order_id) WHERE result IN ('SETTLED','FAILED');
CREATE TABLE journal (
    firm_id uuid,
    order_id uuid,
    debit text NOT NULL CHECK (debit IN ('CASH','CLIENT_FUNDS')),
    credit text NOT NULL CHECK (credit IN ('CASH','CLIENT_FUNDS') AND debit<>credit),
    paise bigint NOT NULL CHECK (paise>0),
    posted timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY(firm_id,order_id),
    FOREIGN KEY(firm_id,order_id) REFERENCES money_order(firm_id,id)
);
CREATE TABLE job_ticket (
    firm_id uuid,
    job uuid,
    revision int,
    category text NOT NULL CHECK (category IN ('ACCESS','INVENTORY','DELIVERY')),
    resolved boolean NOT NULL DEFAULT false,
    PRIMARY KEY(firm_id,job,revision),
    FOREIGN KEY(firm_id,job,revision) REFERENCES dispatch_event(firm_id,job,revision)
);
CREATE TABLE delivery_proof (
    firm_id uuid,
    job uuid,
    revision int,
    digest char(64) NOT NULL,
    pdf bytea NOT NULL CHECK (octet_length(pdf) BETWEEN 1 AND 1000000),
    PRIMARY KEY(firm_id,job,revision),
    FOREIGN KEY(firm_id,job,revision) REFERENCES dispatch_event(firm_id,job,revision)
);
DO $$
DECLARE t text;
BEGIN
    FOREACH t IN ARRAY ARRAY['invoice','money_order','money_event','journal','job_ticket','delivery_proof'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY',t);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY',t);
        EXECUTE format('CREATE POLICY tenant ON %I USING (firm_id=nullif(current_setting(''docket.firm'',true),'''')::uuid)',t);
    END LOOP;
END $$;
GRANT SELECT,INSERT ON invoice,money_event,journal,money_order,job_ticket,delivery_proof TO docket_app;
GRANT UPDATE(state,reviewer) ON money_order TO docket_app;
GRANT UPDATE(resolved) ON job_ticket TO docket_app;
GRANT SELECT ON audit_event TO docket_app;
ALTER TABLE dispatch_event ADD COLUMN remaining varchar(500);
