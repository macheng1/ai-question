ALTER TABLE pre_onboarding_callback_task
  ADD COLUMN failed_at TIMESTAMP(3) NULL,
  ADD COLUMN failure_notified_at TIMESTAMP(3) NULL,
  ADD INDEX idx_pre_onboarding_callback_failed(failed_at, status, failure_notified_at);

UPDATE pre_onboarding_callback_task
SET failed_at = COALESCE(failed_at, sent_at, created_at)
WHERE status = 'FAILED' AND retry_count >= 5 AND failed_at IS NULL;
