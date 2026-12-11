import test from 'node:test';
import assert from 'node:assert/strict';
import { progressInterruption } from '../features/trainings/progress-interruption.ts';

const rejected = (status, message) => Object.assign(new Error(message), {status});

test('deleted and replaced document pages require authoritative confirmation', async () => {
  const missing = rejected(404, '找不到资源');
  assert.match(await progressInterruption(missing, 'page', async () => false), /已移除或替换/);
  assert.equal(await progressInterruption(missing, 'page', async () => true), undefined);
  assert.equal(await progressInterruption(missing, 'page'), undefined);
  await assert.rejects(progressInterruption(missing, 'page', async () => { throw Error('offline'); }), /offline/);
  assert.match(await progressInterruption(missing, 'page', async () => {
    throw rejected(400, '培训已结束，不能继续学习或考试');
  }), /培训已结束/);
});

test('only a superseded reader or an ended course releases a rejected save', async () => {
  const stale = rejected(400, '阅读会话已更新，请重新打开当前页');
  assert.match(await progressInterruption(stale, 'page'), /重新加载/);
  assert.equal(await progressInterruption(stale, 'video'), undefined);
  for (const error of [new TypeError('offline'), rejected(403, '无权限'), rejected(400, '请先完成前面的页面')]) {
    assert.equal(await progressInterruption(error, 'page'), undefined);
  }
});
