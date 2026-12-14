CREATE TABLE training_mail_job (
  owner_id BIGINT NOT NULL,
  job_id CHAR(36) NOT NULL,
  trace_id VARCHAR(128) NOT NULL,
  origin VARCHAR(512) NOT NULL,
  payload MEDIUMTEXT,
  request_key CHAR(64) NOT NULL,
  active_key CHAR(64),
  state VARCHAR(16) NOT NULL,
  outcome MEDIUMTEXT,
  created_ms BIGINT NOT NULL,
  updated_ms BIGINT NOT NULL,
  PRIMARY KEY (owner_id, job_id),
  UNIQUE KEY uq_mail_active (owner_id, active_key),
  INDEX ix_mail_queue (state, created_ms),
  INDEX ix_mail_expiry (state, updated_ms)
);
