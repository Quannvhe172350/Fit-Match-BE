ALTER TABLE session_pt_addons ADD COLUMN extra_hours INT NOT NULL DEFAULT 0;
ALTER TABLE training_sessions ADD COLUMN paid_pt_duration_minutes INT NULL;
