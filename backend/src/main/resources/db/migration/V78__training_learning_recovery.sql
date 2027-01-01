-- Historical learning time is tied to the original session, not to the lifetime of a video.
-- A NULL amount is an audited status-only recovery, never a guessed duration.
CREATE TABLE training_recovery_credit (
  training_id BIGINT NOT NULL,
  employee_id BIGINT NOT NULL,
  session_id BIGINT NOT NULL,
  old_video_id BIGINT NOT NULL,
  current_video_id BIGINT NOT NULL,
  studied_seconds DOUBLE NULL,
  operation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  PRIMARY KEY (training_id, employee_id, session_id, old_video_id),
  INDEX idx_recovery_session (session_id, employee_id),
  INDEX idx_recovery_operation (operation_id)
);
