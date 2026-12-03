CREATE INDEX ingestion_unresolved ON ingestion(state,updated_at)
    WHERE state IN ('WAITING','REJECTED');
CREATE TABLE bank_cooldown (
    singleton boolean PRIMARY KEY DEFAULT true CHECK (singleton),
    not_before timestamptz NOT NULL
);
