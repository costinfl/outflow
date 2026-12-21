import { useEffect, useLayoutEffect, useRef, useState, type CSSProperties } from 'react'
import { Link, useSearchParams } from 'react-router'
import { api } from '../api/client'
import type { Category, MonthSummary, TransactionList, TransactionView } from '../api/types'
import { AccountsFilter } from '../home/AccountsFilter'
import { CurrencySwitch } from '../home/CurrencySwitch'
import { useAccountsFilter } from '../lib/accounts'
import { byDay, monthGrid, monthsBetween, parseDay, type Day } from '../lib/calendar'
import { formatCompact, formatMoney, formatMonth, formatWeekday } from '../lib/format'
import { card } from '../lib/ui'
import { useApi, type Loadable } from '../lib/useApi'
import { TransactionRow } from '../transactions/TransactionsPage'
import { isOwnTransfer, isRecurring, RecurringIcon, TransactionIcons, TransferIcon } from './TransactionIcons'

/** The last answer stays while the next one loads, so a filter change or an edit never blanks the calendar. */
function useKept<T>(state: Loadable<T>): T | undefined {
  const kept = useRef<T | undefined>(undefined)
  if (state.kind === 'ok') kept.current = state.data
  return kept.current
}

/**
 * When money moves (CP8.1): every month with data in one scroll, oldest first, opened at the latest. Month heights
 * depend only on the calendar, so months can load as they come near without anything jumping. A day opens its
 * transactions beside the calendar, or in a sheet on phones.
 */
