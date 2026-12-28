'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const L = require('../docs/app/core.js');

const localTs = (dateStr, hh, mm) => {
  const [y, m, d] = dateStr.split('-').map(Number);
  return new Date(y, m - 1, d, hh, mm, 0, 0).getTime();
};

test('ID normalization prevents duplicate checks and matches mixed string/number IDs', () => {
  const day = '2026-12-27';
  const base = {
    events: JSON.stringify([
      { id: 1700000000001, d: day, t: '09h00–10h00', n: 'Focus', nn: true, rec: 'none' }
    ]),
    ['checks-' + day]: [1700000000001]
  };

  assert.equal(L.checks(base, day).has(L.normId('1700000000001')), true);
  assert.equal(L.dayStatus(base, localTs(day, 12, 0)), 'ready');

  const afterCheckStr = L.apply(base, [{ type: 'check', date: day, id: '1700000000001', done: true }], 100);
  assert.deepEqual(afterCheckStr['checks-' + day], ['1700000000001']);

  const afterUncheckNum = L.apply(afterCheckStr, [{ type: 'check', date: day, id: 1700000000001, done: false }], 200);
  assert.deepEqual(afterUncheckNum['checks-' + day], []);

  const afterEditStr = L.apply(base, [{ type: 'editEvent', id: '1700000000001', patch: { n: 'Deep Work' } }], 300);
  assert.equal(L.list(afterEditStr, 'events')[0].n, 'Deep Work');

  const afterDelStr = L.apply(base, [{ type: 'deleteEvent', id: '1700000000001' }], 400);
  assert.equal(L.list(afterDelStr, 'events').length, 0);
});

test('recurrence matches daily, weekly (with rd/ri), monthly, exd, and rejects invalid dates', () => {
  const daily = { d: '2026-12-01', rec: 'daily', ri: 2 };
  assert.equal(L.occursOn(daily, '2026-12-01'), true);
  assert.equal(L.occursOn(daily, '2026-12-02'), false);
  assert.equal(L.occursOn(daily, '2026-12-03'), true);

  // 2026-12-07 is a Monday (monIdx 0), 2026-12-09 Wednesday (2), 2026-12-23 is 2 weeks later (Wed)
  const weekly = { d: '2026-12-07', rec: 'weekly', ri: 2, rd: '0,2', exd: ['2026-12-21'] };
  assert.equal(L.occursOn(weekly, '2026-12-07'), true);
  assert.equal(L.occursOn(weekly, '2026-12-09'), true);
  assert.equal(L.occursOn(weekly, '2026-12-14'), false);
  assert.equal(L.occursOn(weekly, '2026-12-21'), false);
  assert.equal(L.occursOn(weekly, '2026-12-23'), true);

  const monthly = { d: '2026-01-15', rec: 'monthly', ri: 2 };
  assert.equal(L.occursOn(monthly, '2026-02-15'), false);
  assert.equal(L.occursOn(monthly, '2026-03-15'), true);

  assert.equal(L.occursOn({ d: 'invalid', rec: 'daily' }, '2026-12-01'), false);
  assert.equal(L.occursOn(daily, 'not-a-date'), false);
});

