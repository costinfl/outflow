import { useRef, useState } from 'react'
import { Link, Navigate, useSearchParams } from 'react-router'
import { ShopTools } from './ShopTools'
import { BetweenAccounts } from '../accounts/BetweenAccounts'
import { api, isDemo } from '../api/client'
import type { Account, Category, TransactionList, TransactionView } from '../api/types'
import { MarkControl } from '../marks/MarkControl'
import { MarkIcon, useMarks } from '../marks/MarksProvider'
import { marksOf } from '../marks/styles'
import { parseAccounts, parseCurrency, useAccountsFilter } from '../lib/accounts'
import { parseDay } from '../lib/calendar'
import { addMonths, cadenceWord, formatDayRange, formatMoney, formatMonth, formatMonthRange } from '../lib/format'
import { useApi } from '../lib/useApi'
import { SplitExpense } from './SplitExpense'

type Scope = 'SPEND' | 'INCOME' | 'ALL'

/**
 * The raw data behind any number (DESIGN: Detail screens, Transactions). Arrives pre-filtered; every filter is a chip
 * that can be removed; the total always equals the rows listed.
 */
export function TransactionsPage() {
  const [params] = useSearchParams()
  // Opened from the menu, without a month or days: nothing is asked of the API until there are some.
  const days = parseDay(params.get('from')) && parseDay(params.get('to'))
  return days || /^\d{4}-\d{2}$/.test(params.get('month') ?? '') ? <PeriodTransactions /> : <LatestMonth />
}

