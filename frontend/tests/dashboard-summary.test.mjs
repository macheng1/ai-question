import test from "node:test";
import assert from "node:assert/strict";
import { dashboardTabs, activePanel, tabForView, panelTarget, metricCounts, viewForScope, learnerDetail } from "../features/dashboard/navigation.ts";
import { rosterScope, pendingStatusFilter, rowKeys, selectedLearnerCount, selectedSummaryIds, toggleKeys, toggleRowKeys } from "../features/dashboard/roster.ts";

test("completion rate opens completed assignments in its own view, retaining the applied filters", () => {
  const filters = { effectiveStart: "2026-12-01", effectiveEnd: "2026-12-31", start: "2026-11-01",
    end: "2026-12-29", trainingId: 22, departmentId: 7, employeeId: 18, category: "入职" };
  const list = Object.freeze({ ...filters, tab: "people", status: "IN_PROGRESS", page: 3, pageSize: 20 });
  const card = learnerDetail(list, { kind: "completionRate" });
  assert.deepEqual(card.query, { ...filters, tab: "learners", status: "COMPLETED", page: 1, pageSize: 20 });
  assert.equal(card.target.kind, "completionRate");
  const chart = learnerDetail(list, { kind: "learners", status: "COMPLETED" });
  assert.deepEqual(chart.query, card.query);
  assert.equal(chart.target.kind, "learners");
});

test("training, department and learner dialogs keep their own scope and status", () => {
  const list = { tab: "pendingPeople", page: 2, pageSize: 10, status: "NOT_STARTED", departmentId: 7 };
  const base = { ...list, tab: "learners", page: 1, status: "ALL" };
  assert.deepEqual(learnerDetail(list, { kind: "learners", trainingId: 22, status: "PENDING" }).query,
    { ...base, trainingId: 22, status: "PENDING" });
  assert.deepEqual(learnerDetail(list, { kind: "learners", departmentId: 8, status: "ALL" }).query,
    { ...base, departmentId: 8 });
  assert.deepEqual(learnerDetail(list, { kind: "learnerLog", employeeId: 18, name: "甲" }).query,
    { ...base, employeeId: 18 });
});

test("four panels retain independent queries, including hours and logs", () => {
  assert.deepEqual(dashboardTabs.map(tab => tab.key), ["overview", "logs"]);
  for (const panel of ["trainings", "people", "pendingPeople", "failedExams"]) {
    assert.equal(activePanel(panel), panel);
    assert.equal(tabForView(panel), panel);
  }
  assert.equal(activePanel("incomplete"), "pendingPeople");
  assert.equal(tabForView("incomplete"), "incomplete");
  assert.equal(tabForView("hours"), "trainings");
  assert.equal(tabForView("logs"), "logs");
  assert.equal(activePanel("overview"), undefined);
  assert.equal(activePanel("hours"), undefined);
});

test("the same name never merges two employees, selected exports use IDs", () => {
  const keys = [{employeeId: 1, name:"A"}, {employeeId: 2, name:"A"}].flatMap(row => rowKeys("people", row));
  assert.deepEqual(selectedSummaryIds("people", keys), [1,2]);
  assert.equal(rosterScope({tab:"people"}), undefined);
  assert.deepEqual(rowKeys("trainings", {id: 44}), ["44"]);
  assert.deepEqual(selectedSummaryIds("trainings", ["44", "65"]), [44,65]);
});

test("selecting a pending employee includes only outstanding assignment keys, Excel exports one row per learner", () => {
  const a = rowKeys("pendingPeople", {employeeId: 18, assigned: 3, completed: 1, pendingTrainingIds: [5, 9]});
  const b = rowKeys("pendingPeople", {employeeId: 19, pendingTrainingIds: [5]});
  const selected = toggleKeys(toggleKeys([], a, true), b, true);
  assert.deepEqual(selected, ["5-18", "9-18", "5-19"]);
  assert.deepEqual(toggleKeys(selected, a, true), selected);
  assert.equal(rosterScope({tab: "pendingPeople", status: "IN_PROGRESS"}), "incomplete");
  assert.equal(selectedLearnerCount(selected), 2);
  assert.deepEqual(selectedSummaryIds("pendingPeople", selected), [18, 19]);
  assert.deepEqual(toggleKeys(selected, a, false), b);
  assert.deepEqual(rowKeys("pendingPeople", {employeeId: 19}), []);
  assert.deepEqual(rowKeys("failedExams", {employeeId: 18, trainingId: 5}), ["5-18"]);
});

test("deselecting a pending learner after paging removes stale assignments from mail and Excel", () => {
  const tab = "pendingPeople";
  const selected = toggleRowKeys(tab, ["5-118"], { employeeId: 18, pendingTrainingIds: [5, 9] }, true);
  // Training 5 was completed while the administrator viewed another page.
  const remaining = toggleRowKeys(tab, selected, { employeeId: 18, pendingTrainingIds: [9] }, false);
  assert.deepEqual(remaining, ["5-118"]);
  assert.equal(selectedLearnerCount(remaining), 1);
  assert.deepEqual(selectedSummaryIds(tab, remaining), [118]);
  assert.deepEqual(toggleRowKeys(tab, remaining, { employeeId: 118, pendingTrainingIds: [] }, false), []);
  assert.deepEqual(rowKeys(tab, { pendingTrainingIds: [9] }), []);
  assert.deepEqual(toggleRowKeys(tab, remaining, { pendingTrainingIds: [9] }, true), remaining);
});

