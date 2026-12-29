import type { ReactNode } from 'react'
import { Link, useSearchParams } from 'react-router'
import { api } from '../api/client'
import type { MonthSummary } from '../api/types'
import { useApi } from '../lib/useApi'
import { useAccountsFilter } from '../lib/accounts'
import { AccountsFilter } from './AccountsFilter'
import { AttentionBlock } from './AttentionBlock'
import { CurrencySwitch } from './CurrencySwitch'
import { CommittedBlock } from './CommittedBlock'
import { MonthSwitcher } from './MonthSwitcher'
import { PeriodToggle } from './PeriodToggle'
import { hasSaved, onlySaved, SavedBlock } from './SavedBlock'
import { SpentBlock } from './SpentBlock'
import { WhereItWentBlock } from './WhereItWentBlock'

/** The answer first (DESIGN: Home screen): four blocks for one month, most important first, no transaction list. */
export function HomePage() {
  const [params, setParams] = useSearchParams()
  const month = params.get('month') ?? undefined
  const accounts = useAccountsFilter()
  const state = useApi<MonthSummary>(`month:${month ?? 'latest'}:${accounts.months}:${accounts.key}`, () =>
    api.GET('/api/insights/month', {
      params: { query: { ...(month ? { month } : {}), ...accounts.monthsQuery, ...accounts.query } },
    }),
  )

  // The accounts filter stays mounted while the numbers reload: its sheet stays open as the user ticks accounts.
  const page = (body: ReactNode) => (
    <div className="space-y-4">
      <h1 className="sr-only">Outflow: where your money went</h1>
      <AccountsFilter />
      {body}
    </div>
  )
  if (state.kind === 'loading') return page(<p className="py-12 text-center text-muted">Loading…</p>)
  if (state.kind === 'error')
    return page(
      <p role="alert" className="py-12 text-center text-bad">
        Could not load this month ({state.message}).
      </p>,
    )
  const s = state.data
  if (s.availableMonths.length === 0 && accounts.ids.length > 0) {
    return page(<p className="py-8 text-center text-ink-2">No transactions in the selected accounts yet.</p>)
  }
  if (s.availableMonths.length === 0) {
    return (
      <div className="py-12 text-center">
        <h1 className="text-xl font-semibold text-ink">Where does your money go?</h1>
        <p className="mt-2 text-ink-2">Upload a bank statement to see the answer.</p>
        <Link to="/upload" className="mt-4 inline-block rounded-lg bg-bar px-4 py-2 font-medium text-white">
          Upload statements
        </Link>
      </div>
    )
  }
  return page(
    <>
      <MonthSwitcher
        month={s.month}
        available={s.availableMonths}
        onChange={(m) => {
          const next = new URLSearchParams(params)
          next.set('month', m)
          setParams(next)
        }}
      />
      <CurrencySwitch
        currency={s.currency}
        currencies={s.currencies}
        onChange={(c) => {
          const next = new URLSearchParams(params)
          next.set('currency', c)
          setParams(next)
        }}
      />
      <PeriodToggle
        months={s.months}
        onChange={(m) => {
          const next = new URLSearchParams(params)
          if (m === 3) next.set('months', '3')
          else next.delete('months')
          setParams(next)
        }}
      />
      {/* Desktop: two columns, the answer and its breakdown side by side. */}
      <div className="space-y-4 lg:grid lg:grid-cols-2 lg:grid-rows-[auto_auto_auto_1fr] lg:items-start lg:gap-4 lg:space-y-0">
        {/* A savings account is about what is put aside; its spending, if any, comes after. */}
        {s.saved.onlySavings && <SavedBlock s={s} />}
        {!onlySaved(s) && <SpentBlock s={s} />}
        {!onlySaved(s) && (
          <div className="lg:col-start-2 lg:row-span-4 lg:row-start-1">
            <WhereItWentBlock s={s} />
          </div>
        )}
        {!s.saved.onlySavings && hasSaved(s) && <SavedBlock s={s} />}
        {!(s.saved.onlySavings && s.committed.count === 0 && s.committed.incomeCount === 0) && <CommittedBlock s={s} />}
        <AttentionBlock s={s} />
      </div>
    </>,
  )
}
