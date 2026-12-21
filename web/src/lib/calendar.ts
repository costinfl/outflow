/** Calendar arithmetic on ISO dates ("2026-03-10") and months ("2026-03"). Weeks start on Monday. */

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
