import { Link } from 'react-router'
import type { MonthSummary } from '../api/types'
import { useAccountsFilter } from '../lib/accounts'
import { formatMoney, formatMonth, formatMonthRange, formatMonthShort } from '../lib/format'
import { savedLink } from '../lib/links'
import { Card } from './Card'

/** Whether there is anything to say about savings: money moved now, or in the months shown. */
export const hasSaved = ({ saved }: MonthSummary) =>
  saved.putMinor !== 0 || saved.takenMinor !== 0 || saved.months.some((m) => m.netMinor !== 0)

/** A savings account with neither spending nor income: empty cards about them say nothing. */
export const onlySaved = (s: MonthSummary) => s.saved.onlySavings && s.spentMinor === 0 && s.incomeMinor === 0 && s.categories.length === 0

/**
 * Money put aside and taken back (CP9.3): not spending, so no other block shows it. The same money whichever side is
 * looked at; with a savings account selected it is what arrived there.
 */
export function SavedBlock({ s }: { s: MonthSummary }) {
  const { withFilters } = useAccountsFilter()
  const { putMinor, takenMinor, netMinor, onlySavings, months } = s.saved
  const money = (minor: number) => formatMoney(minor, s.currency)
  const [put, taken] = onlySavings ? (['IN', 'OUT'] as const) : (['OUT', 'IN'] as const)
  const max = Math.max(...months.map((m) => Math.abs(m.netMinor)), 1)
  const row = 'flex items-baseline justify-between gap-3 hover:underline'
  return (
    <Card title={`Saved ${s.months > 1 ? `in ${formatMonthRange(s.periodFrom, s.month)}` : `in ${formatMonth(s.month)}`}`} id="saved">
      <Link to={withFilters(savedLink(s.month))} className="block text-3xl font-semibold tracking-tight text-ink tabular-nums hover:underline">
        {netMinor > 0 ? '+' : ''}
        {money(netMinor)}
      </Link>
      {netMinor < 0 && <p className="mt-1 text-sm text-ink-2">You took back more than you put aside.</p>}
      <ul className="mt-3 space-y-1 border-t border-hairline pt-3 text-sm">
        <li>
          <Link to={withFilters(savedLink(s.month, put))} className={row}>
            <span className="text-ink-2">Put aside</span>
            <span className="font-medium text-ink tabular-nums">{money(putMinor)}</span>
          </Link>
        </li>
        <li>
          <Link to={withFilters(savedLink(s.month, taken))} className={row}>
            <span className="text-ink-2">Taken back</span>
            <span className="font-medium text-ink tabular-nums">{money(takenMinor)}</span>
          </Link>
        </li>
      </ul>
      {months.length > 1 && (
        <ul aria-label="Saved by month" className="mt-3 grid grid-cols-[auto_1fr_auto] gap-x-2 gap-y-1.5 border-t border-hairline pt-3 text-xs">
          {months.map((m) => (
            <li key={m.month} className="col-span-3 grid grid-cols-subgrid">
              <Link to={withFilters(savedLink(m.month), { period: false })} className="col-span-3 grid grid-cols-subgrid items-center hover:underline">
                <span className="text-muted">{formatMonthShort(m.month)}</span>
                <span aria-hidden className="h-2 rounded-r-[3px] bg-bar-track">
                  <span
                    className={`block h-2 rounded-r-[3px] ${m.netMinor < 0 ? 'bg-bar-neutral' : 'bg-bar'}`}
                    style={{ width: `${(Math.abs(m.netMinor) / max) * 100}%` }}
                  />
                </span>
                <span className="text-right text-ink tabular-nums">
                  {m.netMinor > 0 ? '+' : ''}
                  {money(m.netMinor)}
                </span>
              </Link>
            </li>
          ))}
        </ul>
      )}
      <p className="mt-3 text-xs text-muted">Money moved to and from your savings is neither spending nor income.</p>
    </Card>
  )
}