function PeriodTransactions() {
  const [params, setParams] = useSearchParams()
  const month = params.get('month') ?? ''
  // Any run of days (the calendar's) instead of a month: ?from=2026-02-25&to=2026-03-09.
  const from = parseDay(params.get('from'))
  const to = parseDay(params.get('to'))
  const range = from && to ? { from, to } : null
  const months = !range && params.get('months') === '3' ? 3 : 1
  const scope = (params.get('scope')?.toUpperCase() ?? 'ALL') as Scope
  const category = params.get('category')
  const uncategorized = params.get('uncategorized') === '1'
  const merchant = params.get('merchant')
  const recurring = params.get('recurring')
  const subscription = params.get('subscription')
  const transfers = params.get('transfers') === '1'
  const direction = params.get('direction') === 'OUT' ? 'OUT' : params.get('direction') === 'IN' ? 'IN' : null
  const mark = params.get('mark')
  const savings = params.get('savings') === '1'
  const marks = useMarks()
  const q = params.get('q') ?? ''
  const accountIds = parseAccounts(params.get('accounts'))
  const currency = parseCurrency(params.get('currency'))
  const { withFilters } = useAccountsFilter()
  const [search, setSearch] = useState(q)
  const [version, setVersion] = useState(0)

  const categories = useApi<Category[]>('categories', () => api.GET('/api/categories'))
  const accountsState = useApi<Account[]>('accounts', () => api.GET('/api/accounts'))
  const accountList = accountsState.kind === 'ok' ? accountsState.data : []
  const answer = useApi<TransactionList>(`tx:${params.toString()}:${version}:${marks.version}`, () =>
    api.GET('/api/transactions', {
      params: {
        query: {
          ...(range ?? { month, ...(months === 3 ? { months } : {}) }),
          scope,
          ...(category ? { category: Number(category) } : {}),
          ...(uncategorized ? { uncategorized: true } : {}),
          ...(merchant ? { merchant: Number(merchant) } : {}),
          ...(recurring === 'true' || recurring === 'false' ? { recurring: recurring === 'true' } : {}),
          ...(subscription ? { subscription: Number(subscription) } : {}),
          ...(transfers ? { transfers } : {}),
          ...(mark ? { mark: Number(mark) } : {}),
          ...(savings ? { savings } : {}),
          ...(direction ? { direction } : {}),
          ...(q ? { q } : {}),
          ...(accountIds.length > 0 ? { accounts: accountIds } : {}),
          ...(currency ? { currency } : {}),
        },
      },
    }),
  )


  // After an edit the same list stays until the new one is here, so open rows (and their Undo) stay too.
  const kept = useRef<{ filters: string; state: typeof answer }>(undefined)
  if (answer.kind !== 'loading') kept.current = { filters: params.toString(), state: answer }
  const state = answer.kind === 'loading' && kept.current?.filters === params.toString() ? kept.current.state : answer

  const categoryList = categories.kind === 'ok' ? categories.data : []
  const categoryName = (id: number | null | undefined) => categoryList.find((c) => c.id === id)?.name
  const remove = (...keys: string[]) => {
    const next = new URLSearchParams(params)
    keys.forEach((k) => next.delete(k))
    setParams(next)
  }
  const chips: { label: string; keys: string[] }[] = []
  if (scope === 'SPEND') chips.push({ label: 'Spending', keys: ['scope'] })
  if (scope === 'INCOME') chips.push({ label: 'Income', keys: ['scope'] })
  if (category) chips.push({ label: categoryName(Number(category)) ?? `Category ${category}`, keys: ['category'] })
  if (uncategorized) chips.push({ label: 'Uncategorized', keys: ['uncategorized'] })
  if (merchant) {
    const name = state.kind === 'ok' ? state.data.items[0]?.merchantName : undefined
    chips.push({ label: name ?? 'One merchant', keys: ['merchant'] })
  }
  if (recurring === 'true') chips.push({ label: 'Recurring payments', keys: ['recurring'] })
  if (recurring === 'false') chips.push({ label: 'Variable spending', keys: ['recurring'] })
  if (subscription) {
    const name = state.kind === 'ok' ? state.data.items[0]?.merchantName : undefined
    chips.push({ label: name ? `${name} (recurring)` : 'One recurring payment', keys: ['subscription'] })
  }
  if (transfers) chips.push({ label: 'Between my accounts', keys: ['transfers'] })
  if (direction) chips.push({ label: direction === 'OUT' ? 'Money out' : 'Money in', keys: ['direction'] })
  if (savings) chips.push({ label: 'To and from savings', keys: ['savings'] })
  if (mark) chips.push({ label: marks.marks.find((m) => m.id === Number(mark))?.name ?? 'One mark', keys: ['mark'] })
  if (currency) chips.push({ label: currency, keys: ['currency'] })
  if (months === 3) chips.push({ label: '3 months', keys: ['months'] })
  if (q) chips.push({ label: `“${q}”`, keys: ['q'] })
  if (accountIds.length > 0) {
    const names = accountList.filter((a) => accountIds.includes(a.id)).map((a) => a.name)
    chips.push({ label: names.length > 0 ? names.join(' + ') : `${accountIds.length} accounts`, keys: ['accounts'] })
  }

  return (
    <div className="space-y-4">
      <header className="flex items-baseline justify-between gap-3">
        <h1 className="text-2xl font-semibold text-ink">
          {range ? formatDayRange(range.from, range.to) : months === 3 ? formatMonthRange(addMonths(month, -2), month) : formatMonth(month)}
        </h1>
        <Link
          to={range ? withFilters(range.from === range.to ? `/calendar?day=${range.from}` : `/calendar?on=${range.from}`, { period: false }) : `/?month=${month}${accountIds.length > 0 ? `&accounts=${accountIds.join(',')}` : ''}${currency ? `&currency=${currency}` : ''}${months === 3 ? '&months=3' : ''}`}
          className="text-sm text-bar underline"
        >
          {range ? 'Calendar' : 'Overview'}
        </Link>
      </header>

      {chips.length > 0 && (
        <ul aria-label="Filters" className="flex flex-wrap gap-2">
          {chips.map((c) => (
            <li key={c.keys.join()}>
              <button
                type="button"
                onClick={() => remove(...c.keys)}
                className="inline-flex items-center gap-1 rounded-full bg-surface px-3 py-1 text-sm text-ink ring-1 ring-hairline hover:bg-hairline"
                aria-label={`Remove filter ${c.label}`}
              >
                {c.label} <span aria-hidden className="text-muted">×</span>
              </button>
            </li>
          ))}
        </ul>
      )}

      <form
        role="search"
        onSubmit={(e) => {
          e.preventDefault()
          const next = new URLSearchParams(params)
          if (search.trim()) next.set('q', search.trim())
          else next.delete('q')
          setParams(next)
        }}
      >
        <label className="sr-only" htmlFor="tx-search">
          Search by merchant or amount
        </label>
        <input
          id="tx-search"
          type="search"
          value={search}
          onChange={(e) => setSearch(e.target.value)}
          placeholder="Search merchant or amount"
          className="w-full rounded-lg bg-surface px-3 py-2 text-sm text-ink ring-1 ring-hairline placeholder:text-muted"
        />
      </form>

      {state.kind === 'loading' && <p className="text-sm text-muted">Loading…</p>}
      {state.kind === 'error' && (
        <p role="alert" className="text-sm text-bad">
          Could not load transactions ({state.message}).
        </p>
      )}
      {state.kind === 'ok' && (
        <>
          <p className="text-sm text-ink-2">
            {state.data.count} {state.data.count === 1 ? 'transaction' : 'transactions'} ·{' '}
            {scope === 'SPEND' ? 'spent' : scope === 'INCOME' ? 'received' : 'net'}{' '}
            <span className="font-semibold text-ink tabular-nums">{formatMoney(state.data.totalMinor, state.data.currency)}</span>
          </p>
          <DayGroups items={state.data.items} categories={categoryList} onChanged={() => setVersion((v) => v + 1)} />
        </>
      )}
    </div>
  )
}

