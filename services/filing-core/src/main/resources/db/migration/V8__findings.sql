CREATE TABLE filing_finding (
    firm_id uuid,
    matter_id uuid,
    packet_id uuid,
    ordinal int CHECK (ordinal BETWEEN 1 AND 20),
    category text NOT NULL CHECK (category IN ('INDEX','PARTY','DOCUMENT','OTHER')),
    page int NOT NULL CHECK (page>0),
    reason varchar(1000) NOT NULL,
    assignee text,
    PRIMARY KEY(firm_id,matter_id,packet_id,ordinal),
    FOREIGN KEY(firm_id,matter_id,packet_id) REFERENCES packet(firm_id,matter_id,id)
);
ALTER TABLE filing_finding ENABLE ROW LEVEL SECURITY;
ALTER TABLE filing_finding FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant ON filing_finding USING (firm_id=nullif(current_setting('docket.firm',true),'')::uuid);
GRANT SELECT,INSERT,UPDATE(assignee) ON filing_finding TO docket_app;
