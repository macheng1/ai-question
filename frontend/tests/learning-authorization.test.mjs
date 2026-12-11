import test from 'node:test';
import assert from 'node:assert/strict';

for (const [page, path, search, expected] of [
  ['/kaoshi/3/learning', '/public/exams/3/learning/materials/7/pages/1', '?trainingId=9', '/kaoshi/3?reauth=1&trainingId=9'],
  ['/kaoshi/3/learning', '/public/exams/3/learning', '?trainingId=9&fromLearner=1', '/learner-login'],
  ['/kaoshi/3/learning', '/public/exams/3/learning', '', '/kaoshi/3?reauth=1'],
  ['/training/9', '/public/courses/9/learning/videos/5/progress', '', '/training/9'],
  ['/kaoshi/3', '/public/exams/3/learning', '?direct=1&fromLearner=0', '/kaoshi/3?reauth=1'],
  ['/kaoshi/3', '/public/exams/3/learning', '?direct=1&fromLearner=1', '/learner-login'],
  ['/training/9', '/learner/trainings/9/review', '?review=1&fromLearner=0', '/training/9'],
  ['/training/9', '/learner/trainings/9/review/materials/5/pages/1', '?review=1', '/learner-login'],
  ['/training/9', '/learner/trainings/9/review/videos/5/playback', '?review=1&fromLearner=1', '/learner-login'],
  ['/training/9', '/public/courses/9/complete', '?resume=1', '/learner-login'],
]) {
  test(`expired learning credentials redirect once for ${page}${search} via ${path}`, async t => {
    const destinations = [];
    t.mock.method(globalThis, 'fetch', () => assert.fail('redirect should not save again'));
    globalThis.window = {
      localStorage: {getItem: () => 'current'},
      location: {pathname:page, search, replace: value => destinations.push(value)},
    };
    t.after(() => { delete globalThis.window; });
    const {handleLearningUnauthorized} = await import(`../lib/api/learning-authorization.ts?path=${encodeURIComponent(path+search)}`);
    handleLearningUnauthorized(path, 'Bearer old');
    handleLearningUnauthorized('/learner/session/center', 'Bearer current');
    window.location.pathname = '/profile/trainings';
    handleLearningUnauthorized(path, 'Bearer current');
    assert.deepEqual(destinations, []);
    window.location.pathname = page;
    handleLearningUnauthorized(path, 'Bearer current');
    handleLearningUnauthorized(path, 'Bearer current');
    assert.deepEqual(destinations, [expected]);
  });
}