function DayGroups({ items, categories, onChanged }: { items: TransactionView[]; categories: Category[]; onChanged: () => void }) {
  if (items.length === 0) return <p className="text-sm text-muted">No transactions match these filters.</p>
  const days = new Map<string, TransactionView[]>()
  for (const t of items) days.set(t.bookingDate, [...(days.get(t.bookingDate) ?? []), t])
  const dayFormat = new Intl.DateTimeFormat(undefined, { weekday: 'short', day: 'numeric', month: 'short' })
  return (
    <div className="space-y-4">
      {[...days].map(([day, rows]) => (
        <section key={day} aria-label={day}>
          <h2 className="mb-1 text-xs font-medium tracking-wide text-muted uppercase">{dayFormat.format(new Date(day + 'T00:00'))}</h2>
          <ul className="divide-y divide-hairline rounded-2xl bg-surface ring-1 ring-hairline">
            {rows.map((t) => (
              <TransactionRow key={t.id} t={t} categories={categories} onChanged={onChanged} />
            ))}
          </ul>
        </section>
      ))}
    </div>
  )
}

const SOURCE: Record<string, string> = {
  USER: 'set by you',
  RULE: 'by your rule for this merchant',
  LEARNED: 'learned from your choices',
  KEYWORD: 'guessed from the name',
  MCC: 'from the card network code',
  SYSTEM: 'automatic',
}

