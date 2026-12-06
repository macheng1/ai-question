-- Additive only: existing progress, completion flags and credited time are preserved.
ALTER TABLE learning_clock
 ADD COLUMN video_key VARCHAR(80) NULL,
 ADD COLUMN video_carry_seconds DOUBLE NOT NULL DEFAULT 0;
