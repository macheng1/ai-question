ALTER TABLE organization_employee
  MODIFY COLUMN status VARCHAR(30) NOT NULL DEFAULT 'ACTIVE';

CREATE TABLE pre_onboarding_batch (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  enterprise_id BIGINT NOT NULL,
  source_system VARCHAR(50) NOT NULL,
  batch_code VARCHAR(30) NOT NULL,
  total_count INT NOT NULL DEFAULT 0,
  created_count INT NOT NULL DEFAULT 0,
  updated_count INT NOT NULL DEFAULT 0,
  failed_count INT NOT NULL DEFAULT 0,
  status VARCHAR(20) NOT NULL DEFAULT 'PROCESSING',
  created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  completed_at TIMESTAMP(3) NULL,
  UNIQUE KEY uk_pre_onboarding_batch_code(enterprise_id, batch_code),
  INDEX idx_pre_onboarding_batch_source(enterprise_id, source_system, created_at)
);

CREATE TABLE pre_onboarding_batch_item (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  batch_id BIGINT NOT NULL,
  employee_id BIGINT NULL,
  external_user_id VARCHAR(191) NULL,
  name VARCHAR(100) NOT NULL,
  phone VARCHAR(50) NOT NULL,
  result VARCHAR(20) NOT NULL,
  error_code VARCHAR(50) NULL,
  error_message VARCHAR(500) NULL,
  created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  INDEX idx_pre_onboarding_item_batch(batch_id),
  INDEX idx_pre_onboarding_item_employee(employee_id),
  CONSTRAINT fk_pre_onboarding_item_batch FOREIGN KEY(batch_id) REFERENCES pre_onboarding_batch(id) ON DELETE CASCADE
);

CREATE TABLE pre_onboarding_callback_task (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  enterprise_id BIGINT NOT NULL,
  employee_id BIGINT NOT NULL,
  batch_code VARCHAR(30) NOT NULL,
  request_id VARCHAR(100) NOT NULL,
  result VARCHAR(10) NOT NULL,
  payload_json JSON NOT NULL,
  status VARCHAR(20) NOT NULL DEFAULT 'PENDING',
  retry_count INT NOT NULL DEFAULT 0,
  next_retry_at TIMESTAMP(3) NULL,
  last_http_status INT NULL,
  last_error VARCHAR(1000) NULL,
  created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  sent_at TIMESTAMP(3) NULL,
  UNIQUE KEY uk_pre_onboarding_callback_request(request_id),
  UNIQUE KEY uk_pre_onboarding_callback_employee(employee_id),
  CONSTRAINT chk_pre_onboarding_callback_result CHECK (result IN ('PASS','FAIL')),
  INDEX idx_pre_onboarding_callback_retry(status, next_retry_at)
);
