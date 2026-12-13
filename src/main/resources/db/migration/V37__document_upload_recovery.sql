CREATE TABLE document_upload_recovery (
    storage_key varchar(255) PRIMARY KEY,
    next_attempt_at timestamptz NOT NULL,
    attempts integer NOT NULL DEFAULT 0 CHECK (attempts BETWEEN 0 AND 16)
);

CREATE INDEX document_upload_recovery_due ON document_upload_recovery (next_attempt_at);
