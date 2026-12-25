/** Display formatting. Amounts arrive as integer minor units and are never turned into floats for arithmetic. */

const fractionDigits = new Map<string, number>()

function digitsOf(currency: string): number {
  let d = fractionDigits.get(currency)
  if (d === undefined) {
    d = new Intl.NumberFormat(undefined, { style: 'currency', currency }).resolvedOptions().maximumFractionDigits ?? 2
    fractionDigits.set(currency, d)
  }
  return d
}

/** Minor units → exact decimal string, e.g. -21001 → "-210.01" (for RON). */
export function minorToDecimal(minor: number, currency: string): Intl.StringNumericLiteral {
  const digits = digitsOf(currency)
  const abs = Math.abs(minor).toString().padStart(digits + 1, '0')
  const body = digits === 0 ? abs : `${abs.slice(0, -digits)}.${abs.slice(-digits)}`
  return `${minor < 0 ? '-' : ''}${body}` as Intl.StringNumericLiteral
}

/** Formatted per the browser's locale, e.g. "RON 1,300.00" or "1.300,00 RON". */
export function formatMoney(minor: number, currency: string): string {
  return new Intl.NumberFormat(undefined, { style: 'currency', currency }).format(minorToDecimal(minor, currency))
}

export function formatMonth(yearMonth: string): string {
  const [y, m] = yearMonth.split('-').map(Number)
  return new Intl.DateTimeFormat(undefined, { month: 'long', year: 'numeric' }).format(new Date(y!, m! - 1, 1))
}

export function formatMonthShort(yearMonth: string): string {
  const [y, m] = yearMonth.split('-').map(Number)
  return new Intl.DateTimeFormat(undefined, { month: 'short' }).format(new Date(y!, m! - 1, 1))
}

/**
 * A typed amount → minor units, exactly (string arithmetic, no floats): "49.99", "49,99", "50" → 4999, 4999, 5000.
 * No thousands separators, at most the currency's decimals; anything else → null.
 */
export function decimalToMinor(text: string, currency: string): number | null {
  const digits = digitsOf(currency)
  const m = /^(\d{1,12})(?:[.,](\d+))?$/.exec(text.trim())
  if (!m || (m[2] ?? '').length > digits) return null
  return Number(m[1]! + (m[2] ?? '').padEnd(digits, '0'))
}

const CADENCE_WORDS: Record<string, string> = {
  DAILY: 'daily',
  WEEKLY: 'weekly',
  BIWEEKLY: 'every two weeks',
  MONTHLY: 'monthly',
  QUARTERLY: 'quarterly',
  YEARLY: 'yearly',
}

export function cadenceWord(cadence: string): string {
  return CADENCE_WORDS[cadence] ?? cadence.toLowerCase()
}

/** "2026-03-15" → "March 2026". */
export function formatSince(isoDate: string): string {
  return formatMonth(isoDate.slice(0, 7))
}

/** "2026-08-03" → "3 Aug" (locale order). */
export function formatDay(isoDate: string): string {
  const [y, m, d] = isoDate.split('-').map(Number)
  return new Intl.DateTimeFormat(undefined, { day: 'numeric', month: 'short' }).format(new Date(y!, m! - 1, d!))
}

/** A period's total as a per-month average, rounded half up in integer arithmetic (display only). */
export function perMonth(totalMinor: number, months: number): number {
  const d = Math.max(1, months)
  return Math.floor((2 * totalMinor + d) / (2 * d))
}

/** "2026-01".."2026-03" → "Jan – Mar 2026" (or "Nov 2025 – Jan 2026" across a year). */
export function formatMonthRange(from: string, to: string): string {
  if (from === to) return formatMonth(to)
  const sameYear = from.slice(0, 4) === to.slice(0, 4)
  return `${formatMonthShort(from)}${sameYear ? '' : ` ${from.slice(0, 4)}`} – ${formatMonthShort(to)} ${to.slice(0, 4)}`
}

/** "2026-03" plus -2 months → "2026-01". */
export function addMonths(yearMonth: string, months: number): string {
  const [y, m] = yearMonth.split('-').map(Number)
  const d = new Date(y!, m! - 1 + months, 1)
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}`
}

/** "2026-03-10" → "Tue", or in full "Tuesday 10 March 2026" (locale order). */
export function formatWeekday(isoDate: string, full = false): string {
  const [y, m, d] = isoDate.split('-').map(Number)
  const options: Intl.DateTimeFormatOptions = full
    ? { weekday: 'long', day: 'numeric', month: 'long', year: 'numeric' }
    : { weekday: 'short' }
  return new Intl.DateTimeFormat(undefined, options).format(new Date(y!, m! - 1, d!))
}

/** A run of days: "10 Mar 2026", "25 Feb – 9 Mar 2026", "25 Dec 2025 – 9 Jan 2026" (locale order within each). */
export function formatDayRange(from: string, to: string): string {
  const day = (iso: string) => `${formatDay(iso)} ${iso.slice(0, 4)}`
  if (from === to) return day(from)
  return `${from.slice(0, 4) === to.slice(0, 4) ? formatDay(from) : day(from)} – ${day(to)}`
}

/** Rounded and without the currency, for small spaces: "-210", "+5K". The exact amount must be one tap away. */
export function formatCompact(minor: number, currency: string): string {
  const unit = 10 ** digitsOf(currency)
  const abs = Math.abs(minor)
  // Less than one unit keeps its decimals: 0.40 is not "0". From a thousand up, one decimal of "K".
  const maximumFractionDigits = abs < unit ? digitsOf(currency) : abs < 1000 * unit ? 0 : 1
  return new Intl.NumberFormat(undefined, { notation: 'compact', maximumFractionDigits, signDisplay: 'exceptZero' }).format(
    minorToDecimal(minor, currency),
  )
}
