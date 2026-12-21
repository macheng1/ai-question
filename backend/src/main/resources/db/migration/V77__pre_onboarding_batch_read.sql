CREATE TABLE pre_onboarding_batch_read (
  enterprise_id BIGINT NOT NULL,
  admin_id BIGINT NOT NULL,
  batch_id BIGINT NOT NULL,
  read_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (enterprise_id, admin_id, batch_id),
  CONSTRAINT fk_pre_onboarding_read_batch FOREIGN KEY (batch_id) REFERENCES pre_onboarding_batch(id) ON DELETE CASCADE
);

CREATE INDEX idx_pre_onboarding_batch_notice ON pre_onboarding_batch (enterprise_id, created_at, id, status);

-- 当前管理员账号 ID 即企业 ID。上线前已结束的批次保留在列表中，默认已读。
INSERT INTO pre_onboarding_batch_read (enterprise_id, admin_id, batch_id)
SELECT enterprise_id, enterprise_id, id FROM pre_onboarding_batch
WHERE status IN ('COMPLETED', 'PARTIAL', 'FAILED');
