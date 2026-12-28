import test from 'node:test';
import assert from 'node:assert/strict';
import { reportFilters } from '../features/dashboard/report.ts';

test('report retains learner and combined scope, excludes pagination and detail status', () => {
  const query={start:'2026-11-01',end:'2026-11-27',effectiveStart:'2026-11-02',effectiveEnd:'2026-11-03',trainingId:3,departmentId:4,employeeId:5,category:'SAFETY',tab:'learners',status:'OVERDUE',page:7,pageSize:10};
  assert.deepEqual(reportFilters(query),{start:query.start,end:query.end,effectiveStart:query.effectiveStart,effectiveEnd:query.effectiveEnd,trainingId:3,departmentId:4,employeeId:5,category:'SAFETY'});
  assert.equal(query.page,7);
});
test('reset report scope has no stale learner', () => {
  assert.equal(reportFilters({tab:'trainings',status:'ALL',page:1,pageSize:10}).employeeId,undefined);
});

test('effective dates are independent from HR push timestamps across details and exports', () => {
  const filters = reportFilters({
    effectiveStart: '2026-12-28', effectiveEnd: '2027-01-01',
    inviteStart: '2026-12-01', inviteEnd: '2026-12-15',
  });
  assert.equal(filters.effectiveStart, '2026-12-28');
  assert.equal(filters.effectiveEnd, '2027-01-01');
  assert.equal('inviteStart' in filters || 'inviteEnd' in filters, false);
  assert.equal(reportFilters({}).effectiveStart, undefined);
  assert.equal(reportFilters({}).effectiveEnd, undefined);
});
