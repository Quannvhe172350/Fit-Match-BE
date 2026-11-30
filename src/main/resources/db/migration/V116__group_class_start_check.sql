ALTER TABLE group_classes
    ADD COLUMN start_checked_at DATETIME(6) NULL,
    ADD INDEX idx_group_class_start_check (start_checked_at, class_date, start_time);

-- Classes that started before activation keep their previous outcome.
UPDATE group_classes
SET start_checked_at = TIMESTAMP(class_date, start_time)
WHERE TIMESTAMP(class_date, start_time) <= UTC_TIMESTAMP() + INTERVAL 7 HOUR;
