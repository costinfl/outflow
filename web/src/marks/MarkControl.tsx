import { useState } from 'react'
import { api, isDemo } from '../api/client'
import type { Mark, Schemas, TransactionView } from '../api/types'
import { useApi, useKept } from '../lib/useApi'
import { DEMO_NOTE, MarkForm } from './MarkForm'
import { MarkIcon, useMarks } from './MarksProvider'

/**
 * Marks a transaction (CP8.3): choose whether everything from the same person or shop gets it (the default) or only
 * this one, then tap the mark. The answer can be undone as long as the row stays open.
 */
export function MarkControl({ t }: { t: TransactionView }) {
  const { marks, version, changed } = useMarks()
  const [open, setOpen] = useState(false)
  const [creating, setCreating] = useState(false)
  // A transfer between own accounts has its own mark, which one for "all" would not replace.
  const onlyThis = t.transferState != null
  const [all, setAll] = useState(!onlyThis)
  const [status, setStatus] = useState<string | null>(null)
  const [before, setBefore] = useState<Schemas['MarkChoice'] | null>(null)
  const current = marks.find((m) => m.id === t.markId)
  const info = useKept(
    useApi<Schemas['TransactionMarks']>(`mark:${t.id}:${version}`, () =>
      api.GET('/api/transactions/{id}/mark', { params: { path: { id: t.id } } }),
    ),
  )

  async function set(mark: Mark | null) {
    setStatus('Saving…')
    const { data, response } = await api.PUT('/api/transactions/{id}/mark', {
      params: { path: { id: t.id } },
      body: { ...(mark ? { markId: mark.id } : {}), applyToMerchant: all },
    })
    if (!data) return setStatus(isDemo ? DEMO_NOTE : `Could not save (HTTP ${response.status}).`)
    const what = all ? `Everything from ${t.merchantName}` : 'This transaction'
    setStatus(mark ? `${what} is marked ${mark.name}.` : `${what} has no mark now.`)
    setBefore(data.before)
    setOpen(false)
    setCreating(false)
    changed()
  }

  async function undo() {
    if (!before) return
    const { data, response } = await api.POST('/api/transactions/{id}/mark/undo', { params: { path: { id: t.id } }, body: before })
    if (!data) return setStatus(`Could not undo (HTTP ${response.status}).`)
    setBefore(null)
    setStatus('Undone.')
    changed()
  }

  const option = 'flex items-center gap-1.5 rounded-full px-3 py-1 text-xs text-ink ring-1 ring-hairline hover:bg-page'
  return (
    <div className="space-y-2">
      <p className="flex flex-wrap items-center gap-1.5 text-xs text-ink-2">
        {current && (
          <>
            <MarkIcon mark={current} label="" /> {current.name}
            {!current.automatic && info && (info.choice.single ? ', only this one' : `, all from ${t.merchantName}`)}
          </>
        )}
        {!open && (
          <button type="button" onClick={() => setOpen(true)} className="text-bar underline">
            {current ? 'Change mark' : 'Mark'}
          </button>
        )}
      </p>
      {open && (
        <div className="space-y-3 rounded-lg p-3 ring-1 ring-hairline">
          {!onlyThis && (
            <fieldset className="space-y-1 text-xs text-ink">
              <legend className="sr-only">What to mark</legend>
              <label className="flex items-center gap-2">
                <input type="radio" name={`mark-${t.id}`} checked={all} onChange={() => setAll(true)} />
                All from {t.merchantName}
                {info ? ` (${info.similar})` : ''}, now and in future imports
              </label>
              <label className="flex items-center gap-2">
                <input type="radio" name={`mark-${t.id}`} checked={!all} onChange={() => setAll(false)} />
                Only this one
              </label>
            </fieldset>
          )}
          {creating ? (
            <MarkForm onSaved={(m) => void set(m)} onCancel={() => setCreating(false)} />
          ) : (
            <div role="group" aria-label="Marks" className="flex flex-wrap gap-2">
              {marks
                .filter((m) => !m.automatic)
                .map((m) => (
                  <button key={m.id} type="button" onClick={() => void set(m)} className={option}>
                    <MarkIcon mark={m} label="" /> {m.name}
                  </button>
                ))}
              <button type="button" onClick={() => setCreating(true)} className={option}>
                + New mark
              </button>
              {current && (
                <button type="button" onClick={() => void set(null)} className={option}>
                  No mark
                </button>
              )}
            </div>
          )}
          {!creating && (
            <button type="button" onClick={() => setOpen(false)} className="text-xs text-muted hover:underline">
              Cancel
            </button>
          )}
        </div>
      )}
      {status && (
        <p role="status" className="text-xs text-ink-2">
          {status}{' '}
          {before && (
            <button type="button" onClick={() => void undo()} className="text-bar underline">
              Undo
            </button>
          )}
        </p>
      )}
    </div>
  )
}
