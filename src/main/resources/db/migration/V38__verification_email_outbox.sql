CREATE TABLE verification_email_outbox (
    id uuid PRIMARY KEY,
    user_id uuid NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    sealed_payload bytea,
    next_attempt_at timestamptz NOT NULL,
    expires_at timestamptz NOT NULL,
    attempts integer NOT NULL DEFAULT 0 CHECK (attempts BETWEEN 0 AND 8),
    status varchar(12) NOT NULL DEFAULT 'PENDING'
        CHECK (status IN ('PENDING', 'ACCEPTED', 'EXPIRED', 'FAILED')),
    finished_at timestamptz,
    CHECK ((status = 'PENDING') = (sealed_payload IS NOT NULL)),
    CHECK ((status = 'PENDING') = (finished_at IS NULL))
);

CREATE INDEX verification_email_outbox_due ON verification_email_outbox(next_attempt_at) WHERE status = 'PENDING';
CREATE INDEX verification_email_outbox_finished ON verification_email_outbox(finished_at)
    WHERE finished_at IS NOT NULL;
