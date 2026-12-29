import { useState } from 'react'
import { api, isDemo } from '../api/client'
import type { Account, CounterpartView } from '../api/types'
import { answerOf, whoseOf, type Whose } from '../lib/counterparts'
import { primary, secondary } from '../lib/ui'
import { useApi } from '../lib/useApi'

/** Names an account and says whose it is. Money moved to an own account is not spending; everything else is. */
export function CounterpartForm({ c, onSaved, onCancel }: { c: CounterpartView; onSaved: () => void; onCancel?: () => void }) {
  const accounts = useApi<Account[]>('accounts', () => api.GET('/api/accounts'))
  const [name, setName] = useState(c.name ?? '')
  const [whose, setWhose] = useState<Whose>(whoseOf(c))
  const [status, setStatus] = useState<string | null>(null)

  async function save() {
    setStatus('Saving…')
    const { data, response } = await api.PUT('/api/counterparts/{id}', { params: { path: { id: c.id } }, body: answerOf(name, whose) })
    if (data) {
      setStatus(null)
      onSaved()
    } else setStatus(isDemo ? 'Naming accounts needs the real app (the demo has no server).' : `Could not save (HTTP ${response.status}).`)
  }

  const field = 'mt-1 block w-full rounded-lg bg-page px-2 py-1.5 text-sm text-ink ring-1 ring-hairline'
  return (
    <form
      className="space-y-3 text-xs text-ink-2"
      onSubmit={(e) => {
        e.preventDefault()
        void save()
      }}
    >
      <label className="block">
        Name (optional)
        <input value={name} maxLength={60} placeholder="e.g. My BCR credit" onChange={(e) => setName(e.target.value)} className={field} />
      </label>
      <label className="block">
        Whose account is it?
        <select value={whose} onChange={(e) => setWhose(e.target.value as Whose)} className={field}>
          <option value="">{c.learned || c.roundUp ? 'Mine, recognised automatically' : 'I have not said'}</option>
          <option value="CURRENT">Mine: a current account I do not upload</option>
          <option value="SAVINGS">Mine: a savings account I do not upload</option>
          {accounts.kind === 'ok' &&
            accounts.data.map((a) => (
              <option key={a.id} value={`account:${a.id}`}>
                Mine: it is “{a.name}”
              </option>
            ))}
          <option value="OTHER">Someone else’s, or a loan or credit</option>
        </select>
      </label>
      <p className="text-muted">
        {whose === 'OTHER' || (whose === '' && !c.learned && !c.roundUp)
          ? 'Money sent there counts as spending, in the category you give it.'
          : 'Money moved between your own accounts is neither spending nor income.'}
      </p>
      <div className="flex items-center gap-2">
        <button type="submit" className={primary}>
          Save
        </button>
        {onCancel && (
          <button type="button" onClick={onCancel} className={secondary}>
            Cancel
          </button>
        )}
      </div>
      {status && <p role="status">{status}</p>}
    </form>
  )
}
