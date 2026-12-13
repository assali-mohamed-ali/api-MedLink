CREATE TABLE patient_provisioning_operations (
    id uuid PRIMARY KEY,
    address_key varchar(64) NOT NULL,
    user_id uuid,
    state varchar(20) NOT NULL CHECK (state IN ('CREATING', 'FINALIZING', 'CLEANING', 'COMPLETE', 'CLEANED', 'FAILED')),
    attempts integer NOT NULL DEFAULT 0 CHECK (attempts BETWEEN 0 AND 8),
    created_at timestamptz NOT NULL DEFAULT now(),
    next_attempt_at timestamptz NOT NULL,
    finished_at timestamptz,
    outcome varchar(40),
    CHECK (state NOT IN ('FINALIZING', 'CLEANING') OR user_id IS NOT NULL),
    CHECK ((state IN ('CREATING', 'FINALIZING', 'CLEANING')) = (finished_at IS NULL))
);

CREATE UNIQUE INDEX patient_provisioning_active_address ON patient_provisioning_operations(address_key)
    WHERE state IN ('CREATING', 'FINALIZING', 'CLEANING');
CREATE INDEX patient_provisioning_due ON patient_provisioning_operations(next_attempt_at)
    WHERE state IN ('CREATING', 'FINALIZING', 'CLEANING');
