ALTER TABLE verification_email_outbox ADD COLUMN created_at timestamptz NOT NULL DEFAULT now();
CREATE INDEX verification_email_outbox_pending_age
    ON verification_email_outbox(created_at) WHERE status = 'PENDING';