export function CalendarPage() {
  const [params, setParams] = useSearchParams()
  const { query, key } = useAccountsFilter()
  const day = parseDay(params.get('day'))
  const [version, setVersion] = useState(0)
  const summary = useApi<MonthSummary>(`calendar:${key}`, () => api.GET('/api/insights/month', { params: { query } }))
  const s = useKept(summary)
  const categories = useApi<Category[]>('categories', () => api.GET('/api/categories'))

  const available = s?.availableMonths ?? []
  const first = available[0]
  const last = available.at(-1)
  const months = first && last ? monthsBetween(first, last) : []

  // The filters and legend stay on screen: the calendar opens far below the top of the page. The month headings stick
  // right under them, so they need this bar's height.
  const bar = useRef<HTMLDivElement>(null)
  const [barHeight, setBarHeight] = useState(0)
  useLayoutEffect(() => {
    const measure = () => setBarHeight(bar.current?.offsetHeight ?? 0)
    measure()
    if (!bar.current) return
    const resized = new ResizeObserver(measure)
    resized.observe(bar.current)
    return () => resized.disconnect()
  }, [s != null])

  const scrollTo = (month: string) => document.getElementById(`month-${month}`)?.scrollIntoView({ block: 'start' })
  // Opens at the day in the URL (coming back from a list), else at the latest month; again when the filter moves the
  // first month, as everything below it moved.
  useLayoutEffect(() => {
    if (!last) return
    const wanted = day?.slice(0, 7)
    scrollTo(wanted && months.includes(wanted) ? wanted : last)
  }, [first, last])

  // Phones: the sheet covers the lower part, so the chosen week moves up to stay visible above it.
  useEffect(() => {
    if (day && !window.matchMedia('(min-width: 64rem)').matches) document.getElementById(`day-${day}`)?.scrollIntoView({ block: 'start' })
  }, [day])

  const openDay = (d: string | null) => {
    const next = new URLSearchParams(params)
    if (d) next.set('day', d)
    else next.delete('day')
    setParams(next, { replace: true })
  }
  const closeDay = () => {
    if (day) document.getElementById(`day-${day}`)?.focus({ preventScroll: true })
    openDay(null)
  }

  if (summary.kind === 'error')
    return (
      <p role="alert" className="py-12 text-center text-bad">
        Could not load the calendar ({summary.message}).
      </p>
    )

  return (
    <div className="space-y-4" style={{ '--bar': `${barHeight}px` } as CSSProperties}>
      <h1 className="text-2xl font-semibold text-ink">Calendar</h1>
      <div ref={bar} className="sticky top-0 z-[6] space-y-2 bg-page pt-2 lg:flex lg:flex-wrap lg:items-center lg:gap-x-6 lg:space-y-0">
        <AccountsFilter />
        {s && (
          <CurrencySwitch
            currency={s.currency}
            currencies={s.currencies}
            onChange={(c) => {
              const next = new URLSearchParams(params)
              next.set('currency', c)
              setParams(next)
            }}
          />
        )}
        <ul aria-label="Legend" className="flex flex-wrap gap-x-4 gap-y-1 text-xs text-ink-2">
          <li className="flex items-center gap-1.5">
            <RecurringIcon label="" /> Recurring
          </li>
          <li className="flex items-center gap-1.5">
            <TransferIcon label="" /> Between my accounts
          </li>
        </ul>
      </div>
      {!s && <p className="py-12 text-center text-muted">Loading…</p>}
      {s && months.length === 0 && (
        <p className="py-8 text-center text-ink-2">
          No transactions here yet.{' '}
          <Link to="/upload" className="text-bar underline">
            Upload a statement
          </Link>{' '}
          to see them in the calendar.
        </p>
      )}
      {s && months.length > 0 && (
        <>
          <div className="lg:grid lg:grid-cols-[minmax(0,1fr)_21rem] lg:items-start lg:gap-6">
            <div className={`space-y-6 ${day ? 'pb-[70dvh] lg:pb-0' : ''}`}>
              {months.map((m) => (
                <Month key={m} month={m} version={version} selected={day} onDay={openDay} onLatest={m === last ? undefined : () => scrollTo(last!)} />
              ))}
            </div>
            <aside
              aria-label="Day"
              className={
                day
                  ? 'fixed inset-x-0 bottom-0 z-20 max-h-[70dvh] overflow-y-auto overscroll-contain rounded-t-2xl bg-page p-4 pb-[calc(1rem+env(safe-area-inset-bottom))] shadow-[0_-8px_32px_rgb(0_0_0/0.2)] ring-1 ring-hairline lg:sticky lg:top-[calc(var(--bar)+1rem)] lg:max-h-[calc(100dvh-var(--bar)-2rem)] lg:rounded-2xl lg:bg-surface lg:pb-4 lg:shadow-card'
                  : 'hidden lg:sticky lg:top-[calc(var(--bar)+1rem)] lg:block'
              }
            >
              {day ? (
                <DayPanel
                  key={day}
                  day={day}
                  version={version}
                  categories={categories.kind === 'ok' ? categories.data : []}
                  onChanged={() => setVersion((v) => v + 1)}
                  onClose={closeDay}
                />
              ) : (
                <p className={`${card} text-sm text-muted`}>Choose a day to see its transactions.</p>
              )}
            </aside>
          </div>
        </>
      )}
    </div>
  )
}

const WEEKDAYS = ['2024-01-01', '2024-01-02', '2024-01-03', '2024-01-04', '2024-01-05', '2024-01-06', '2024-01-07']

/** One month's grid. Its transactions are asked for once it comes within a screen of the visible part. */
function Month({ month, version, selected, onDay, onLatest }: {
  month: string
  version: number
  selected: string | null
  onDay: (day: string) => void
  onLatest?: () => void
}) {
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
        <LoadedMonth month={month} version={version} selected={selected} onDay={onDay} />
      ) : (
        <Grid month={month} days={new Map()} selected={null} onDay={onDay} />
      )}
    </section>
  )
}

type MonthProps = { month: string; selected: string | null; onDay: (day: string) => void }

