CREATE TABLE reconciliation_run (
    id uuid PRIMARY KEY,
    dataset_id varchar(100) NOT NULL UNIQUE,
    manifest_hash char(64) NOT NULL,
    merchant_id varchar(100) NOT NULL,
    business_date date NOT NULL,
    as_of timestamptz NOT NULL,
    completed_at timestamptz NOT NULL DEFAULT now(),
    manifest bytea NOT NULL,
    platform_csv bytea NOT NULL,
    bank_csv bytea NOT NULL,
    item_count integer NOT NULL CHECK (item_count >= 0)
);
CREATE INDEX run_recent ON reconciliation_run (completed_at DESC, id DESC);

CREATE TABLE reconciliation_item (
    run_id uuid NOT NULL REFERENCES reconciliation_run(id),
    transaction_id varchar(160) NOT NULL,
    classification varchar(32) NOT NULL,
    difference_minor numeric(40,0),
    late boolean NOT NULL,
    evidence text NOT NULL,
    PRIMARY KEY (run_id, transaction_id)
);
CREATE INDEX item_category ON reconciliation_item (run_id, classification, transaction_id);

CREATE TABLE ingestion (
    delivery varchar(100) PRIMARY KEY,
    state varchar(16) NOT NULL CHECK (state IN ('WAITING','REJECTED','COMPLETED')),
    detail varchar(200) NOT NULL,
    updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX intake_recent ON ingestion(updated_at DESC, delivery);