test("reselecting after a failed notification uses the latest outstanding trainings for that learner", () => {
  const unsentKeys = ["5-18", "9-18", "9-19"];
  const row = { employeeId: 18, pendingTrainingIds: [9, 12] };
  const next = toggleRowKeys("pendingPeople", unsentKeys, row, true);
  assert.deepEqual(next, ["9-19", "9-18", "12-18"]);
  assert.deepEqual(toggleRowKeys("pendingPeople", next, row, true), next);
  assert.deepEqual(toggleRowKeys("pendingPeople", next, { employeeId: 18 }, true), ["9-19"]);
});

test("a failed learner selects every eligible training, independent of the latest score shown", () => {
  const row = { employeeId: 18, trainingId: 9, failedExamDetails: [
    { trainingId: 9, score: 42, maxAttempts: 1, resultVisible: false },
    { trainingId: 5, score: 56, maxAttempts: 5, resultVisible: true },
  ] };
  const selected = toggleRowKeys("failedExams", ["5-118", "7-18"], row, true);
  assert.deepEqual(selected, ["5-118", "9-18", "5-18"]);
  assert.equal(selectedLearnerCount(selected), 2);
  assert.deepEqual(toggleRowKeys("failedExams", selected, row, true), selected);
  assert.deepEqual(toggleRowKeys("failedExams", selected, { ...row, failedExamDetails: [{trainingId: 9}] }, false), ["5-118"]);
  assert.deepEqual(rowKeys("failedExams", { ...row, failedExamDetails: [] }), []);
  assert.deepEqual(rowKeys("failedExams", { ...row, employeeId: undefined }), []);
});

test("individual training and legacy exam records remain independently selectable for the same learner", () => {
  for (const tab of ["learners", "incomplete", "failedExams"]) {
    const row = { trainingId: 5, employeeId: 18 };
    assert.deepEqual(toggleRowKeys(tab, ["5-18", "9-18", "5-19"], row, false), ["9-18", "5-19"]);
  }
  assert.deepEqual(toggleRowKeys("people", ["18", "19"], { employeeId: 18 }, false), ["19"]);
  assert.deepEqual(toggleRowKeys("trainings", ["5"], { id: 9 }, true), ["5", "9"]);
});

test("zero people enables new panels, missing counters keep legacy drill-downs", () => {
  assert.equal(panelTarget("people", undefined, {assignedPeople:0}), "people");
  assert.equal(panelTarget("people", "people", {assignedPeople:2}), "overview");
  assert.equal(panelTarget("people", undefined, {}), "learners");
  assert.equal(panelTarget("pendingPeople", undefined, {}), "incomplete");
  assert.equal(panelTarget("trainings", undefined, {}), "hours");
  assert.equal(panelTarget("failedExams", undefined, {}), "failedExams");
});

test("a filtered learner counts once on the people cards, with course totals in their row", () => {
  const overview = {
    assignedPeople: 1, pendingPeople: 1, notStartedPeople: 0, inProgressPeople: 1, failedPeople: 1,
    assigned: 5, completed: 3, notStarted: 2, inProgress: 0, failedExams: 2,
  };
  assert.deepEqual(metricCounts(overview, true), metricCounts(overview, false));
  assert.deepEqual(metricCounts(overview, false), {
    byPerson: true, unit: "人", assigned: 1, pending: 1, notStarted: 0, inProgress: 1, failed: 1,
  });
  assert.equal(metricCounts({ ...overview, assignedPeople: undefined }, false).unit, "人次");
  assert.deepEqual(metricCounts({ ...overview, assignedPeople: undefined }, true), {
    byPerson: false, unit: "场", assigned: 5, pending: 2, notStarted: 2, inProgress: 0, failed: 2,
  });
  assert.equal(panelTarget("people", undefined, overview), "people");
  assert.equal(panelTarget("pendingPeople", undefined, overview), "pendingPeople");
  assert.equal(panelTarget("pendingPeople", "pendingPeople", overview), "overview");
});

test("overdue notification counts recipients without losing individual training selections", () => {
  const keys = [5, 9].flatMap(trainingId => rowKeys("learners", { trainingId, employeeId: 18 }));
  assert.equal(rosterScope({ tab: "learners", status: "OVERDUE" }), "overdue");
  assert.deepEqual(keys, ["5-18", "9-18"]);
  assert.equal(selectedLearnerCount(keys), 1);
});

test("only status-filtered pending people add person-level validation to notify and forward", () => {
  for (const status of ["NOT_STARTED", "IN_PROGRESS"]) {
    assert.deepEqual(pendingStatusFilter({ tab: "pendingPeople", status }), { pendingLearnerStatus: status });
  }
  assert.deepEqual(pendingStatusFilter({ tab: "pendingPeople", status: "ALL" }), {});
  for (const tab of ["incomplete", "learners", "failedExams"]) {
    assert.deepEqual(pendingStatusFilter({ tab, status: "NOT_STARTED" }), {});
  }
});

test("a learner search opens a single person summary without changing the logs or study hours view", () => {
  for (const view of ["overview", "people", "pendingPeople", "trainings", "failedExams", "incomplete"]) {
    assert.equal(viewForScope(view, true, true), "people");
    assert.equal(viewForScope(view, false, true), view);
  }
  for (const view of ["logs", "hours"]) {
    assert.equal(viewForScope(view, true, true), view);
  }
  assert.equal(viewForScope("overview", true, false), "overview");
  assert.equal(viewForScope("people", true, false), "overview");
  assert.equal(viewForScope("pendingPeople", true, false), "incomplete");
});