function LoadedMonth({ version, ...props }: MonthProps & { version: number }) {
  const { query, key } = useAccountsFilter()
  const state = useApi<TransactionList>(`calendar:${props.month}:${key}:${version}`, () =>
    api.GET('/api/transactions', { params: { query: { month: props.month, ...query } } }),
  )
  const list = useKept(state)
  return (
    <div aria-busy={state.kind === 'loading'}>
      {state.kind === 'error' && (
        <p role="alert" className="text-sm text-bad">
          Could not load this month ({state.message}).
        </p>
      )}
      <Grid {...props} days={byDay(state.kind === 'error' ? [] : (list?.items ?? []))} />
    </div>
  )
}

const ENTRIES = 3
const cell = 'flex h-16 min-w-0 scroll-mt-[calc(var(--bar)+4rem)] flex-col gap-0.5 overflow-hidden border-b border-hairline p-1 text-left lg:h-28 lg:p-1.5'

function Grid({ month, days, selected, onDay }: MonthProps & { days: Map<string, Day<TransactionView>> }) {
  return (
    <div className="grid grid-cols-7">
      {monthGrid(month).map((date, i) => {
        if (!date) return <div key={i} className={cell} />
        const d = days.get(date)
        const number = <span className={`text-xs tabular-nums ${d ? 'text-ink-2' : 'text-muted'}`}>{Number(date.slice(8))}</span>
        if (!d)
          return (
            <div key={date} className={cell}>
              {number}
            </div>
          )
        return (
          <button
            key={date}
            id={`day-${date}`}
            type="button"
            aria-pressed={selected === date}
            aria-label={dayLabel(date, d)}
            onClick={() => onDay(date)}
            className={`${cell} ${selected === date ? 'bg-bar-track ring-2 ring-bar ring-inset' : 'hover:bg-surface'}`}
          >
            {number}
            <PhoneDay d={d} />
            <DesktopDay d={d} />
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

/** One day's transactions: the same rows, edits and total as the Transactions screen. */
function DayPanel({ day, version, categories, onChanged, onClose }: {
  day: string
  version: number
  categories: Category[]
  onChanged: () => void
  onClose: () => void
}) {
  const { query, key, withFilters } = useAccountsFilter()
  const heading = useRef<HTMLHeadingElement>(null)
  const state = useApi<TransactionList>(`day:${day}:${key}:${version}`, () =>
    api.GET('/api/transactions', { params: { query: { from: day, to: day, ...query } } }),
  )
  const list = useKept(state)
  useEffect(() => heading.current?.focus({ preventScroll: true }), [])
  return (
    <div className="space-y-3" onKeyDown={(e) => e.key === 'Escape' && onClose()}>
      <header className="flex items-center justify-between gap-3">
        <h2 ref={heading} tabIndex={-1} className="text-base font-semibold text-ink outline-none">
          {formatWeekday(day, true)}
        </h2>
        <button type="button" onClick={onClose} aria-label="Close" className="-m-2 size-10 text-xl leading-none text-muted hover:text-ink">
          ×
        </button>
      </header>
      {state.kind === 'error' ? (
        <p role="alert" className="text-sm text-bad">
          Could not load this day ({state.message}).
        </p>
      ) : !list ? (
        <p className="text-sm text-muted">Loading…</p>
      ) : (
        <>
          <p className="text-sm text-ink-2">
            {list.count} {list.count === 1 ? 'transaction' : 'transactions'} · net{' '}
            <span className="font-semibold text-ink tabular-nums">{formatMoney(list.totalMinor, list.currency)}</span>
          </p>
          {list.items.length > 0 && (
            <ul className="divide-y divide-hairline rounded-2xl bg-surface ring-1 ring-hairline">
              {list.items.map((t) => (
                <TransactionRow key={t.id} t={t} categories={categories} onChanged={onChanged} />
              ))}
            </ul>
          )}
          <Link to={withFilters(`/transactions?from=${day}&to=${day}`, { period: false })} className="inline-block text-sm text-bar underline">
            Open in Transactions
          </Link>
        </>
      )}
    </div>
  )
}
