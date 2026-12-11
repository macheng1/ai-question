-- Query-path indexes for the high-volume tenant, learning and integration flows.
-- Keep equality/tenant predicates before ordering or range columns.

-- Management and dashboard lists: tenant scoping, publication filtering and newest-first ordering.
CREATE INDEX idx_training_owner_publication_id
  ON training(created_by, publication_status, id);
CREATE INDEX idx_assessment_task_owner_managed_id
  ON assessment_task(created_by, training_managed, id);
CREATE INDEX idx_employee_owner_status_id
  ON organization_employee(created_by, status, id);
CREATE INDEX idx_department_owner_status_name
  ON organization_department(created_by, status, name);

-- Dashboard audience filters and invitation-date existence checks.
CREATE INDEX idx_training_audience_training_department_employee
  ON training_audience(training_id, department_id, employee_id);

-- Task/status scans that order or page by attempt identity. The existing review-queue
-- index remains responsible for submitted_at ranges.
CREATE INDEX idx_attempt_task_status_id
  ON assessment_attempt(task_id, status, id);

-- Resource lists and progress writes/readbacks are keyed by their parent/session.
CREATE INDEX idx_training_video_training_sort
  ON training_video(training_id, sort_order, id);
CREATE INDEX idx_training_material_training_sort
  ON training_material(training_id, sort_order, id);

-- Runtime question selection filters by bank, type and enabled status.
CREATE INDEX idx_question_item_bank_type_status
  ON question_item(bank_id, question_type, status, id);

-- Failed callback operations are queried by tenant and by notification scan state.
CREATE INDEX idx_callback_failed_enterprise_status_time
  ON pre_onboarding_callback_task(enterprise_id, status, failed_at, id);
CREATE INDEX idx_callback_failed_notification_scan
  ON pre_onboarding_callback_task(status, retry_count, failure_notified_at, failed_at, id);
