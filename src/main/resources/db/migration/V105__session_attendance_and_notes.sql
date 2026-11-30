ALTER TABLE training_sessions
    ADD COLUMN attendance_status VARCHAR(20) NOT NULL DEFAULT 'UNRECORDED',
    ADD COLUMN attendance_recorded_at DATETIME(6) NULL,
    ADD COLUMN attendance_recorded_by VARCHAR(255) NULL,
    ADD COLUMN attendance_reason VARCHAR(500) NULL,
    ADD COLUMN customer_note VARCHAR(2000) NULL,
    ADD COLUMN pt_note VARCHAR(2000) NULL;

UPDATE training_sessions
SET attendance_status = 'PRESENT', attendance_recorded_at = checked_in_at,
    attendance_reason = 'Existing customer check-in'
WHERE checked_in_at IS NOT NULL;
