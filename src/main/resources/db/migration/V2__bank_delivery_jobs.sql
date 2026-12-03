CREATE TABLE bank_job (
    dataset_id varchar(100) PRIMARY KEY,
    manifest_hash char(64) NOT NULL,
    state varchar(12) NOT NULL CHECK (state IN ('FETCHING','RETRY','FAILED','DONE','CANCELLED')),
    attempts integer NOT NULL CHECK (attempts >= 0),
    owner uuid NOT NULL,
    next_at timestamptz NOT NULL,
    deadline timestamptz NOT NULL,
    detail varchar(160) NOT NULL
);
ALTER TABLE reconciliation_run ADD COLUMN strategy varchar(12) NOT NULL DEFAULT 'SEQUENTIAL';
ALTER TABLE reconciliation_run ADD COLUMN bank_source varchar(8) NOT NULL DEFAULT 'FILE';

CREATE TABLE bank_job_event (
    event_id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    dataset_id varchar(100) NOT NULL REFERENCES bank_job,
    at timestamptz NOT NULL DEFAULT clock_timestamp(),
    state varchar(12) NOT NULL,
    attempt integer NOT NULL,
    detail varchar(160) NOT NULL
);
CREATE INDEX bank_event_delivery ON bank_job_event(dataset_id,event_id DESC);
CREATE FUNCTION record_bank_transition() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    INSERT INTO bank_job_event(dataset_id,state,attempt,detail)
    VALUES (NEW.dataset_id,NEW.state,NEW.attempts,NEW.detail);
    RETURN NEW;
END
$$;
CREATE TRIGGER audit_bank_job AFTER INSERT OR UPDATE ON bank_job
    FOR EACH ROW EXECUTE FUNCTION record_bank_transition();
