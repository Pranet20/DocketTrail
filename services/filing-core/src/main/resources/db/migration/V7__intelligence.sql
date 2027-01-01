CREATE TABLE analysis (
    firm_id uuid,
    matter_id uuid,
    document_id uuid,
    model text,
    digest char(64) NOT NULL,
    result jsonb NOT NULL CHECK (jsonb_typeof(result->'pages')='array'),
    created timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY(firm_id,matter_id,document_id,model),
    FOREIGN KEY(firm_id,matter_id,document_id) REFERENCES document_version(firm_id,matter_id,id)
);
CREATE TABLE party_review (
    firm_id uuid,
    matter_id uuid,
    id uuid DEFAULT gen_random_uuid(),
    document_id uuid NOT NULL,
    model text,
    page int NOT NULL CHECK (page>0),
    decision text NOT NULL CHECK (decision IN ('ACCEPT','REJECT','MANUAL')),
    reviewer text NOT NULL,
    party_index int NOT NULL CHECK (party_index>=0),
    old_value text NOT NULL,
    new_value text NOT NULL,
    source_version bigint NOT NULL,
    field text NOT NULL,
    recorded timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY(firm_id,matter_id,id),
    FOREIGN KEY(firm_id,matter_id,document_id) REFERENCES document_version(firm_id,matter_id,id),
    FOREIGN KEY(firm_id,matter_id,document_id,model) REFERENCES analysis(firm_id,matter_id,document_id,model)
);
DO $$
DECLARE t text;
BEGIN
    FOREACH t IN ARRAY ARRAY['analysis','party_review'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY',t);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY',t);
        EXECUTE format('CREATE POLICY tenant ON %I USING (firm_id=nullif(current_setting(''docket.firm'',true),'''')::uuid)',t);
    END LOOP;
END $$;
GRANT SELECT,INSERT ON analysis,party_review TO docket_app;
