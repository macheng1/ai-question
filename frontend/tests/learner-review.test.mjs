import test from 'node:test';
import assert from 'node:assert/strict';
import { learningAction, learningHref, trainingTitleHref, latestPassingAttempt, examEntryResult } from '../features/learner/status.ts';

test('training titles open active study for standalone and exam-linked trainings', () => {
  for (const learningStatus of ['NOT_STARTED', 'IN_PROGRESS']) {
    for (const examStatus of [undefined, 'WAITING_LEARNING', 'NOT_STARTED']) {
      assert.equal(trainingTitleHref({ id: 69, learningStatus, examStatus }), '/training/69?resume=1');
    }
  }
  assert.equal(trainingTitleHref({ id: 69, learningStatus: 'IN_PROGRESS', examStatus: 'PASSED' }), '/training/69?resume=1');
});

test('training titles only review materials when exams are ready or in progress', () => {
  for (const examStatus of ['READY', 'IN_PROGRESS']) {
    const row = { id: 69, learningStatus: 'COMPLETED', examStatus };
    assert.equal(trainingTitleHref(row), '/training/69?review=1');
    assert.equal(learningHref(row), '/training/69?exam=1');
  }
  // 新增材料可能降低学习进度，正在答题的学员仍只进入回看。
  assert.equal(trainingTitleHref({ id: 69, learningStatus: 'IN_PROGRESS', examStatus: 'IN_PROGRESS' }), '/training/69?review=1');
});

test('completed training titles open review regardless of the grade', () => {
  for (const examStatus of [undefined, 'PASSED', 'FAILED', 'RESULT_PENDING', 'ENDED']) {
    assert.equal(trainingTitleHref({ id: 69, learningStatus: 'COMPLETED', examStatus }), '/training/69?review=1');
  }
});

test('ended training always opens read-only materials even if learning is incomplete', () => {
  for (const learningStatus of ['NOT_STARTED', 'IN_PROGRESS', 'COMPLETED']) {
    const row = { id: 69, trainingEnded: true, learningStatus, examStatus: 'READY' };
    assert.equal(learningAction(row), '回看培训');
    assert.equal(learningHref(row), '/training/69?review=1');
    assert.equal(trainingTitleHref(row), '/training/69?review=1');
  }
});
test('active learning and exam entry keep their existing behavior', () => {
  assert.equal(learningHref({ id: 69, learningStatus: 'IN_PROGRESS' }), '/training/69?resume=1');
  assert.equal(learningHref({ id: 69, learningStatus: 'COMPLETED', examStatus: 'READY' }), '/training/69?exam=1');
});
test('pending review blocks exam entry by either status or pending flag', () => {
  for (const details of [{examStatus:'PENDING_REVIEW'}, {examStatus:'READY', pendingReview:true}]) {
    const row = { id: 69, learningStatus:'COMPLETED', ...details };
    assert.equal(learningAction(row), '回看培训');
    assert.equal(learningHref(row), '/training/69?review=1');
    assert.equal(trainingTitleHref({ ...row, learningStatus: 'IN_PROGRESS' }), '/training/69?review=1');
  }
});

test('training exam entry selects the latest submitted pass for this exam regardless of attempt number', () => {
  const pass = { taskId: 28, status: 'SUBMITTED', passed: true };
  for (const attemptNo of [1, 2, 5]) {
    const record = { ...pass, id: 80, attemptNo };
    const others = [
      { ...pass, id: 84, taskId: 29 },
      { ...pass, id: 83, passed: null },
      { ...pass, id: 82, status: 'PENDING_REVIEW' },
      { ...pass, id: 81, passed: false },
    ];
    assert.equal(latestPassingAttempt(others, 28), undefined);
    assert.equal(latestPassingAttempt([...others, record, { ...pass, id: 70 }], 28), record);
  }
});

test('QR entry shows a failed result, explicit exam entry permits retry, and an active retry can resume', () => {
  const failed = { id: 31, taskId: 28, status: 'SUBMITTED', passed: false };
  const passed = { ...failed, id: 30, passed: true };
  const active = { ...failed, id: 32, status: 'IN_PROGRESS', passed: null };
  assert.equal(examEntryResult([failed], 28, false), failed);
  assert.equal(examEntryResult([failed], 28, true), undefined);
  assert.equal(examEntryResult([active, failed], 28, false), undefined);
  assert.equal(examEntryResult([failed, passed], 28, false), passed);
  assert.equal(examEntryResult([failed, passed], 28, true), passed);
  assert.equal(examEntryResult([failed], 29, false), undefined);
});
