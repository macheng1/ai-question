import { test } from 'node:test';
import assert from 'node:assert/strict';
import { flushActiveProgress, registerProgressSaver, mayLeaveLearning } from '../features/trainings/progress-navigation.ts';

test('leaving waits for all active progress saves', async () => {
  let finish;
  let left = false;
  const unregister = registerProgressSaver(() => new Promise(resolve => { finish = resolve; }));
  try {
    const leaving = flushActiveProgress().then(() => { left = true; });
    await Promise.resolve();
    assert.equal(left, false);
    finish();
    await leaving;
    assert.equal(left, true);
  } finally { unregister(); }
});

test('save failure prevents navigation and allows retry', async () => {
  let fail = true;
  let left = false;
  const unregister = registerProgressSaver(async () => { if (fail) throw new Error('save failed'); });
  try {
    await assert.rejects(flushActiveProgress().then(() => { left = true; }), /save failed/);
    assert.equal(left, false);
    fail = false;
    await flushActiveProgress().then(() => { left = true; });
    assert.equal(left, true);
  } finally { unregister(); }
});

test('review or unloaded player without a saver can leave', async () => {
  await assert.doesNotReject(flushActiveProgress());
});

test('revoked access releases only exit controls and leaves submission guards in place', async () => {
  for (const [status,message] of [[403,'你不在本培训的学习范围内'],[404,'考试不存在'],[404,'培训不存在']]) {
    const unregister = registerProgressSaver(async () => { throw Object.assign(Error(message), {status}); });
    try {
      await assert.rejects(flushActiveProgress());
      assert.equal(await mayLeaveLearning(undefined, () => assert.fail(), text => assert.match(text,/最后一次保存/)), true);
    } finally { unregister(); }
  }
  const save = async () => { throw Object.assign(Error('请先完成前面的页面'), {status:400}); };
  await assert.rejects(mayLeaveLearning(save, () => assert.fail()));
});

test('offline exit requires consent and cancellation retains the saver for retry', async () => {
  let offline = true;
  const unregister = registerProgressSaver(async () => { if (offline) throw TypeError('network'); });
  try {
    assert.equal(await mayLeaveLearning(undefined, () => false), false);
    await assert.rejects(flushActiveProgress());
    assert.equal(await mayLeaveLearning(undefined, () => true), true);
    offline = false;
    assert.equal(await mayLeaveLearning(undefined, () => assert.fail()), true);
  } finally { unregister(); }
});

test('refreshing the directory saves without suspending reading', async () => {
  let leaving;
  const unregister = registerProgressSaver(async value => { leaving = value; });
  try {
    await flushActiveProgress(false); assert.equal(leaving,false);
    await flushActiveProgress(); assert.equal(leaving,true);
  } finally { unregister(); }
});
