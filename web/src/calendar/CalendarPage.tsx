import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState, type CSSProperties } from 'react'
import { Link, useSearchParams } from 'react-router'
import { api } from '../api/client'
import type { CalendarOverview, Category, ExpectedCharge, PeriodStats } from '../api/types'
import { AccountsFilter } from '../home/AccountsFilter'
import { CurrencySwitch } from '../home/CurrencySwitch'
import { useAccountsFilter } from '../lib/accounts'
import { addDays, clampDay, countDays, expectedIn, monthGrid, monthsBetween, parseDay, payPeriod, shownDays, type Days } from '../lib/calendar'
import { formatDay } from '../lib/format'
import { useApi, useKept } from '../lib/useApi'
import { DayPanel } from './DayPanel'
import { Month } from './MonthGrid'
import { PeriodBar, PeriodPanel, type PeriodControls } from './PeriodPanel'
import { MarkLegend } from '../marks/MarkLegend'
import { useMarks } from '../marks/MarksProvider'

const NOTHING: ExpectedCharge[] = []

/** The longest range the API takes at once. */
const MAX_DAYS = 366

/** Narrower than Tailwind's `lg`, where the panel is a sheet over the calendar. */
const isPhone = () => !window.matchMedia('(min-width: 64rem)').matches

/** The value once it has stopped changing: scrolling passes many periods, only the one stopped at is asked for. */
function useSettled(value: string, ms: number): string {
  const [settled, setSettled] = useState(value)
  useEffect(() => {
    const timer = setTimeout(() => setSettled(value), ms)
    return () => clearTimeout(timer)
  }, [value, ms])
  return settled
}

/**
 * The day the reader is looking at: the middle of the week on a line across the screen. The line is the middle, but
 * moves to the edge near the page's ends, so the first and last weeks can be reached too.
 */
function dayInView(months: string[]): string | null {
  const half = window.innerHeight / 2
  const above = window.scrollY
  const below = document.documentElement.scrollHeight - window.innerHeight - above
  const line = above < half ? above : below < half ? 2 * half - below : half
  for (const month of months) {
    const section = document.getElementById(`month-${month}`)
    const box = section?.getBoundingClientRect()
    if (!box || box.bottom < line) continue
    const grid = section!.querySelector('[data-grid]')!.getBoundingClientRect()
    const cells = monthGrid(month)
    const rows = cells.length / 7
    const row = Math.min(rows - 1, Math.max(0, Math.floor(((line - grid.top) / grid.height) * rows)))
    const week = cells.slice(row * 7, row * 7 + 7).filter((d) => d !== null)
    return week[Math.floor((week.length - 1) / 2)] ?? null
  }
  const last = months.at(-1)
  return last ? (monthGrid(last).filter((d) => d !== null).at(-1) ?? null) : null
}

/**
 * When money moves (CP8.1): every month with data in one scroll, oldest first, opened at the latest. Month heights
 * depend only on the calendar, so months can load as they come near without anything jumping. A day opens its
 * transactions beside the calendar, or in a sheet on phones.
 *
 * The period in focus (CP8.2) is the pay period being looked at: it follows the scroll, or ‹ › moves both. A range the
 * user picked stays in focus until dropped. The URL keeps it (?on=, or ?from=&to= when picked), so Back returns to it.
 */
