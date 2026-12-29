import { useState } from 'react'
import { Link } from 'react-router'
import { api, isDemo } from '../api/client'
import type { CalendarOverview, ExpectedCharge, PeriodStats } from '../api/types'
import { useAccountsFilter } from '../lib/accounts'
import type { Days } from '../lib/calendar'
import { formatDay, formatDayRange, formatMoney } from '../lib/format'
import { daysLink } from '../lib/links'
import { MarkIcon, useMarks } from '../marks/MarksProvider'
import { primary, secondary } from '../lib/ui'
import type { Loadable } from '../lib/useApi'
import { ExpectedList } from './ExpectedList'

export type PeriodControls = {
  period: Days
  /** The user picked these days, instead of the pay period in focus. */
  picked: boolean
  /** What is still expected in it; no figure includes it. */
  expected: { items: ExpectedCharge[]; outMinor: number; inMinor: number; movedMinor: number }
  /** All of it is after the last transaction. */
  ahead: boolean
  currency: string
  onPrevious?: () => void
  onNext?: () => void
  onPick: () => void
  onUnpick: () => void
}

function Step({ label, onClick, children }: { label: string; onClick?: () => void; children: string }) {
  return (
    <button
      type="button"
      aria-label={label}
      disabled={!onClick}
      onClick={onClick}
      className="size-10 shrink-0 rounded-full text-2xl leading-none text-ink-2 hover:bg-hairline disabled:opacity-30 disabled:hover:bg-transparent"
    >
      {children}
    </button>
  )
}

/** Phones: the period in focus and its two main figures, above the tab bar; tapping opens the whole panel. */
export function PeriodBar({ c, stats, stale, onOpen }: { c: PeriodControls; stats?: PeriodStats; stale: boolean; onOpen: () => void }) {
  return (
    <div className="fixed inset-x-0 bottom-[calc(3.4rem+env(safe-area-inset-bottom))] z-[9] flex items-center gap-1 border-t border-hairline bg-surface/95 px-2 py-1 backdrop-blur lg:hidden">
      {!c.picked && <Step label="Previous period" onClick={c.onPrevious}>‹</Step>}
      <button type="button" onClick={onOpen} aria-haspopup="true" className="min-w-0 flex-1 rounded-lg px-2 py-1 text-center">
        <span className="block text-sm font-medium text-ink">{formatDayRange(c.period.from, c.period.to)}</span>
        <span className={`block truncate text-xs text-ink-2 tabular-nums ${stale && !c.ahead ? 'opacity-50' : ''}`}>
          {c.ahead ? `expected: out ${formatMoney(c.expected.outMinor, c.currency)} · in ${formatMoney(c.expected.inMinor, c.currency)}` : stats ? `spent ${formatMoney(stats.spentMinor, stats.currency)} · left ${formatMoney(stats.leftMinor, stats.currency)}` : 'Loading…'}
        </span>
      </button>
      {c.picked ? <Step label="Back to pay periods" onClick={c.onUnpick}>×</Step> : <Step label="Next period" onClick={c.onNext}>›</Step>}
    </div>
  )
}

