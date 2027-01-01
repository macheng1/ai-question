import test from "node:test";
import assert from "node:assert/strict";
import { checkEffectiveDatePreview, parseEffectiveDateList } from "../features/maintenance/effectiveDateInput.ts";

const first = { name: "测试甲", phone: "10000000001", effectiveDate: "2028-02-29" };
const another = { name: "测试乙", phone: "10000000002", effectiveDate: "2027-01-01" };

test("Excel 保留各行自己的日期，兼容可选表头、空行、回车和常见日期格式", () => {
  const text = "姓名\t手机号\t预计入职时间\r\n测试甲\t10000000001\t2028/2/29\n\n 测试乙 \t10000000002\t2027-1-1\r\n";
  assert.deepEqual(parseEffectiveDateList(text), [first, another]);
  assert.deepEqual(parseEffectiveDateList("测试乙,10000000002,2027-01-01"), [another]);
});

test("UTF-8 CSV 解析 BOM、引号及姓名中的逗号，重复记录留给服务端判定", () => {
  const row = '"测试,""甲""","10000000001","2028-02-29"';
  const expected = { ...first, name: '测试,"甲"' };
  assert.deepEqual(parseEffectiveDateList(`\uFEFF"姓名","手机号码","预计入职日期"\n${row}\n${row}`), [expected, expected]);
});

test("拒绝错误行、错误日期、缺失和超限名单，不截断后静默提交", () => {
  const row = "测试乙,10000000002,2027-01-01\n";
  for (const line of ["甲,10000000001,2027-02-29", "甲,10000000001,2027/01-02", "甲,10000000001,",
    "甲,,2027-01-01", ",10000000001,2027-01-01", "甲,10000000001", "甲,10000000001,2027-01-01,乙",
    '"甲,10000000001,2027-01-01', '甲,1000""0000001,2027-01-01']) {
    assert.throws(() => parseEffectiveDateList(row + line), /第 2 行/);
  }
  assert.throws(() => parseEffectiveDateList("姓名,手机号,预计入职时间\n"), /至少/);
  assert.equal(parseEffectiveDateList(row.repeat(100)).length, 100);
  assert.throws(() => parseEffectiveDateList(row.repeat(101)), /最多/);
});

test("补录预览逐人校验，禁止换人、日期不一致、重复写入或覆盖已有值", () => {
  const entry = (person, id) => ({ name: person.name, phoneTail: person.phone.slice(-4),
    effectiveDate: person.effectiveDate, employeeId: id, status: "READY", currentDate: null });
  const rows = [entry(first, 17), entry(another, 18)];
  const data = { id: "test", ready: 2, skipped: 0, rows, expiresAt: Date.now() + 50000 };
  const check = overrides => checkEffectiveDatePreview([first, another], { ...data, ...overrides });
  assert.doesNotThrow(() => check({}));
  for (const bad of [{ id: null }, { skipped: 1 }, { ready: 1 }, { rows: [...rows].reverse() }, { rows: [rows[1]] }])
    assert.throws(() => check(bad));
  for (const bad of [{ employeeId: 17 }, { effectiveDate: first.effectiveDate }, { phoneTail: "5555" },
    { currentDate: "2027-01-02" }, { name: "测试丙" }, { status: "OTHER" }])
    assert.throws(() => check({ rows: [rows[0], { ...rows[1], ...bad }] }));
  for (const status of ["MISMATCH", "MISSING", "EXISTS", "DUPLICATE"]) {
    const skipped = { ...rows[1], status, currentDate: status === "EXISTS" ? "2027-01-02" : null };
    assert.doesNotThrow(() => check({ rows: [rows[0], skipped], ready: 1, skipped: 1 }));
  }
});
