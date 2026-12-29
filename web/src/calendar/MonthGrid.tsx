import { memo, useEffect, useMemo, useRef, useState } from 'react'
import { api } from '../api/client'
import type { ExpectedCharge, Mark, TransactionList, TransactionView } from '../api/types'
import { useAccountsFilter } from '../lib/accounts'
import { byDay, monthGrid, type Day } from '../lib/calendar'
import { formatCompact, formatMoney, formatMonth, formatWeekday } from '../lib/format'
import { useApi, useKept } from '../lib/useApi'
import { MarkIcon, useMarks } from '../marks/MarksProvider'
import { marksOf, markStyle, tintOf } from '../marks/styles'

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
  /** This month's payments and income still to come. */
  expected?: ExpectedCharge[]
  currency: string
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

const NOTHING: ExpectedCharge[] = []
const NO_DAY: Day<TransactionView> = { items: [], netMinor: 0 }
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

function Grid({ month, days, selected, focusFrom, focusTo, picking, expected = NOTHING, currency, onDay }: GridProps & { days: Map<string, Day<TransactionView>> }) {
  const { marks, hidden } = useMarks()
  return (
    <div data-grid className="grid grid-cols-7">
      {monthGrid(month).map((date, i) => {
        if (!date) return <div key={i} className={cell} />
        const due = expected.filter((e) => e.date === date)
        const d = days.get(date) ?? (due.length > 0 ? NO_DAY : undefined)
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
            aria-label={d ? dayLabel(date, d, due, currency, dayMarks(d, marks, hidden)) : formatWeekday(date, true)}
            onClick={() => onDay(date)}
            className={`${cell} ${tint || 'hover:bg-surface'} hover:ring-1 hover:ring-hairline hover:ring-inset`}
          >
            {number}
            {d && <PhoneDay d={d} due={due} currency={currency} marks={dayMarks(d, marks, hidden)} icons={dueMarks(due, marks, hidden)} />}
            {d && <DesktopDay d={d} due={due} currency={currency} marks={marks} hidden={hidden} />}
          </button>
        )
      })}
    </div>
  )
}

type Hidden = ReadonlySet<number>

/** The different marks among some transactions, in the order of the legend. */
function dayMarks(d: { items: TransactionView[] }, marks: Mark[], hidden: Hidden): Mark[] {
  const on = new Set(d.items.flatMap((t) => marksOf(t, marks, hidden)))
  return marks.filter((m) => on.has(m))
}

const recurringMark = (marks: Mark[], hidden: Hidden) => marks.find((m) => m.code === 'RECURRING' && !hidden.has(m.id))

/** What the expected ones of a day are: recurring, or a move between own accounts. */
const dueMarks = (due: ExpectedCharge[], marks: Mark[], hidden: Hidden) =>
  marks.filter(
    (m) =>
      !hidden.has(m.id) &&
      ((m.code === 'RECURRING' && due.some((e) => !e.transfer)) || (m.code === 'OWN_TRANSFER' && due.some((e) => e.transfer))),
  )

function dayLabel(date: string, d: Day<TransactionView>, due: ExpectedCharge[], currency: string, marks: Mark[]): string {
  return [
    formatWeekday(date, true),
    ...(d.items.length > 0
      ? [`${d.items.length} ${d.items.length === 1 ? 'transaction' : 'transactions'}`, `net ${formatMoney(d.netMinor, currency)}`]
      : []),
    ...marks.map((m) => m.name),
    ...due.map((e) => `expected: ${e.name} ${formatMoney(e.amountMinor, currency)}`),
  ].join(', ')
}

type DayProps = { d: Day<TransactionView>; due: ExpectedCharge[]; currency: string; marks: Mark[] }

/** Phones: which kinds of payments there were, and the day's net; in a dashed box when it is all still expected. */
function PhoneDay({ d, due, currency, marks, icons }: DayProps & { icons: Mark[] }) {
  const expectedOnly = d.items.length === 0
  return (
    <span className="flex min-h-0 flex-1 flex-col justify-between lg:hidden">
      <span className="flex gap-0.5 text-ink-2">
        {marks.slice(0, 3).map((m) => (
          <MarkIcon key={m.id} mark={m} />
        ))}
        {icons.filter((m) => !marks.includes(m)).map((m) => (
          <span key={m.id} className="flex opacity-60">
            <MarkIcon mark={m} />
          </span>
        ))}
      </span>
      <span className={`truncate text-[11px] leading-4 tabular-nums ${expectedOnly ? 'self-start rounded border border-dashed border-muted/50 px-0.5 text-muted' : d.netMinor > 0 ? 'text-good' : 'text-ink'}`}>
        {expectedOnly ? formatCompact(due.reduce((sum, e) => sum + e.amountMinor, 0), currency) : formatCompact(d.netMinor, currency)}
      </span>
    </span>
  )
}

/** Desktop: the day's largest transactions by name, rounded; the exact amounts are in the day's list. */
function DesktopDay({ d, due, currency, marks, hidden: off }: DayProps & { hidden: Hidden }) {
  // The last line says how many more there are, so one more than fits is never cut without a word.
  const room = d.items.length + due.length > ENTRIES ? ENTRIES - 1 : ENTRIES
  const shown = d.items.slice(0, room)
  const shownDue = due.slice(0, room - shown.length)
  const hidden = d.items.slice(shown.length)
  const hiddenDue = due.length - shownDue.length
  const recurring = recurringMark(marks, off)
  const transfer = marks.find((m) => m.code === 'OWN_TRANSFER' && !off.has(m.id))
  return (
    <span className="hidden min-w-0 flex-col gap-0.5 lg:flex">
      {shown.map((t) => {
        const own = marksOf(t, marks, off)
        const tint = tintOf(own)
        return (
          <span
            key={t.id}
            style={tint && markStyle(tint.color)}
            className={`flex items-center gap-1 rounded px-1 text-[11px] leading-5 text-ink ${tint ? 'mark-track' : 'bg-hairline/50'}`}
          >
            {own.map((m) => (
              <MarkIcon key={m.id} mark={m} />
            ))}
            <span className="min-w-0 flex-1 truncate">{t.merchantName}</span>
            <span className={`tabular-nums ${t.amountMinor > 0 && !t.transferState ? 'text-good' : ''}`}>{formatCompact(t.amountMinor, t.currency)}</span>
          </span>
        )
      })}
      {shownDue.map((e) => (
        <span
          key={`${e.name}:${e.date}:${e.amountMinor}:${e.subscriptionId ?? ''}`}
          title={`Expected: ${e.name}`}
          className="flex items-center gap-1 rounded border border-dashed border-muted/50 px-[3px] text-[11px] leading-[18px] text-muted"
        >
          {e.transfer ? transfer && <MarkIcon mark={transfer} /> : recurring && <MarkIcon mark={recurring} />}
          <span className="min-w-0 flex-1 truncate">{e.name}</span>
          <span className="tabular-nums">{formatCompact(e.amountMinor, currency)}</span>
        </span>
      ))}
      {hidden.length + hiddenDue > 0 && (
        <span className="flex items-center gap-1 px-1 text-[11px] leading-5 text-muted">
          +{hidden.length + hiddenDue} more
          {dayMarks({ items: hidden }, marks, off).map((m) => (
            <MarkIcon key={m.id} mark={m} />
          ))}
        </span>
      )}
    </span>
  )
}