/** One transaction, opening to its details and edits; also the rows of the calendar's day. */
export function TransactionRow({ t, categories, onChanged }: { t: TransactionView; categories: Category[]; onChanged: () => void }) {
  const { marks } = useMarks()
  const [open, setOpen] = useState(false)
  const [choice, setChoice] = useState(t.categoryId ?? '')
  // The row stays while its list is asked for again, e.g. after "all from this shop" on another one: follow the answer.
  const [answered, setAnswered] = useState(t.categoryId)
  if (answered !== t.categoryId) {
    setAnswered(t.categoryId)
    setChoice(t.categoryId ?? '')
  }
  const [applyToMerchant, setApplyToMerchant] = useState(false)
  const [status, setStatus] = useState<string | null>(null)
  const category = categories.find((c) => c.id === t.categoryId)

  async function save() {
    if (choice === '') return
    setStatus('Saving…')
    const { data, response } = await api.PUT('/api/transactions/{id}/category', {
      params: { path: { id: t.id } },
      body: { categoryId: Number(choice), applyToMerchant },
    })
    if (data) {
      setStatus(null)
      onChanged()
    } else {
      setStatus(isDemo ? 'Changing categories needs the real app (the demo has no server).' : `Could not save (HTTP ${response.status}).`)
    }
  }

  return (
    <li>
      <button type="button" onClick={() => setOpen(!open)} aria-expanded={open} className="flex w-full items-center justify-between gap-3 px-3 py-2.5 text-left">
        <span className="min-w-0">
          <span className="flex items-center gap-1.5">
            <span className="truncate text-sm font-medium text-ink">{t.merchantName}</span>
            {marksOf(t, marks).map((m) => (
              <MarkIcon key={m.id} mark={m} />
            ))}
            {t.status === 'PENDING' && (
              <span className="shrink-0 rounded-full px-1.5 text-[11px] text-muted ring-1 ring-hairline">Pending</span>
            )}
          </span>
          <span className={`block truncate text-xs ${category ? 'text-muted' : 'text-bad'}`}>{category?.name ?? 'Uncategorized'}</span>
        </span>
        <span className="shrink-0 text-right text-sm text-ink tabular-nums">
          {t.amountMinor > 0 ? '+' : ''}
          {formatMoney(t.amountMinor, t.currency)}
          {t.sharedMinor > 0 && (
            <span className="block text-xs text-muted">your share {formatMoney(-(t.amountMinor + t.sharedMinor), t.currency)}</span>
          )}
          {t.repaidMinor > 0 && <span className="block text-xs text-muted">pays you back</span>}
        </span>
      </button>
      {open && (
        <div className="space-y-2 px-3 pb-3 text-sm">
          <p className="rounded-lg bg-page px-2 py-1.5 font-mono text-xs break-words text-ink-2">{t.description}</p>
          <ShopTools merchantId={t.merchantId} onRenamed={onChanged} />
          <BetweenAccounts t={t} onChanged={onChanged} />
          {t.transferState && (
            <p className="text-xs text-ink-2">
              {t.amountMinor < 0 ? 'Transfer to' : 'Transfer from'} your {t.transferAccountName ?? t.counterpartLabel ?? 'other'} account
              {t.transferState === 'PAIRED' && t.transferCurrency && t.transferCurrency !== t.currency && t.transferAmountMinor != null
                ? ` (${formatMoney(Math.abs(t.transferAmountMinor), t.transferCurrency)} ${t.amountMinor < 0 ? 'arrived' : 'left'} there)`
                : ''}
              {t.transferState === 'PAIRED'
                ? ': both sides found, not counted as spending.'
                : ` (recognised by its IBAN; upload the ${t.transferAccountName ?? t.counterpartLabel ?? 'other'} statement to confirm). Not counted as spending.`}
            </p>
          )}
          {t.repaidMinor > 0 && (
            <p className="text-xs text-ink-2">
              {t.repaidMinor === t.amountMinor ? 'All of this' : `${formatMoney(t.repaidMinor, t.currency)} of this`} pays you back for
              shared expenses (
              <Link to="/splits" className="text-bar underline">
                Splits to settle
              </Link>
              ): it is neither income nor a refund.
            </p>
          )}
          {t.categorySource && <p className="text-xs text-muted">Category {SOURCE[t.categorySource] ?? t.categorySource}.</p>}
          <label className="block text-xs text-ink-2">
            Category
            <select
              value={choice}
              onChange={(e) => setChoice(e.target.value === '' ? '' : Number(e.target.value))}
              className="mt-1 block w-full rounded-lg bg-page px-2 py-1.5 text-sm text-ink ring-1 ring-hairline"
            >
              {!t.categoryId && <option value="">Choose a category</option>}
              {categories.map((c) => (
                <option key={c.id} value={c.id}>
                  {c.name}
                </option>
              ))}
            </select>
          </label>
          <label className="flex items-center gap-2 text-xs text-ink-2">
            <input type="checkbox" checked={applyToMerchant} onChange={(e) => setApplyToMerchant(e.target.checked)} />
            Apply to all from {t.merchantName}, now and in future imports
          </label>
          <button
            type="button"
            onClick={() => void save()}
            disabled={choice === '' || (choice === t.categoryId && !applyToMerchant)}
            className="rounded-lg bg-bar px-3 py-1.5 text-sm font-medium text-white disabled:opacity-40"
          >
            Save
          </button>
          {status && <p className="text-xs text-ink-2">{status}</p>}
          <MarkControl t={t} />
          <Recurring t={t} onChanged={onChanged} />
          <SplitExpense t={t} onChanged={onChanged} />
        </div>
      )}
    </li>
  )
}

