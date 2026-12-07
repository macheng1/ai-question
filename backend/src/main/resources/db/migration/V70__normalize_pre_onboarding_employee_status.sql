-- 第三方待入职导入人员统一按启用员工处理。
-- 待入职业务身份仍通过 data_source、批次和外部身份表识别。
UPDATE organization_employee
SET status = 'ACTIVE'
WHERE status = 'PRE_ONBOARDING'
  AND data_source = 'THIRD_PARTY';
