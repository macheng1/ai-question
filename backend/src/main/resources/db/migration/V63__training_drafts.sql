ALTER TABLE training
 ADD COLUMN publication_status VARCHAR(16) NOT NULL DEFAULT 'PUBLISHED',
 ADD COLUMN draft_json JSON NULL,
 ADD COLUMN draft_request_key VARCHAR(64) NULL,
 ADD UNIQUE KEY uk_training_draft_request(created_by,draft_request_key);
