-- Only a fallback for employees without a dated, successful HR push.
ALTER TABLE organization_employee ADD COLUMN manual_effective_date DATE NULL;

-- The approved plan contains IDs, dates and a snapshot check, not the uploaded roster.
CREATE TABLE employee_effective_date_backfill (
  id CHAR(36) PRIMARY KEY,
  owner_id BIGINT NOT NULL,
  plan_json TEXT NOT NULL,
  skipped_count INT NOT NULL,
  expires_at BIGINT NOT NULL,
  applied_at TIMESTAMP(3) NULL,
  created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  INDEX idx_effective_date_owner (owner_id, applied_at, expires_at)
);
