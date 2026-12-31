CREATE TABLE firm (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    code varchar(32) UNIQUE NOT NULL CHECK (code ~ '^[a-z][a-z0-9-]{2,31}$'),
    name varchar(100) NOT NULL CHECK (length(trim(name)) >= 2),
    owner text NOT NULL,
    archived boolean NOT NULL DEFAULT false,
    version bigint NOT NULL DEFAULT 1 CHECK (version > 0),
    request_id uuid,
    original_name text NOT NULL,
    UNIQUE (owner, request_id)
);
CREATE INDEX firm_owner ON firm(owner, code);

CREATE TABLE membership (
    firm_id uuid NOT NULL REFERENCES firm,
    subject text NOT NULL,
    role text NOT NULL CHECK (role IN ('ADMIN','ADVOCATE','CLERK')),
    issuer text NOT NULL,
    expires timestamptz,
    id uuid UNIQUE NOT NULL,
    PRIMARY KEY (firm_id, subject)
);
CREATE INDEX member_directory ON membership(subject, firm_id) WHERE expires IS NULL;
GRANT SELECT, INSERT, UPDATE(name,archived,version) ON firm TO docket_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON membership TO docket_app;
