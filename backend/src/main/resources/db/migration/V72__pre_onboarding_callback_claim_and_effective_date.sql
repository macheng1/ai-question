ALTER TABLE pre_onboarding_batch_item
  ADD COLUMN effective_date DATE NULL AFTER phone;

ALTER TABLE pre_onboarding_batch
  ADD COLUMN unchanged_count INT NOT NULL DEFAULT 0 AFTER updated_count;

ALTER TABLE pre_onboarding_callback_task
  ADD COLUMN claim_token VARCHAR(36) NULL AFTER status,
  ADD COLUMN claimed_at TIMESTAMP(3) NULL AFTER claim_token,
  ADD INDEX idx_pre_onboarding_callback_claim(status, claimed_at);
