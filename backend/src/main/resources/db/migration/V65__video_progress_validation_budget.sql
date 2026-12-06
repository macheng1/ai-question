-- NULL requires a zero-advance synchronization before an unfinished video can advance.
-- Existing study time, saved position and completion records are intentionally unchanged.
ALTER TABLE candidate_video_progress ADD COLUMN validation_balance DOUBLE NULL;
