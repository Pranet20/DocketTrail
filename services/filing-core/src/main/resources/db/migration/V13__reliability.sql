CREATE INDEX document_job ON document_version(firm_id,id);
CREATE INDEX packet_job ON packet(firm_id,id);
CREATE INDEX assigned_findings ON filing_finding(firm_id,assignee,packet_id);
CREATE INDEX open_intake ON intake_request(firm_id,created) WHERE state='UNVERIFIED';
CREATE INDEX applicant_history ON intake_request(firm_id,applicant);
CREATE INDEX inbox_priority ON notification(firm_id,recipient,read_at NULLS FIRST,created DESC);
CREATE TABLE isolated_signal (
    topic text,
    partition_id int,
    position_id bigint,
    event_id uuid,
    failures int NOT NULL CHECK (failures BETWEEN 1 AND 5),
    isolated_at timestamptz,
    replayed_at timestamptz,
    PRIMARY KEY(topic,partition_id,position_id)
);
GRANT SELECT,INSERT,UPDATE(failures,isolated_at) ON isolated_signal TO docket_app;
DO $$ BEGIN
    IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname='docket_operator') THEN
        CREATE ROLE docket_operator NOLOGIN;
    END IF;
END $$;
GRANT SELECT ON isolated_signal,signal_outbox,signal_receipt TO docket_operator;
GRANT UPDATE(replayed_at) ON isolated_signal TO docket_operator;
GRANT INSERT ON signal_receipt TO docket_operator;
CREATE TABLE replay_log (
    event_id uuid NOT NULL,
    operator_name text NOT NULL DEFAULT session_user,
    recorded_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
GRANT INSERT(event_id) ON replay_log TO docket_operator;
