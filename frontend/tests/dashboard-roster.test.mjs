import test from "node:test";
import assert from "node:assert/strict";
import { notificationSummary, rosterScope, selectedLearnerCount } from "../features/dashboard/roster.ts";

test("failed exams use their own mail list independently of overall completion", () => {
  assert.equal(rosterScope({ tab: "failedExams", status: "ALL" }), "failedExams");
  assert.equal(rosterScope({ tab: "failedExams", status: "COMPLETED" }), "failedExams");
  assert.equal(rosterScope({ tab: "incomplete", status: "ALL" }), "incomplete");
  assert.equal(rosterScope({ tab: "learners", status: "OVERDUE" }), "overdue");
  assert.equal(rosterScope({ tab: "learners", status: "ALL" }), undefined);
  assert.equal(rosterScope({ tab: "exams", status: "ALL" }), undefined);
  assert.equal(rosterScope({ tab: "logs", status: "ALL" }), undefined);
});

test("multiple failed exams count once per learner when notifying or forwarding", () => {
  assert.equal(selectedLearnerCount(["5-18", "6-18", "5-19"]), 2);
  assert.equal(selectedLearnerCount([]), 0);
});

test("unpublished results are counted per record, separately from delivery problems", () => {
  const success = { sent: 1, missingEmail: 0, failed: 0, unknown: 0 };
  assert.equal(notificationSummary(success).level, "success");
  assert.deepEqual(notificationSummary({ ...success, sent: 0, skippedUnpublished: 2 }), {
    level: "warning", message: "已通知 0 人，已跳过 2 条成绩未公布的记录",
  });
  const mixed = notificationSummary({ ...success, missingEmail: 1, unknown: 1, skippedUnpublished: 3 });
  assert.equal(mixed.level, "warning");
  assert.match(mixed.message, /已通知 1 人.*缺少有效邮箱 1 人.*结果待确认 1 人.*跳过 3 条/);
});
