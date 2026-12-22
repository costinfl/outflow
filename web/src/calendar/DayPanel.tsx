import { useEffect, useRef } from 'react'
import { Link } from 'react-router'
import { api } from '../api/client'
import type { Category, ExpectedCharge, TransactionList } from '../api/types'
import { useAccountsFilter } from '../lib/accounts'
import { formatMoney, formatWeekday } from '../lib/format'
import { useApi, useKept } from '../lib/useApi'
import { ExpectedList } from './ExpectedList'
import { TransactionRow } from '../transactions/TransactionsPage'

/** One day's transactions: the same rows, edits and total as the Transactions screen. */
export function DayPanel({ day, version, categories, expected, currency, onChanged, onClose }: {
  day: string
  version: number
  categories: Category[]
  /** What is still to come on this day. */
  expected: ExpectedCharge[]
  currency: string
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
  // On the window: saving an edit removes the button that had the focus, and Escape must still close the day.
  const close = useRef(onClose)
  close.current = onClose
  useEffect(() => {
    const escape = (e: KeyboardEvent) => e.key === 'Escape' && !document.querySelector('dialog[open]') && close.current()
    window.addEventListener('keydown', escape)
    return () => window.removeEventListener('keydown', escape)
  }, [])
  return (
    <div className="space-y-3">
      <header className="flex items-center justify-between gap-3">
        <h2 ref={heading} tabIndex={-1} className="text-base font-semibold text-ink outline-none!">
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
          {(list.count > 0 || expected.length === 0) && (
            <p className="text-sm text-ink-2">
              {list.count} {list.count === 1 ? 'transaction' : 'transactions'} · net{' '}
              <span className="font-semibold text-ink tabular-nums">{formatMoney(list.totalMinor, list.currency)}</span>
            </p>
          )}
          {list.items.length > 0 && (
            <ul className="divide-y divide-hairline rounded-2xl bg-surface ring-1 ring-hairline">
              {list.items.map((t) => (
                <TransactionRow key={t.id} t={t} categories={categories} onChanged={onChanged} />
              ))}
            </ul>
          )}
          {list.count > 0 && (
            <Link to={withFilters(`/transactions?from=${day}&to=${day}`, { period: false })} className="inline-block text-sm text-bar underline">
              Open in Transactions
            </Link>
          )}
        </>
      )}
      {expected.length > 0 && (
        <section>
          <h3 className="mb-1 text-xs font-medium text-muted">Expected, not in your statements yet</h3>
          <ExpectedList items={expected} currency={currency} />
        </section>
      )}
    </div>
  )
}
