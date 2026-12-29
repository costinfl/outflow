import { Link } from 'react-router'
import type { ExpectedCharge } from '../api/types'
import { formatDay, formatMoney } from '../lib/format'

/** Payments and income still to come (CP8.4), from the ones confirmed on the Recurring screen. */
export function ExpectedList({ items, currency, days = false }: { items: ExpectedCharge[]; currency: string; days?: boolean }) {
  return (
    <>
      <ul className="divide-y divide-hairline rounded-lg border border-dashed border-muted/50 text-sm text-ink-2">
        {items.map((e) => (
          <li key={`${e.name}:${e.date}:${e.amountMinor}:${e.subscriptionId ?? ''}`} className="flex items-baseline justify-between gap-3 px-3 py-1.5">
            <span className="min-w-0 truncate">
              {days && <span className="mr-2 text-xs text-muted">{formatDay(e.date)}</span>}
              {e.name}
              {e.transfer && <span className="text-xs text-muted"> · between my accounts</span>}
            </span>
            <span className="shrink-0 tabular-nums">
              {e.amountKind === 'VARIABLE' && <span className="text-xs text-muted">about </span>}
              {e.amountMinor > 0 ? '+' : ''}
              {formatMoney(e.amountMinor, currency)}
            </span>
          </li>
        ))}
      </ul>
      <p className="mt-1 text-xs text-muted">
        From your{' '}
        <Link to="/recurring" className="text-bar underline">
          recurring payments and regular transfers
        </Link>
        .
      </p>
    </>
  )
}
