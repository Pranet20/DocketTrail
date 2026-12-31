CREATE TABLE document_version (
    firm_id uuid NOT NULL,
    matter_id uuid NOT NULL,
    id uuid NOT NULL,
    filename varchar(45) NOT NULL,
    kind text NOT NULL,
    revision int NOT NULL CHECK (revision > 0),
    author text NOT NULL,
    digest char(64) NOT NULL,
    total int NOT NULL CHECK (total BETWEEN 1 AND 25000000),
    data bytea NOT NULL DEFAULT '',
    storage_key text,
    pages int,
    searchable boolean,
    search_text text,
    state text NOT NULL CHECK (state IN ('UPLOADING','QUARANTINED','REJECTED','READY')),
    PRIMARY KEY(firm_id,matter_id,id),
    UNIQUE(firm_id,matter_id,filename,revision),
    FOREIGN KEY(firm_id,matter_id) REFERENCES matter(firm_id,id)
);
CREATE INDEX doc_search ON document_version USING gin(to_tsvector('simple',search_text));
CREATE TABLE packet (
    firm_id uuid NOT NULL,
    matter_id uuid NOT NULL,
    id uuid NOT NULL,
    previous uuid,
    release text NOT NULL,
    manifest text NOT NULL,
    digest char(64) NOT NULL,
    pdf bytea NOT NULL,
    stage text NOT NULL CHECK (stage IN ('REVIEW','APPROVED','QUEUED','RECEIVED','RETURNED','REGISTERED','SUPERSEDED')),
    advocate text,
    review_note text,
    receipt text UNIQUE,
    reviewer text,
    defect text,
    defect_page int,
    resolution text,
    registration text UNIQUE,
    created timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY(firm_id,matter_id,id),
    FOREIGN KEY(firm_id,matter_id) REFERENCES matter(firm_id,id),
    FOREIGN KEY(firm_id,matter_id,previous) REFERENCES packet(firm_id,matter_id,id)
);
CREATE UNIQUE INDEX current_packet ON packet(firm_id,matter_id)
    WHERE stage NOT IN ('SUPERSEDED','RETURNED');
CREATE TABLE filing_outbox (
    firm_id uuid NOT NULL,
    matter_id uuid NOT NULL,
    packet_id uuid NOT NULL,
    consumed boolean NOT NULL DEFAULT false,
    PRIMARY KEY(firm_id,matter_id,packet_id),
    FOREIGN KEY(firm_id,matter_id,packet_id) REFERENCES packet(firm_id,matter_id,id)
);
DO $$
DECLARE t text;
BEGIN
    FOREACH t IN ARRAY ARRAY['document_version','packet','filing_outbox'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', t);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', t);
        EXECUTE format('CREATE POLICY tenant ON %I USING (firm_id=nullif(current_setting(''docket.firm'',true),'''')::uuid)',t);
    END LOOP;
END $$;
GRANT SELECT, INSERT, UPDATE(data,storage_key,pages,searchable,search_text,state) ON document_version TO docket_app;
GRANT SELECT, INSERT, UPDATE(stage,advocate,review_note,receipt,reviewer,defect,defect_page,registration) ON packet TO docket_app;
GRANT SELECT, INSERT, UPDATE(consumed) ON filing_outbox TO docket_app;
