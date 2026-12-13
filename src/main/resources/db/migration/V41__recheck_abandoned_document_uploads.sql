ALTER TABLE document_upload_recovery
    ADD COLUMN created_at timestamptz NOT NULL DEFAULT now(),
    ADD COLUMN first_cleaned_at timestamptz;
