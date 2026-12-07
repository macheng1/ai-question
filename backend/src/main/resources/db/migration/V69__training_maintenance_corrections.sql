CREATE TABLE training_correction (
 id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
 owner_id BIGINT NOT NULL,
 training_id BIGINT NOT NULL,
 training_name VARCHAR(160) NOT NULL,
 training_version INT NOT NULL,
 kind VARCHAR(12) NOT NULL,
 reason VARCHAR(300) NOT NULL,
 request_json JSON NOT NULL,
 impact_json JSON NOT NULL,
 result_json JSON NULL,
 expires_at BIGINT NOT NULL,
 applied_at TIMESTAMP(3) NULL,
 INDEX idx_training_correction_history (owner_id,training_id,applied_at)
);
