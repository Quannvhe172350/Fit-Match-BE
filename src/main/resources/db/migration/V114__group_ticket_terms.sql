ALTER TABLE group_classes
    ADD COLUMN min_participants INT NOT NULL DEFAULT 1,
    ADD CONSTRAINT ck_group_participant_range CHECK (min_participants BETWEEN 1 AND capacity);
