import { useState } from 'react'
import { api } from '../api/client'
import type { CounterpartView, TransactionView } from '../api/types'
import { useApi } from '../lib/useApi'
import { CounterpartForm } from './CounterpartForm'

/** From which account to which ("Din contul", "In contul"), and a name for the other one. */
export function BetweenAccounts({ t, onChanged }: { t: TransactionView; onChanged: () => void }) {
  const [open, setOpen] = useState(false)
  if (t.counterpartId == null) return null
  const name = t.counterpartName ?? t.transferAccountName
  const other = <span className="text-ink">{name ? `${name} (${t.counterpartLabel})` : t.counterpartLabel}</span>
  const own = <span className="text-ink">{t.accountName}</span>
  return (
    <div className="space-y-2 text-xs text-ink-2">
      <p>
        From {t.amountMinor < 0 ? own : other} to {t.amountMinor < 0 ? other : own}{' '}
        {!open && (
          <button type="button" onClick={() => setOpen(true)} className="text-bar underline">
            {name ? 'Change' : 'Name this account'}
          </button>
        )}
      </p>
      {open && (
        <div className="rounded-lg p-3 ring-1 ring-hairline">
          <Loaded
            id={t.counterpartId}
            onSaved={() => {
              setOpen(false)
              onChanged()
            }}
            onCancel={() => setOpen(false)}
          />
        </div>
      )}
    </div>
  )
}

function Loaded({ id, ...rest }: { id: number; onSaved: () => void; onCancel: () => void }) {
  const list = useApi<CounterpartView[]>(`counterpart:${id}`, () => api.GET('/api/counterparts'))
  const c = list.kind === 'ok' ? list.data.find((x) => x.id === id) : undefined
  if (list.kind === 'loading') return <p className="text-muted">Loading…</p>
  if (!c) return <p role="alert">Could not load this account.</p>
  return <CounterpartForm c={c} {...rest} />
}
