import assert from 'node:assert/strict'
import { test } from 'node:test'
import { byDay, daysInMonth, monthGrid, monthsBetween, parseDay } from '../src/lib/calendar.ts'

test('monthsBetween crosses years and includes both ends', () => {
  assert.deepEqual(monthsBetween('2025-11', '2026-02'), ['2025-11', '2025-12', '2026-01', '2026-02'])
  assert.deepEqual(monthsBetween('2026-03', '2026-03'), ['2026-03'])
  assert.deepEqual(monthsBetween('2026-03', '2026-02'), [])
})

test('monthGrid starts weeks on Monday and holds whole weeks', () => {
  const march = monthGrid('2026-03') // 1 March 2026 is a Sunday
  assert.equal(march.length, 42)
  assert.deepEqual(march.slice(0, 8), [null, null, null, null, null, null, '2026-03-01', '2026-03-02'])
  assert.equal(march.filter(Boolean).length, 31)
  // February 2027 starts on a Monday and fills exactly four weeks
  assert.equal(monthGrid('2027-02').length, 28)
  assert.equal(monthGrid('2027-02')[0], '2027-02-01')
})

test('leap years', () => {
  assert.equal(daysInMonth('2028-02'), 29)
  assert.equal(daysInMonth('2026-02'), 28)
  assert.equal(monthGrid('2028-02').filter(Boolean).at(-1), '2028-02-29')
})

test('parseDay accepts only dates that exist', () => {
  assert.equal(parseDay('2026-03-31'), '2026-03-31')
  for (const bad of [null, '', '2026-02-29', '2026-13-01', '2026-00-10', '2026-3-1', '2026-03-00', 'soon']) {
    assert.equal(parseDay(bad), null, String(bad))
  }
})

test('byDay nets the own share and lists the largest first', () => {
  const t = (bookingDate, amountMinor, sharedMinor = 0, repaidMinor = 0) => ({ bookingDate, amountMinor, sharedMinor, repaidMinor })
  const days = byDay([t('2026-03-10', 5000), t('2026-03-10', -20000, 15000), t('2026-03-11', 15000, 0, 15000)])
  assert.equal(days.get('2026-03-10').netMinor, 0) // 50 in, 200 out of which 150 is owed by others
  assert.deepEqual(days.get('2026-03-10').items.map((x) => x.amountMinor), [-20000, 5000])
  assert.equal(days.get('2026-03-11').netMinor, 0) // paid back: not income
})