test('closeDay handles valid, missing, and invalid timestamps safely', () => {
  const day = '2026-12-27';
  const base = {
    streak: 4,
    streak_audit: day,
    sleep_cutoff_time: '22:30',
    events: JSON.stringify([
      { id: 1001, d: day, t: '08h00', n: 'Sport', nn: true, rec: 'none' }
    ]),
    ['checks-' + day]: ['1001']
  };

  // On time -> streak + 1, sleep unlock next day at 05:00
  const atOnTime = localTs(day, 22, 15);
  const closedOk = L.apply(base, [{ type: 'closeDay', at: atOnTime }], atOnTime);
  assert.equal(closedOk.streak, 5);
  assert.equal(closedOk['valid-' + day], true);
  assert.equal(closedOk.closed_day_date, day);
  assert.equal(closedOk.closed_day_time, atOnTime);
  assert.equal(Number.isFinite(closedOk.sleep_unlock_time), true);
  const unlock = new Date(closedOk.sleep_unlock_time);
  assert.equal(unlock.getHours(), 5);
  assert.equal(unlock.getMinutes(), 0);
  assert.equal(L.keyOf(unlock), '2026-12-28');

  // Late -> streak reset to 0
  const atLate = localTs(day, 23, 10);
  const closedLate = L.apply(base, [{ type: 'closeDay', at: atLate }], atLate);
  assert.equal(closedLate.streak, 0);
  assert.equal(closedLate['valid-' + day], false);

  // Invalid / NaN timestamp -> fallback to valid Date.now(), never writes NaN
  const nowDay = L.today();
  const baseToday = {
    streak: 4,
    streak_audit: nowDay,
    sleep_cutoff_time: '23:59',
    events: JSON.stringify([
      { id: 1002, d: nowDay, t: '08h00', n: 'Sport', nn: true, rec: 'none' }
    ]),
    ['checks-' + nowDay]: ['1002']
  };
  const closedNaN = L.apply(baseToday, [{ type: 'closeDay', at: NaN }], atOnTime);
  assert.equal(Number.isFinite(closedNaN.closed_day_time), true);
  assert.equal(Number.isFinite(closedNaN.sleep_unlock_time), true);
  assert.equal(Number.isNaN(closedNaN.streak), false);

  // Invalid cutoff ignored, getter falls back to 23:00
  const badCutoff = L.apply(base, [{ type: 'cutoff', value: '99:99' }], atOnTime);
  assert.equal(badCutoff.sleep_cutoff_time, '22:30');
  assert.equal(L.cutoff({ sleep_cutoff_time: 'bad' }), '23:00');
});

test('merge and heal handle newer local, newer remote, null remote, and legacy remote', () => {
  const local = {
    a: 'local-new',
    b: 'local-old',
    _ts: { a: 200, b: 100 }
  };
  const remote = {
    a: 'remote-old',
    b: 'remote-new',
    c: 'remote-only',
    _ts: { a: 150, b: 300, c: 50 }
  };

  const m = L.merge(local, remote);
  assert.equal(m.state.a, 'local-new');
  assert.equal(m.state.b, 'remote-new');
  assert.equal(m.state.c, 'remote-only');
  assert.equal(m.heal, true);

  // Remote null with timestamped local -> heal: true
  const mNull = L.merge(local, null);
  assert.equal(mNull.state.a, 'local-new');
  assert.equal(mNull.heal, true);

  // Legacy remote without _ts -> adopt remote, heal: false
  const legacy = { a: 'legacy-val' };
  const mLegacy = L.merge(local, legacy);
  assert.equal(mLegacy.state.a, 'legacy-val');
  assert.equal(mLegacy.heal, false);
});

test('postpone moves single event, detaches recurring event, clears check, and resets NN streak', () => {
  const day = '2026-12-27';
  const base = {
    streak: 7,
    events: JSON.stringify([
      { id: 500, d: day, t: '10h00', n: 'Daily NN', nn: true, rec: 'daily', ri: 1 }
    ]),
    ['checks-' + day]: ['500']
  };
  const next = L.apply(base, [{ type: 'postpone', id: '500', date: day, newId: 999 }], 1000);
  assert.equal(next.streak, 0);
  assert.deepEqual(next['checks-' + day], []);
  const events = L.list(next, 'events');
  assert.equal(events.length, 2);
  assert.deepEqual(events[0].exd, [day]);
  assert.equal(events[1].id, 999);
  assert.equal(events[1].d, '2026-12-28');
  assert.equal(events[1].rec, 'none');
});

test('apply ignores unknown ops and streakNow handles invalid streak_audit safely', () => {
  const out = L.apply({ streak: 2 }, [{ type: 'unknownOp' }], 123);
  assert.equal(out.streak, 2);
  assert.deepEqual(out._ts, {});

  const day = '2026-12-27';
  assert.equal(L.streakNow({ streak: 3, streak_audit: 'not-a-date' }, localTs(day, 12, 0)), 0);
  assert.equal(L.streakNow({ streak: 3, streak_audit: day }, localTs(day, 12, 0)), 3);
  assert.equal(L.streakNow({ streak: 3, streak_audit: '2026-12-26', 'valid-2026-12-26': true }, localTs(day, 12, 0)), 3);
});