/** The statistics of the period in focus (CP8.2). Every figure links to the transactions it is the total of. */
export function PeriodPanel({ c, stats, state, stale, overview, onPayDays, onClose }: {
  c: PeriodControls
  /** The last answer, shown dimmed while the next one loads. */
  stats?: PeriodStats
  state: Loadable<PeriodStats>
  stale: boolean
  overview: CalendarOverview
  onPayDays: () => void
  /** Phones: closes the sheet. */
  onClose: () => void
}) {
  const { period } = c
  const partial = overview.lastDay && period.to > overview.lastDay
  return (
    <div className="space-y-4" onKeyDown={(e) => e.key === 'Escape' && onClose()}>
      <header>
        <div className="flex items-center justify-between gap-1">
          {!c.picked && <Step label="Previous period" onClick={c.onPrevious}>‹</Step>}
          <h2 className="min-w-0 flex-1 text-center text-base font-semibold text-ink">{formatDayRange(period.from, period.to)}</h2>
          {!c.picked && <Step label="Next period" onClick={c.onNext}>›</Step>}
          <button type="button" onClick={onClose} aria-label="Close" className="size-10 text-xl leading-none text-muted hover:text-ink lg:hidden">
            ×
          </button>
        </div>
        {partial && <p className="text-center text-xs text-muted">Your statements reach {formatDay(overview.lastDay!)}.</p>}
      </header>

      {c.ahead ? null : state.kind === 'error' ? (
        <p role="alert" className="text-sm text-bad">
          Could not load these days ({state.message}).
        </p>
      ) : !stats ? (
        <p className="text-sm text-muted">Loading…</p>
      ) : (
        <Figures s={stats} stale={stale} />
      )}
      {(c.expected.items.length > 0 || c.ahead) && <Expected c={c} />}

      <div className="flex flex-wrap items-center gap-2 border-t border-hairline pt-3">
        <button type="button" onClick={c.onPick} className={secondary}>
          Pick a range
        </button>
        {c.picked && (
          <button type="button" onClick={c.onUnpick} className={secondary}>
            Back to {overview.payDays.length > 0 ? 'pay periods' : 'months'}
          </button>
        )}
      </div>
      <PayDays key={overview.payDays.join()} overview={overview} onSaved={onPayDays} />
    </div>
  )
}

/** Apart from the figures: what the confirmed recurring payments and income still bring in these days. */
function Expected({ c }: { c: PeriodControls }) {
  const { items, outMinor, inMinor, movedMinor } = c.expected
  const row = 'flex items-baseline justify-between gap-3 text-sm text-ink-2'
  return (
    <section className="space-y-2">
      <h3 className="text-xs font-medium text-muted">{c.ahead ? 'Expected' : 'Still expected (not in the figures above)'}</h3>
      {items.length === 0 ? (
        <p className="text-sm text-ink-2">Nothing confirmed is due in these days.</p>
      ) : (
        <>
          <ul className="space-y-0.5">
            {inMinor > 0 && (
              <li className={row}>
                <span>Money in</span>
                <span className="tabular-nums">{formatMoney(inMinor, c.currency)}</span>
              </li>
            )}
            {outMinor > 0 && (
              <li className={row}>
                <span>Payments</span>
                <span className="tabular-nums">{formatMoney(outMinor, c.currency)}</span>
              </li>
            )}
            {movedMinor > 0 && (
              <li className={row}>
                <span>Between my accounts</span>
                <span className="tabular-nums">{formatMoney(movedMinor, c.currency)}</span>
              </li>
            )}
          </ul>
          <ExpectedList items={items} currency={c.currency} days />
        </>
      )}
    </section>
  )
}

