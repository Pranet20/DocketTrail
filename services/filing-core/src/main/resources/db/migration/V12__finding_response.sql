ALTER TABLE filing_finding
    ADD COLUMN reference uuid NOT NULL DEFAULT gen_random_uuid(),
    ADD COLUMN response varchar(1000),
    ADD COLUMN responder text,
    ADD UNIQUE (firm_id,reference);
GRANT UPDATE(response,responder) ON filing_finding TO docket_app;
