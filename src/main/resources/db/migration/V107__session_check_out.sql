ALTER TABLE training_sessions
    ADD COLUMN checked_out_at DATETIME(6) NULL,
    ADD COLUMN checked_out_by VARCHAR(255) NULL;