function Figures({ s, stale }: { s: PeriodStats; stale: boolean }) {
  const { withFilters } = useAccountsFilter()
  const money = (minor: number) => formatMoney(minor, s.currency)
  // The figures' own days, not the ones in focus: while the next answer loads, a link still opens what it shows.
  const link = (extra?: Parameters<typeof daysLink>[1]) => withFilters(daysLink(s, extra), { period: false })
  const max = Math.max(...s.categories.map((c) => c.spentMinor), 1)
  const [more, setMore] = useState(false)
  const category = (c: PeriodStats['categories'][number]) => (
    <Figure
      key={c.categoryId ?? 'none'}
      name={c.name}
      amount={money(c.spentMinor)}
      bar={c.spentMinor / max}
      neutral={c.categoryId == null}
      to={link({ scope: 'spend', ...(c.categoryId == null ? { uncategorized: true } : { category: c.categoryId }) })}
    />
  )
  return (
    <div aria-busy={stale} className={`space-y-4 ${stale ? 'opacity-50' : ''}`}>
      <ul className="space-y-0.5">
        <Figure name="Income" amount={money(s.incomeMinor)} to={link({ scope: 'income' })} />
        <Figure name="Spent" amount={money(s.spentMinor)} to={link({ scope: 'spend' })} />
        <li className="flex items-baseline justify-between gap-3 border-t border-hairline pt-1.5 text-sm font-semibold">
          <span className="text-ink">Left over</span>
          <span className={`tabular-nums ${s.leftMinor < 0 ? 'text-bad' : 'text-ink'}`}>{money(s.leftMinor)}</span>
        </li>
      </ul>
      {s.unidentifiedInMinor > 0 && (
        <p className="text-xs text-ink-2">
          Not counted as income:{' '}
          <Link to={link({ uncategorized: true, direction: 'IN' })} className="text-bar underline">
            {money(s.unidentifiedInMinor)} came in without a category
          </Link>
          .
        </p>
      )}

      {s.spentMinor !== 0 && (
        <section>
          <h3 className="text-xs font-medium text-muted">Spent on</h3>
          <ul className="mt-1 space-y-0.5">
            <Figure name="Recurring payments" amount={money(s.recurringMinor)} to={link({ scope: 'spend', recurring: true })} />
            <Figure name="Everything else" amount={money(s.variableMinor)} to={link({ scope: 'spend', recurring: false })} />
          </ul>
        </section>
      )}

      {s.categories.length > 0 && (
        <section>
          <h3 className="text-xs font-medium text-muted">Where it went</h3>
          <ul className="mt-1 space-y-1.5">
            {s.categories.map(category)}
            {s.restCount > 0 && (
              <li>
                <button
                  type="button"
                  aria-expanded={more}
                  onClick={() => setMore(!more)}
                  className="-mx-2 flex w-[calc(100%+1rem)] items-baseline justify-between gap-3 rounded-lg px-2 py-0.5 text-left text-sm text-ink-2 hover:bg-page"
                >
                  <span>
                    <span aria-hidden>{more ? '▾' : '▸'}</span> {s.restCount} more {s.restCount === 1 ? 'category' : 'categories'}
                  </span>
                  <span className="tabular-nums">{money(s.restMinor)}</span>
                </button>
              </li>
            )}
            {more && s.rest.map(category)}
          </ul>
        </section>
      )}

      <MarkFigures s={s} link={link} />

      {(s.transfersOutMinor !== 0 || s.transfersInMinor !== 0) && (
        <section>
          <h3 className="text-xs font-medium text-muted">Between my accounts (not counted above)</h3>
          <ul className="mt-1 space-y-0.5">
            <Figure name="Moved out" amount={money(s.transfersOutMinor)} to={link({ transfers: 'OUT' })} />
            <Figure name="Moved in" amount={money(s.transfersInMinor)} to={link({ transfers: 'IN' })} />
          </ul>
        </section>
      )}
    </div>
  )
}

/** Family and the user's other marks: how much went to them and came from them. */
function MarkFigures({ s, link }: { s: PeriodStats; link: (extra: Parameters<typeof daysLink>[1]) => string }) {
  const { marks } = useMarks()
  const rows = s.marks.flatMap((m) => {
    const mark = marks.find((x) => x.id === m.markId)
    return mark && (m.outMinor !== 0 || m.inMinor !== 0) ? [{ ...m, mark }] : []
  })
  if (rows.length === 0) return null
  return (
    <section>
      <h3 className="text-xs font-medium text-muted">Your marks (not added to the totals)</h3>
      <ul className="mt-1 space-y-1">
        {rows.map((r) => (
          <li key={r.markId} className="flex items-baseline justify-between gap-3 text-sm">
            <span className="flex min-w-0 items-center gap-1.5 text-ink">
              <MarkIcon mark={r.mark} label="" /> <span className="truncate">{r.mark.name}</span>
            </span>
            <span className="shrink-0 text-right">
              {r.outMinor !== 0 && (
                <Link to={link({ mark: r.markId, direction: 'OUT' })} className="block text-ink tabular-nums hover:underline">
                  <span className="text-xs text-muted">out</span> {formatMoney(r.outMinor, s.currency)}
                </Link>
              )}
              {r.inMinor !== 0 && (
                <Link to={link({ mark: r.markId, direction: 'IN' })} className="block text-ink tabular-nums hover:underline">
                  <span className="text-xs text-muted">in</span> {formatMoney(r.inMinor, s.currency)}
                </Link>
              )}
            </span>
          </li>
        ))}
      </ul>
    </section>
  )
}

