/** Calendar arithmetic on ISO dates ("2026-03-10") and months ("2026-03"). Weeks start on Monday. */

import { addMonths } from './format.ts'

const pad = (n: number) => String(n).padStart(2, '0')
const parts = (yearMonth: string) => yearMonth.split('-').map(Number) as [number, number]

export function daysInMonth(yearMonth: string): number {
  const [y, m] = parts(yearMonth)
  return new Date(Date.UTC(y, m, 0)).getUTCDate()
}

/** Every month from the first to the last, both included; empty when they are reversed. */
export function monthsBetween(first: string, last: string): string[] {
  const [y1, m1] = parts(first)
  const [y2, m2] = parts(last)
  const from = y1 * 12 + m1 - 1
  const to = y2 * 12 + m2 - 1
  return Array.from({ length: Math.max(0, to - from + 1) }, (_, i) => `${Math.floor((from + i) / 12)}-${pad(((from + i) % 12) + 1)}`)
}

/** A month as a Monday-first grid: whole weeks of ISO dates, null for the cells of other months. */
export function monthGrid(yearMonth: string): (string | null)[] {
  const [y, m] = parts(yearMonth)
  const blanks = (new Date(Date.UTC(y, m - 1, 1)).getUTCDay() + 6) % 7
  const days = daysInMonth(yearMonth)
  const cells = Math.ceil((blanks + days) / 7) * 7
  return Array.from({ length: cells }, (_, i) => {
    const day = i - blanks + 1
    return day >= 1 && day <= days ? `${yearMonth}-${pad(day)}` : null
  })
}

/** An ISO date that exists, or null: for dates that come from the URL. */
export function parseDay(value: string | null): string | null {
  if (!value || !/^\d{4}-\d{2}-\d{2}$/.test(value)) return null
  const month = Number(value.slice(5, 7))
  const day = Number(value.slice(8))
  return month >= 1 && month <= 12 && day >= 1 && day <= daysInMonth(value.slice(0, 7)) ? value : null
}

type Entry = { bookingDate: string; amountMinor: number; sharedMinor: number; repaidMinor: number }

/** What a transaction counts for: the user's own part, as in every figure (the API's Scope.MINE). */
export const mine = (t: Entry) => t.amountMinor + t.sharedMinor - t.repaidMinor

export type Day<T> = { items: T[]; netMinor: number }

/** Transactions by day, each day's largest first, with the day's net. */
export function byDay<T extends Entry>(items: readonly T[]): Map<string, Day<T>> {
  const days = new Map<string, Day<T>>()
  for (const t of items) {
    const d = days.get(t.bookingDate) ?? { items: [], netMinor: 0 }
    d.items.push(t)
    d.netMinor += mine(t)
    days.set(t.bookingDate, d)
  }
  for (const d of days.values()) d.items.sort((a, b) => Math.abs(b.amountMinor) - Math.abs(a.amountMinor))
  return days
}

export type Days = { from: string; to: string }

export function addDays(date: string, days: number): string {
  const [y, m, d] = date.split('-').map(Number) as [number, number, number]
  return new Date(Date.UTC(y, m - 1, d + days)).toISOString().slice(0, 10)
}

/** How many days a range has, both ends included. */
export function countDays({ from, to }: Days): number {
  return Math.round((Date.parse(to) - Date.parse(from)) / 86_400_000) + 1
}

export function clampDay(date: string, { from, to }: Days): string {
  return date < from ? from : date > to ? to : date
}

/**
 * The pay period a day is in: from the latest pay day up to it, to the day before the next one. With pay days 10 and
 * 25: 10th–24th and 25th–9th. A pay day past a month's end means its last day; none set = calendar months.
 */
export function payPeriod(date: string, payDays: readonly number[]): Days {
  const days = payDays.length > 0 ? payDays : [1]
  const month = date.slice(0, 7)
  const starts = [-1, 0, 1].flatMap((offset) => {
    const m = addMonths(month, offset)
    return days.map((d) => `${m}-${pad(Math.min(d, daysInMonth(m)))}`)
  })
  // One a month at least, so there is always one up to the date and one after it. Days 30 and 31 are both the 28th in
  // February: comparing dates, not positions, makes them one start.
  const from = starts.filter((s) => s <= date).sort().at(-1)!
  const next = starts.filter((s) => s > date).sort()[0]!
  return { from, to: addDays(next, -1) }
}

type Expected = { date: string; amountMinor: number; transfer?: boolean }

/**
 * What is still expected in some days: never part of a figure, only shown next to them. Moves between the user's own
 * accounts are neither money in nor out: they have a sum of their own.
 */
export function expectedIn<T extends Expected>(
  expected: readonly T[],
  { from, to }: Days,
): { items: T[]; outMinor: number; inMinor: number; movedMinor: number } {
  const items = expected.filter((e) => e.date >= from && e.date <= to)
  const sum = (sign: number) => items.reduce((total, e) => total + (e.transfer ? 0 : Math.max(0, sign * e.amountMinor)), 0)
  const movedMinor = items.reduce((total, e) => total + (e.transfer ? Math.abs(e.amountMinor) : 0), 0)
  return { items, outMinor: sum(-1), inMinor: sum(1), movedMinor }
}

/**
 * The days the calendar shows: from the first transaction to the end of the month after the last one's, rounded up to a
 * whole pay period. The same reach with any pay days and any accounts, so upcoming payments never drop out of view.
 */
export function shownDays(data: Days, payDays: readonly number[]): Days {
  const next = addMonths(data.to.slice(0, 7), 1)
  return { from: data.from, to: payPeriod(`${next}-${daysInMonth(next)}`, payDays).to }
}
