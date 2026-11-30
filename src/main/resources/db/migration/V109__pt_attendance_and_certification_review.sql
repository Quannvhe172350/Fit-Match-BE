ALTER TABLE training_sessions
    ADD COLUMN pt_attendance_status VARCHAR(20) NOT NULL DEFAULT 'UNRECORDED';

UPDATE training_sessions
SET pt_attendance_status = 'PRESENT'
WHERE pt_confirmed_at IS NOT NULL;

ALTER TABLE pt_certifications
    ADD COLUMN review_status VARCHAR(20) NOT NULL DEFAULT 'APPROVED';
