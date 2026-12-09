CREATE TABLE maintenance_employee_restore (
  operation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  employee_id BIGINT NOT NULL,
  restored_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (operation_id, employee_id),
  FOREIGN KEY (operation_id) REFERENCES maintenance_operation(id)
);
