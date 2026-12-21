import { memo, useEffect, useMemo, useRef, useState } from 'react'
import { api } from '../api/client'
import type { TransactionList, TransactionView } from '../api/types'
import { useAccountsFilter } from '../lib/accounts'
import { byDay, monthGrid, type Day } from '../lib/calendar'
import { formatCompact, formatMoney, formatMonth, formatWeekday } from '../lib/format'
import { useApi, useKept } from '../lib/useApi'
import { isOwnTransfer, isRecurring, RecurringIcon, TransactionIcons, TransferIcon } from './TransactionIcons'

const WEEKDAYS = ['2024-01-01', '2024-01-02', '2024-01-03', '2024-01-04', '2024-01-05', '2024-01-06', '2024-01-07']

type GridProps = {
  month: string
  /** The day whose transactions are open. */
  selected: string | null
  /** The days in focus that this month shares, "" when none: plain strings, so scrolling redraws only what changes. */
  focusFrom: string
  focusTo: string
  /** Choosing a range: every day can be tapped, also those without transactions. */
  picking: boolean
  onDay: (day: string) => void
}

/** One month's grid. Its transactions are asked for once it comes within a screen of the visible part. */
export const Month = memo(function Month({ version, onLatest, ...grid }: GridProps & { version: number; onLatest?: () => void }) {
  const { month } = grid
  const section = useRef<HTMLElement>(null)
  const [near, setNear] = useState(false)
  useEffect(() => {
    if (near) return
    const seen = new IntersectionObserver((entries) => entries.some((e) => e.isIntersecting) && setNear(true), { rootMargin: '100% 0px' })
    seen.observe(section.current!)
    return () => seen.disconnect()
  }, [near])

  return (
    <section ref={section} id={`month-${month}`} aria-label={formatMonth(month)} className="scroll-mt-[var(--bar)]">
      <div className="sticky top-[var(--bar)] z-[5] bg-page pt-2">
        <div className="flex items-baseline justify-between gap-3 pb-1">
          <h2 className="text-base font-semibold text-ink">{formatMonth(month)}</h2>
          {onLatest && (
            <button type="button" onClick={onLatest} className="text-xs text-bar underline">
              Latest
            </button>
          )}
        </div>
        <div aria-hidden className="grid grid-cols-7 border-b border-hairline pb-1 text-center text-[11px] text-muted">
          {WEEKDAYS.map((d) => (
            <span key={d}>{formatWeekday(d)}</span>
          ))}
        </div>
      </div>
      {near ? (
        <LoadedMonth version={version} {...grid} />
      ) : (
        <Grid {...grid} days={NONE} />
      )}
    </section>
  )
})

const NONE = new Map<string, Day<TransactionView>>()

function LoadedMonth({ version, ...props }: GridProps & { version: number }) {
  const { query, key } = useAccountsFilter()
  const state = useApi<TransactionList>(`calendar:${props.month}:${key}:${version}`, () =>
    api.GET('/api/transactions', { params: { query: { month: props.month, ...query } } }),
  )
  const list = useKept(state)
  const days = useMemo(() => byDay(list?.items ?? []), [list])
  return (
    <div aria-busy={state.kind === 'loading'}>
      {state.kind === 'error' && (
        <p role="alert" className="text-sm text-bad">
          Could not load this month ({state.message}).
        </p>
      )}
      <Grid {...props} days={state.kind === 'error' ? NONE : days} />
    </div>
  )
}

const ENTRIES = 3
const cell = 'flex h-16 min-w-0 scroll-mt-[calc(var(--bar)+4rem)] flex-col gap-0.5 overflow-hidden border-b border-hairline p-1 text-left lg:h-28 lg:p-1.5'