function Figure({ name, amount, to, bar, neutral = false }: { name: string; amount: string; to: string; bar?: number; neutral?: boolean }) {
  return (
    <li>
      <Link to={to} className="-mx-2 block rounded-lg px-2 py-0.5 text-sm hover:bg-page">
        <span className="flex items-baseline justify-between gap-3">
          <span className="truncate text-ink">{name}</span>
          <span className="shrink-0 text-ink tabular-nums">{amount}</span>
        </span>
        {bar !== undefined && (
          <span aria-hidden className="mt-1 block h-1.5 rounded-r-[3px] bg-bar-track">
            <span
              className={`block h-1.5 rounded-r-[3px] ${neutral ? 'bg-bar-neutral' : 'bg-bar'}`}
              style={{ width: `${Math.max(0, Math.min(1, bar)) * 100}%` }}
            />
          </span>
        )}
      </Link>
    </li>
  )
}

const list = (days: readonly number[]) => days.join(days.length === 2 ? ' and ' : ', ')

/** Which days of the month periods start on. Suggested from confirmed income, but only ever set by the user. */
function PayDays({ overview, onSaved }: { overview: CalendarOverview; onSaved: () => void }) {
  const [open, setOpen] = useState(false)
  const [days, setDays] = useState<number[]>(overview.payDays)
  const [status, setStatus] = useState<string | null>(null)
  const suggestion = [...new Set([...overview.payDays, ...overview.suggestedPayDays])].sort((a, b) => a - b)

  async function save(next: number[]) {
    setStatus('Saving…')
    const { data, response } = await api.PUT('/api/calendar/pay-days', { body: { days: next } })
    if (data) {
      setStatus(null)
      setOpen(false)
      onSaved()
    } else {
      setStatus(isDemo ? 'Setting pay days needs the real app (the demo has no server).' : `Could not save (HTTP ${response.status}).`)
    }
  }

  return (
    <div className="space-y-2 text-xs text-ink-2">
      <p>
        {overview.payDays.length > 0 ? `Periods start on your pay days: ${list(overview.payDays)}.` : 'Periods are calendar months.'}{' '}
        {!open && (
          <button type="button" onClick={() => setOpen(true)} className="text-bar underline">
            {overview.payDays.length > 0 ? 'Change' : 'Set pay days'}
          </button>
        )}
      </p>
      {!open && overview.suggestedPayDays.length > 0 && (
        <p className="flex items-center justify-between gap-2 rounded-lg bg-bar-track px-3 py-2">
          <span>
            Your confirmed income arrives around {overview.suggestedPayDays.length === 1 ? 'day' : 'days'} {list(overview.suggestedPayDays)}. Start periods on {suggestion.length === 1 ? 'day' : 'days'} {list(suggestion)}?
          </span>
          <button type="button" onClick={() => void save(suggestion)} className={primary}>
            Use
          </button>
        </p>
      )}
      {open && (
        <div className="space-y-2">
          <div role="group" aria-label="Pay days" className="grid grid-cols-7 gap-1">
            {Array.from({ length: 31 }, (_, i) => i + 1).map((d) => (
              <button
                key={d}
                type="button"
                aria-pressed={days.includes(d)}
                onClick={() => setDays(days.includes(d) ? days.filter((x) => x !== d) : [...days, d].sort((a, b) => a - b))}
                className={`h-9 rounded-lg text-sm tabular-nums ${days.includes(d) ? 'bg-bar font-medium text-white' : 'text-ink ring-1 ring-hairline hover:bg-page'}`}
              >
                {d}
              </button>
            ))}
          </div>
          <p className="text-muted">
            The days money usually arrives. In a shorter month, a later day means its last day. Money that comes a day early,
            before a weekend, falls in the period before: pick a range to see those days together. None chosen: calendar months.
          </p>
          <div className="flex items-center gap-2">
            <button type="button" onClick={() => void save(days)} disabled={list(days) === list(overview.payDays)} className={primary}>
              Save
            </button>
            <button
              type="button"
              onClick={() => {
                setDays(overview.payDays)
                setStatus(null)
                setOpen(false)
              }}
              className={secondary}
            >
              Cancel
            </button>
          </div>
        </div>
      )}
      {status && <p role="status">{status}</p>}
    </div>
  )
}
