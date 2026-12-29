import assert from 'node:assert/strict'
import { test } from 'node:test'
import { addDays, byDay, clampDay, countDays, daysInMonth, expectedIn, monthGrid, monthsBetween, parseDay, payPeriod, shownDays } from '../src/lib/calendar.ts'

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

test('pay periods run from one pay day to the day before the next', () => {
  const days = [10, 25]
  assert.deepEqual(payPeriod('2026-03-09', days), { from: '2026-02-25', to: '2026-03-09' })
  assert.deepEqual(payPeriod('2026-03-10', days), { from: '2026-03-10', to: '2026-03-24' })
  assert.deepEqual(payPeriod('2026-03-25', days), { from: '2026-03-25', to: '2026-04-09' })
  assert.deepEqual(payPeriod('2026-01-01', days), { from: '2025-12-25', to: '2026-01-09' })
  assert.deepEqual(payPeriod('2026-12-31', days), { from: '2026-12-25', to: '2027-01-09' })
})

test('without pay days, periods are calendar months', () => {
  assert.deepEqual(payPeriod('2026-02-14', []), { from: '2026-02-01', to: '2026-02-28' })
  assert.deepEqual(payPeriod('2026-12-31', []), { from: '2026-12-01', to: '2026-12-31' })
})

test('a pay day past the end of a month is its last day', () => {
  assert.deepEqual(payPeriod('2026-02-28', [31]), { from: '2026-02-28', to: '2026-03-30' })
  assert.deepEqual(payPeriod('2026-03-30', [31]), { from: '2026-02-28', to: '2026-03-30' })
  assert.deepEqual(payPeriod('2028-02-29', [30, 31]), { from: '2028-02-29', to: '2028-03-29' })
  assert.deepEqual(payPeriod('2026-03-30', [30, 31]), { from: '2026-03-30', to: '2026-03-30' })
})

test('periods cover every day exactly once', () => {
  for (const days of [[], [1], [10, 25], [31], [29, 30, 31], [5, 15, 28]]) {
    let period = payPeriod('2027-12-30', days)
    for (let date = '2027-12-30'; date < '2029-01-05'; date = addDays(date, 1)) {
      if (date > period.to) {
        const next = payPeriod(date, days)
        assert.equal(next.from, addDays(period.to, 1), `${days} at ${date}`)
        period = next
      }
      assert.deepEqual(payPeriod(date, days), period, `${days} at ${date}`)
    }
  }
})

test('day arithmetic', () => {
  assert.equal(addDays('2026-03-01', -1), '2026-02-28')
  assert.equal(countDays({ from: '2026-03-28', to: '2026-03-30' }), 3) // across the clock change
  assert.equal(countDays({ from: '2026-03-10', to: '2026-03-10' }), 1)
  assert.equal(clampDay('2026-01-01', { from: '2026-02-01', to: '2026-03-01' }), '2026-02-01')
  assert.equal(clampDay('2026-04-01', { from: '2026-02-01', to: '2026-03-01' }), '2026-03-01')
})

test('expected payments: which days they fall in, never netted against each other', () => {
  const e = [
    { date: '2026-03-25', amountMinor: 500000 },
    { date: '2026-04-06', amountMinor: -4999 },
    { date: '2026-04-08', amountMinor: -21001 },
    { date: '2026-04-10', amountMinor: -100 },
    { date: '2026-04-01', amountMinor: -500000, transfer: true },
  ]
  const next = expectedIn(e, { from: '2026-03-25', to: '2026-04-09' })
  assert.equal(next.items.length, 4)
  assert.equal(next.movedMinor, 500000, 'a move to savings is not a payment')
  assert.equal(next.inMinor, 500000)
  assert.equal(next.outMinor, 26000)
})

test('the calendar always covers the whole month after the last transaction', () => {
  const data = { from: '2026-01-05', to: '2026-12-28' }
  assert.equal(shownDays(data, []).to, '2027-01-31')
  // Accepting pay days must not cut it short: with these, the period after 28 December ends on 9 January.
  assert.equal(shownDays(data, [10, 25, 31]).to, '2027-02-09')
  assert.equal(shownDays(data, [10, 25]).to, '2027-02-09')
  assert.equal(shownDays({ from: '2026-01-05', to: '2026-12-01' }, [10, 25]).to, '2027-02-09')
  assert.equal(shownDays(data, [10]).from, '2026-01-05')
})