export function CalendarPage() {
  const [params, setParams] = useSearchParams()
  const { query, key } = useAccountsFilter()
  const day = parseDay(params.get('day'))
  const from = parseDay(params.get('from'))
  const to = parseDay(params.get('to'))
  const picked: Days | null = from && to && from <= to && countDays({ from, to }) <= MAX_DAYS ? { from, to } : null

  const marks = useMarks()
  const [edits, setEdits] = useState(0)
  // Both only grow, so any edit or change of a mark asks again for what is shown.
  const version = edits + marks.version
  const [payDaysVersion, setPayDaysVersion] = useState(0)
  const [focus, setFocus] = useState<string | null>(() => day ?? parseDay(params.get('on')))
  const [picking, setPicking] = useState<{ first?: string; problem?: string } | null>(null)
  const [expanded, setExpanded] = useState(false)

  const state = useApi<CalendarOverview>(`calendar:${key}:${payDaysVersion}`, () => api.GET('/api/calendar', { params: { query } }))
  const c = useKept(state)
  const categories = useApi<Category[]>('categories', () => api.GET('/api/categories'))

  const expectedState = useApi<ExpectedCharge[]>(`expected:${key}:${version}`, () => api.GET('/api/calendar/expected', { params: { query } }))
  const coming = useKept(expectedState) ?? NOTHING
  const data: Days | null = c?.firstDay && c.lastDay ? { from: c.firstDay, to: c.lastDay } : null
  const latest = data?.to.slice(0, 7)
  const reach: Days | null = c && data ? shownDays(data, coming, c.payDays) : null
  const until = reach?.to ?? ''
  // The calendar ends with the next pay period, and so does what is expected in it.
  const expected = useMemo(() => coming.filter((e) => e.date <= until), [coming, until])
  // Each month gets the same list while nothing changed, so scrolling does not redraw it.
  const expectedByMonth = useMemo(() => {
    const months = new Map<string, ExpectedCharge[]>()
    for (const e of expected) months.set(e.date.slice(0, 7), [...(months.get(e.date.slice(0, 7)) ?? []), e])
    return months
  }, [expected])

  const first = reach?.from.slice(0, 7)
  const last = reach?.to.slice(0, 7)
  const months = first && last ? monthsBetween(first, last) : []
  const focusDay = reach && clampDay(focus ?? data!.to, reach)
  const period = picked ?? (c && focusDay ? payPeriod(focusDay, c.payDays) : null)

  const wanted = period ? `${period.from}:${period.to}` : ''
  const settled = useSettled(wanted, 250)
  // The first period is asked for at once, there is nothing to wait for.
  const [statsFrom, statsTo] = (settled || wanted).split(':')
  const statsState = useApi<PeriodStats>(`stats:${statsFrom}:${statsTo}:${key}:${version}`, () =>
    statsFrom && statsTo
      ? api.GET('/api/calendar/stats', { params: { query: { from: statsFrom, to: statsTo, ...query } } })
      : new Promise(() => {}),
  )
  const stats = useKept(statsState)
  const stale = statsState.kind === 'loading' || (settled || wanted) !== wanted

  const change = useCallback(
    (edit: (p: URLSearchParams) => void) =>
      setParams(
        (previous) => {
          const next = new URLSearchParams(previous)
          edit(next)
          return next
        },
        { replace: true },
      ),
    [setParams],
  )

  // Where the reader stopped goes into the URL, so coming back from a list opens the same period.
  useEffect(() => {
    if (picked || !focus || settled !== wanted || !focusDay || params.get('on') === focusDay) return
    change((p) => p.set('on', focusDay))
  }, [settled, wanted, focusDay, picked != null])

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
  }, [c != null])

  // Scrolling by the page itself must not move the focus: near the page's ends a period cannot reach the middle.
  const ownScrollUntil = useRef(0)
  const reveal = useCallback((id: string, block: ScrollLogicalPosition) => {
    ownScrollUntil.current = performance.now() + 200
    document.getElementById(id)?.scrollIntoView({ block })
  }, [])
  const revealPeriod = (p: Days) => {
    if (!reach) return
    const visible = { from: clampDay(p.from, reach), to: clampDay(p.to, reach) }
    reveal(`day-${addDays(visible.from, Math.floor(countDays(visible) / 2))}`, 'center')
  }

  // Opens at the days in the URL (coming back from a list), else at the latest month; again when the filter moves the
  // first month, as everything below it moved.
  useLayoutEffect(() => {
    if (!last || !period) return
    if (day && isPhone()) reveal(`day-${day}`, 'start')
    else if (picked || focus) revealPeriod(period)
    else reveal(`month-${latest}`, 'start')
  }, [first, last])

  // Phones: the sheet covers the lower part, so the chosen week moves up to stay visible above it.
  useEffect(() => {
    if (day && isPhone()) reveal(`day-${day}`, 'start')
  }, [day])

  const monthsKey = months.join()
  useEffect(() => {
    if (picked || !monthsKey) return
    let frame = 0
    const follow = () => {
      if (performance.now() < ownScrollUntil.current) return
      cancelAnimationFrame(frame)
      frame = requestAnimationFrame(() => {
        const seen = dayInView(monthsKey.split(','))
        if (seen) setFocus(seen)
      })
    }
    window.addEventListener('scroll', follow, { passive: true })
    return () => {
      cancelAnimationFrame(frame)
      window.removeEventListener('scroll', follow)
    }
  }, [monthsKey, picked != null])

  useEffect(() => {
    if (!picking) return
    const cancel = (e: KeyboardEvent) => e.key === 'Escape' && setPicking(null)
    window.addEventListener('keydown', cancel)
    return () => window.removeEventListener('keydown', cancel)
  }, [picking != null])

  const tapDay = (date: string) => {
    if (!picking) {
      if (!picked) setFocus(date)
      change((p) => p.set('day', date))
      return
    }
    if (!picking.first) return setPicking({ first: date })
    const range = date < picking.first ? { from: date, to: picking.first } : { from: picking.first, to: date }
    if (countDays(range) > MAX_DAYS) return setPicking({ ...picking, problem: 'That is more than a year: choose a closer day.' })
    setPicking(null)
    change((p) => {
      p.set('from', range.from)
      p.set('to', range.to)
      p.delete('on')
    })
  }
  // The months are redrawn only when their own props change, so the function they get stays the same one.
  const latestTap = useRef(tapDay)
  latestTap.current = tapDay
  const onDay = useCallback((date: string) => latestTap.current(date), [])
  const showLatest = () => {
    if (!data) return
    if (!picked) setFocus(data.to)
    reveal(`month-${latest}`, 'start')
  }
  const latestShow = useRef(showLatest)
  latestShow.current = showLatest
  const onLatest = useCallback(() => latestShow.current(), [])

  const closeDay = () => {
    if (day) document.getElementById(`day-${day}`)?.focus({ preventScroll: true })
    change((p) => p.delete('day'))
  }
  const step = (date: string) => {
    if (!c || !reach) return
    const next = payPeriod(date, c.payDays)
    setFocus(clampDay(next.from, reach))
    revealPeriod(next)
  }

  if (state.kind === 'error')
    return (
      <p role="alert" className="py-12 text-center text-bad">
        Could not load the calendar ({state.message}).
      </p>
    )

  const controls: PeriodControls | null = period &&
    reach && {
      period,
      picked: picked != null,
      expected: expectedIn(expected, period),
      ahead: period.from > data!.to,
      currency: c!.currency,
      ...(period.from > reach.from ? { onPrevious: () => step(addDays(period.from, -1)) } : {}),
      ...(period.to < reach.to ? { onNext: () => step(addDays(period.to, 1)) } : {}),
      onPick: () => {
        setExpanded(false)
        setPicking({})
        change((p) => p.delete('day'))
      },
      onUnpick: () => {
        if (picked) setFocus(picked.from)
        change((p) => ['from', 'to'].forEach((k) => p.delete(k)))
      },
    }
  // While a range is being chosen, its first day is all that is in focus.
  const shown = picking ? (picking.first ? { from: picking.first, to: picking.first } : null) : period

  return (
    <div className="space-y-4" style={{ '--bar': `${barHeight}px` } as CSSProperties}>
      <h1 className="text-2xl font-semibold text-ink">Calendar</h1>
      <div ref={bar} className="sticky top-0 z-[6] space-y-2 bg-page pt-2 lg:flex lg:flex-wrap lg:items-center lg:gap-x-6 lg:space-y-0">
        <AccountsFilter />
        {c && (
          <CurrencySwitch
            currency={c.currency}
            currencies={c.currencies}
            onChange={(currency) => {
              const next = new URLSearchParams(params)
              next.set('currency', currency)
              setParams(next)
            }}
          />
        )}
        {picking ? (
          <p role="status" className="flex items-center justify-between gap-3 rounded-lg bg-bar-track px-3 py-2 text-sm text-ink lg:flex-1">
            <span>
              {picking.problem ?? (picking.first ? `From ${formatDay(picking.first)}: now choose the last day.` : 'Choose the first day.')}
            </span>
            <button type="button" onClick={() => setPicking(null)} className="text-bar underline">
              Cancel
            </button>
          </p>
        ) : (
          <MarkLegend expected={expected.length > 0} />
        )}
      </div>
      {!c && <p className="py-12 text-center text-muted">Loading…</p>}
      {c && !reach && (
        <p className="py-8 text-center text-ink-2">
          No transactions here yet.{' '}
          <Link to="/upload" className="text-bar underline">
            Upload a statement
          </Link>{' '}
          to see them in the calendar.
        </p>
      )}
      {c && controls && (
        <div className="lg:grid lg:grid-cols-[minmax(0,1fr)_21rem] lg:items-start lg:gap-6">
          <div className={`space-y-6 lg:pb-0 ${day ? 'pb-[70dvh]' : 'pb-14'}`}>
            {months.map((m) => {
              const shares = shown && shown.from.slice(0, 7) <= m && m <= shown.to.slice(0, 7)
              return (
                <Month
                  key={m}
                  month={m}
                  version={version}
                  selected={day?.startsWith(m) ? day : null}
                  focusFrom={shares ? shown.from : ''}
                  focusTo={shares ? shown.to : ''}
                  picking={picking != null}
                  expected={expectedByMonth.get(m)}
                  currency={c.currency}
                  onDay={onDay}
                  onLatest={m === latest ? undefined : onLatest}
                />
              )
            })}
          </div>
          <aside
            aria-label={day ? 'Day' : 'Period'}
            className={`fixed inset-x-0 bottom-0 z-20 max-h-[70dvh] overflow-y-auto overscroll-contain rounded-t-2xl bg-surface p-4 pb-[calc(1rem+env(safe-area-inset-bottom))] shadow-[0_-8px_32px_rgb(0_0_0/0.2)] ring-1 ring-hairline lg:sticky lg:top-[calc(var(--bar)+1rem)] lg:block lg:max-h-[calc(100dvh-var(--bar)-2rem)] lg:rounded-2xl lg:pb-4 lg:shadow-card ${day || expanded ? '' : 'hidden'}`}
          >
            {day ? (
              <DayPanel
                key={day}
                day={day}
                version={version}
                categories={categories.kind === 'ok' ? categories.data : []}
                expected={expected.filter((e) => e.date === day)}
                currency={c.currency}
                onChanged={() => setEdits((v) => v + 1)}
                onClose={closeDay}
              />
            ) : (
              <PeriodPanel
                c={controls}
                stats={stats}
                state={statsState}
                stale={stale}
                overview={c}
                onPayDays={() => setPayDaysVersion((v) => v + 1)}
                onClose={() => setExpanded(false)}
              />
            )}
          </aside>
          {!day && !expanded && !picking && <PeriodBar c={controls} stats={stats} stale={stale} onOpen={() => setExpanded(true)} />}
        </div>
      )}
    </div>
  )
}
