CREATE TABLE maintenance_employee_delete_archive (
  operation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  table_name VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  batch_no INT NOT NULL,
  rows_json JSON NOT NULL,
  PRIMARY KEY (operation_id, table_name, batch_no),
  FOREIGN KEY (operation_id) REFERENCES maintenance_operation(id)
);