function Grid({ month, days, selected, focusFrom, focusTo, picking, onDay }: GridProps & { days: Map<string, Day<TransactionView>> }) {
  return (
    <div data-grid className="grid grid-cols-7">
      {monthGrid(month).map((date, i) => {
        if (!date) return <div key={i} className={cell} />
        const d = days.get(date)
        const number = <span className={`text-xs tabular-nums ${d ? 'text-ink-2' : 'text-muted'}`}>{Number(date.slice(8))}</span>
        const inFocus = date >= focusFrom && date <= focusTo
        const tint = selected === date ? 'bg-bar-track ring-2 ring-bar ring-inset' : inFocus ? 'bg-focus' : ''
        if (!d && !picking)
          return (
            <div key={date} id={`day-${date}`} className={`${cell} ${tint}`}>
              {number}
            </div>
          )
        return (
          <button
            key={date}
            id={`day-${date}`}
            type="button"
            aria-pressed={selected === date}
            aria-label={d ? dayLabel(date, d) : formatWeekday(date, true)}
            onClick={() => onDay(date)}
            className={`${cell} ${tint || 'hover:bg-surface'} hover:ring-1 hover:ring-hairline hover:ring-inset`}
          >
            {number}
            {d && <PhoneDay d={d} />}
            {d && <DesktopDay d={d} />}
          </button>
        )
      })}
    </div>
  )
}

function dayLabel(date: string, d: Day<TransactionView>): string {
  const net = d.items[0] ? formatMoney(d.netMinor, d.items[0].currency) : ''
  const kinds = [
    ...(d.items.some(isRecurring) ? ['recurring'] : []),
    ...(d.items.some(isOwnTransfer) ? ['between my accounts'] : []),
  ]
  return [formatWeekday(date, true), `${d.items.length} ${d.items.length === 1 ? 'transaction' : 'transactions'}`, `net ${net}`, ...kinds].join(', ')
}

/** Phones: which kinds of payments there were, and the day's net. */
function PhoneDay({ d }: { d: Day<TransactionView> }) {
  const recurring = d.items.some(isRecurring)
  return (
    <span className="flex min-h-0 flex-1 flex-col justify-between lg:hidden">
      <span className="flex gap-0.5 text-ink-2">
        {recurring && <RecurringIcon />}
        {d.items.some(isOwnTransfer) && <TransferIcon />}
      </span>
      <span className={`truncate text-[11px] leading-4 tabular-nums ${d.netMinor > 0 ? 'text-good' : 'text-ink'}`}>
        {formatCompact(d.netMinor, d.items[0]!.currency)}
      </span>
    </span>
  )
}

/** Desktop: the day's largest transactions by name, rounded; the exact amounts are in the day's list. */
function DesktopDay({ d }: { d: Day<TransactionView> }) {
  // The last line says how many more there are, so one more than fits is never cut without a word.
  const shown = d.items.length > ENTRIES ? d.items.slice(0, ENTRIES - 1) : d.items
  const hidden = d.items.slice(shown.length)
  return (
    <span className="hidden min-w-0 flex-col gap-0.5 lg:flex">
      {shown.map((t) => (
        <span
          key={t.id}
          className={`flex items-center gap-1 rounded px-1 text-[11px] leading-5 ${isOwnTransfer(t) ? 'bg-transfer-track text-transfer' : 'bg-hairline/50 text-ink'}`}
        >
          <TransactionIcons t={t} />
          <span className="min-w-0 flex-1 truncate">{t.merchantName}</span>
          <span className={`tabular-nums ${t.amountMinor > 0 && !isOwnTransfer(t) ? 'text-good' : ''}`}>{formatCompact(t.amountMinor, t.currency)}</span>
        </span>
      ))}
      {hidden.length > 0 && (
        <span className="flex items-center gap-1 px-1 text-[11px] leading-5 text-muted">
          +{hidden.length} more
          {hidden.some(isRecurring) && <RecurringIcon />}
          {hidden.some(isOwnTransfer) && <TransferIcon />}
        </span>
      )}
    </span>
  )
}
