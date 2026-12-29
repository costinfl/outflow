import { useState, type ReactNode } from 'react'
import { Link } from 'react-router'
import { api } from '../api/client'
import type { Account, CounterpartView } from '../api/types'
import { title } from '../lib/counterparts'
import { formatDayRange } from '../lib/format'
import { card } from '../lib/ui'
import { useApi, useKept } from '../lib/useApi'
import { CounterpartForm } from './CounterpartForm'

const KIND: Record<Account['kind'], string> = { CURRENT: 'Current account', SAVINGS: 'Savings account', CARD: 'Card' }

/**
 * The user's accounts, and the ones money goes to or comes from (CP9.2): told apart by bank and last four digits, named
 * here once. The full IBAN is never shown: the app does not keep it.
 */
export function AccountsPage() {
  const [version, setVersion] = useState(0)
  const [open, setOpen] = useState<number | null>(null)
  const [search, setSearch] = useState('')
  const accounts = useApi<Account[]>('accounts', () => api.GET('/api/accounts'))
  const state = useApi<CounterpartView[]>(`counterparts:${version}`, () => api.GET('/api/counterparts'))
  const list = useKept(state)
  const saved = () => {
    setOpen(null)
    setVersion((v) => v + 1)
  }

  if (state.kind === 'error')
    return (
      <p role="alert" className="py-12 text-center text-bad">
        Could not load the accounts ({state.message}).
      </p>
    )
  if (!list) return <p className="py-12 text-center text-muted">Loading…</p>

  const item = (c: CounterpartView, note?: ReactNode) => (
    <li key={c.id} className="py-2.5">
      <button type="button" aria-expanded={open === c.id} onClick={() => setOpen(open === c.id ? null : c.id)} className="flex w-full items-center justify-between gap-3 text-left">
        <span className="min-w-0">
          <span className="block truncate text-sm font-medium text-ink">{title(c)}</span>
          <span className="block text-xs text-muted">
            {c.label}
            {c.name && c.holder ? ` · ${c.holder}` : ''} · {c.transactions} {c.transactions === 1 ? 'transaction' : 'transactions'}, last {formatDayRange(c.lastDate, c.lastDate)}
          </span>
          {note}
        </span>
        <span className="shrink-0 text-xs text-bar underline">{open === c.id ? 'Close' : c.name || c.belongs ? 'Change' : 'Name it'}</span>
      </button>
      {open === c.id && (
        <div className="mt-3 rounded-lg p-3 ring-1 ring-hairline">
          <CounterpartForm c={c} onSaved={saved} onCancel={() => setOpen(null)} />
        </div>
      )}
    </li>
  )

  const asked = list.filter((c) => c.maybeMine)
  const mine = list.filter((c) => !c.maybeMine && (c.accountId != null || c.roundUp || c.belongs === 'CURRENT' || c.belongs === 'SAVINGS') && c.belongs !== 'OTHER')
  const needle = search.trim().toLowerCase()
  const others = list.filter((c) => !asked.includes(c) && !mine.includes(c))
  const found = others.filter((c) => `${title(c)} ${c.holder ?? ''} ${c.label}`.toLowerCase().includes(needle))
  const uploaded = accounts.kind === 'ok' ? accounts.data : []

  return (
    <div className="space-y-4">
      <h1 className="text-2xl font-semibold text-ink">Accounts</h1>

      {asked.length > 0 && (
        <section aria-labelledby="asked" className={card}>
          <h2 id="asked" className="text-base font-semibold text-ink">
            Are these yours too?
          </h2>
          <p className="mt-1 text-sm text-ink-2">
            They carry the same name as your own account. If one is yours, money moved there stops counting as spending.
          </p>
          <ul className="mt-2 divide-y divide-hairline">{asked.map((c) => item(c))}</ul>
        </section>
      )}

      <section aria-labelledby="mine" className={card}>
        <h2 id="mine" className="text-base font-semibold text-ink">
          Your accounts
        </h2>
        {uploaded.length === 0 && (
          <p className="mt-1 text-sm text-ink-2">
            None yet.{' '}
            <Link to="/upload" className="text-bar underline">
              Upload a statement
            </Link>
            .
          </p>
        )}
        <ul className="mt-2 divide-y divide-hairline">
          {uploaded.map((a) => {
            const seen = mine.filter((c) => c.accountId === a.id)
            return (
              <li key={`own-${a.id}`} className="py-2.5">
                <span className="block text-sm font-medium text-ink">{a.name}</span>
                <span className="block text-xs text-muted">
                  {KIND[a.kind]} · {a.currency}
                  {seen.length > 0 ? ` · ${seen.map((c) => c.label).join(', ')}${seen.every((c) => c.learned) ? ', recognised from your transfers' : ''}` : ''}
                </span>
              </li>
            )
          })}
          {mine.filter((c) => c.accountId == null).map((c) => item(c))}
        </ul>
      </section>

      <section aria-labelledby="others" className={card}>
        <h2 id="others" className="text-base font-semibold text-ink">
          Other people and companies
        </h2>
        {others.length > 8 && (
          <input
            type="search"
            aria-label="Search accounts"
            placeholder="Search a name or the last digits"
            value={search}
            onChange={(e) => setSearch(e.target.value)}
            className="mt-2 w-full rounded-lg bg-page px-3 py-2 text-sm text-ink ring-1 ring-hairline placeholder:text-muted"
          />
        )}
        {found.length === 0 && <p className="mt-2 text-sm text-muted">{others.length === 0 ? 'Your statements name no other accounts.' : 'None match.'}</p>}
        <ul className="mt-2 divide-y divide-hairline">{found.map((c) => item(c))}</ul>
      </section>
    </div>
  )
}
