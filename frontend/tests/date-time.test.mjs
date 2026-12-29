import test from 'node:test';
import assert from 'node:assert/strict';
import { dateText, formatBeijingTime, formatEffectiveDate } from '../lib/dateTime.ts';

test('event times show the Beijing calendar day and seconds even across midnight', () => {
  assert.equal(formatBeijingTime('2026-12-10T15:59:59.999Z'), '2026/12/10 23:59:59');
  assert.equal(formatBeijingTime('2026-12-10T16:00:00Z'), '2026/12/11 00:00:00');
  for (const value of [undefined, null, '', 'invalid']) {
    assert.equal(formatBeijingTime(value), '—');
  }
});

test('effective dates keep the HR calendar day and never use a push timestamp', () => {
  assert.equal(formatEffectiveDate('2026-01-01'), '2026-01-01');
  for (const value of [undefined, null, '', 'invalid', '2026-12-10T16:00:00Z']) {
    assert.equal(formatEffectiveDate(value), '—');
  }
});

test('the date picker sends local calendar days without an offset', () => {
  assert.equal(dateText(new Date(2026, 0, 2, 0, 0)), '2026-01-02');
  assert.equal(dateText(new Date(2026, 11, 31, 23, 59)), '2026-12-31');
});