type Cadence = 'YEARLY' | 'QUARTERLY' | 'MONTHLY' | 'BIWEEKLY' | 'WEEKLY' | 'DAILY'
const CADENCES: Cadence[] = ['YEARLY', 'QUARTERLY', 'MONTHLY', 'BIWEEKLY', 'WEEKLY', 'DAILY']

/**
 * The transaction's recurring payment, or "Mark as recurring" (DESIGN: Manual add): one charge becomes a confirmed
 * recurring payment with a cadence, e.g. a yearly renewal seen only once so far. Later charges then link by themselves.
 */
function Recurring({ t, onChanged }: { t: TransactionView; onChanged: () => void }) {
  const [open, setOpen] = useState(false)
  const [cadence, setCadence] = useState<Cadence>('YEARLY')
  const [status, setStatus] = useState<string | null>(null)
  const income = t.amountMinor > 0
  if (t.subscriptionId != null) {
    return (
      <p className="text-xs text-ink-2">
        {t.subscriptionState === 'PROPOSED' ? 'Looks like a charge of' : 'A charge of'}{' '}
        <Link to="/recurring" className="text-bar underline">
          {t.subscriptionName}
        </Link>
        {t.subscriptionState === 'PROPOSED' ? ', a possible recurring payment: confirm it in Review.' : '.'}
      </p>
    )
  }
  if (t.transferState || t.amountMinor === 0) return null
  async function mark() {
    setStatus('Saving…')
    const { data, response } = await api.POST('/api/subscriptions', { body: { transactionId: t.id, cadence } })
    if (data) {
      setStatus(null)
      setOpen(false)
      onChanged()
    } else {
      setStatus(isDemo ? 'Marking needs the real app (the demo has no server).' : `Could not save (HTTP ${response.status}).`)
    }
  }
  if (!open)
    return (
      <button type="button" onClick={() => setOpen(true)} className="block text-xs text-bar underline">
        {income ? 'Mark as recurring income' : 'Mark as a recurring payment'}
      </button>
    )
  return (
    <div className="space-y-2 rounded-lg p-2 ring-1 ring-hairline">
      <label className="block text-xs text-ink-2">
        {income ? 'Received' : 'Charged'} how often?
        <select
          value={cadence}
          onChange={(e) => setCadence(e.target.value as Cadence)}
          className="mt-1 block w-full rounded-lg bg-page px-2 py-1.5 text-sm text-ink ring-1 ring-hairline"
        >
          {CADENCES.map((c) => (
            <option key={c} value={c}>
              {cadenceWord(c).replace(/^./, (x) => x.toUpperCase())}
            </option>
          ))}
        </select>
      </label>
      <p className="text-xs text-muted">
        {formatMoney(Math.abs(t.amountMinor), t.currency)} from {t.merchantName}, {cadenceWord(cadence)}. Later ones link by
        themselves, and a different amount asks you first.
      </p>
      <div className="flex items-center gap-2">
        <button type="button" onClick={() => void mark()} className="rounded-lg bg-bar px-3 py-1.5 text-sm font-medium text-white">
          Mark as recurring
        </button>
        <button type="button" onClick={() => setOpen(false)} className="px-1 py-1.5 text-sm text-muted hover:underline">
          Cancel
        </button>
      </div>
      {status && <p className="text-xs text-ink-2">{status}</p>}
    </div>
  )
}

/** Opened from the menu, without a month: go to the latest month that has transactions. */
function LatestMonth() {
  const latest = useApi('latest-month', () => api.GET('/api/insights/month'))
  if (latest.kind === 'loading') return <p className="py-12 text-center text-muted">Loading…</p>
  if (latest.kind === 'ok' && latest.data.availableMonths.length > 0) {
    return <Navigate to={`/transactions?month=${latest.data.month}`} replace />
  }
  return (
    <p className="text-ink-2">
      No transactions yet. <Link to="/upload" className="text-bar underline">Upload a statement</Link> to see them here.
    </p>
  )
}
