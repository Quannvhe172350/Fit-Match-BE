ALTER TABLE ticket_types ADD COLUMN single_slot_required BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE tickets ADD COLUMN single_slot_required BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE group_classes ADD COLUMN deleted BOOLEAN NOT NULL DEFAULT FALSE;

ALTER TABLE disputes
    ADD COLUMN gym_evidence_requested_at DATETIME NULL,
    ADD COLUMN gym_evidence_request_note VARCHAR(500) NULL,
    ADD COLUMN gym_evidence_submitted_at DATETIME NULL;

ALTER TABLE training_sessions
    ADD COLUMN attendance_qr_hash VARCHAR(64) NULL,
    ADD COLUMN attendance_qr_expires_at DATETIME NULL;
