CREATE TABLE maintenance_operation (
 id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
 owner_id BIGINT NOT NULL,
 selection_json JSON NOT NULL,
 snapshot_hash CHAR(64) NOT NULL,
 preview_json JSON NOT NULL,
 status VARCHAR(16) NOT NULL DEFAULT 'PREVIEW',
 expires_at BIGINT NOT NULL,
 created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
 completed_at TIMESTAMP(3) NULL,
 KEY idx_maintenance_owner_time(owner_id,created_at)
);
