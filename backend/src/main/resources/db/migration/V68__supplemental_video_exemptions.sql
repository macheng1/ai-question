CREATE TABLE training_video_exemption (
  video_id BIGINT NOT NULL,
  employee_id BIGINT NOT NULL,
  PRIMARY KEY (video_id, employee_id),
  INDEX idx_video_exemption_employee (employee_id, video_id),
  FOREIGN KEY (video_id) REFERENCES training_video(id) ON DELETE CASCADE,
  FOREIGN KEY (employee_id) REFERENCES organization_employee(id) ON DELETE CASCADE
);
