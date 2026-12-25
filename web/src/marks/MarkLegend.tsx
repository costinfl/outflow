import { useRef, useState } from 'react'
import { api, isDemo } from '../api/client'
import type { Mark } from '../api/types'
import { primary, secondary } from '../lib/ui'
import { DEMO_NOTE, MarkForm } from './MarkForm'
import { MarkIcon, useMarks } from './MarksProvider'

/** What the calendar's colours and icons mean. Tapping one stops highlighting it; "Edit" manages them. */
export function MarkLegend({ expected }: { expected: boolean }) {
  const { marks, hidden, toggle } = useMarks()
  const dialog = useRef<HTMLDialogElement>(null)
  const [editing, setEditing] = useState(false)
  const shown = marks.filter((m) => m.code || m.merchants.length > 0 || m.singles > 0)
  return (
    <>
      <div role="group" aria-label="Legend" className="-mx-4 flex min-w-0 items-center gap-1 overflow-x-auto px-3 text-xs text-ink-2 lg:mx-0 lg:flex-wrap lg:px-0">
        {shown.map((m) => (
          <button
            key={m.id}
            type="button"
            aria-pressed={!hidden.has(m.id)}
            title={hidden.has(m.id) ? `Highlight ${m.name}` : `Stop highlighting ${m.name}`}
            onClick={() => toggle(m.id)}
            className={`flex shrink-0 items-center gap-1.5 rounded-full px-2 py-1 hover:bg-hairline ${hidden.has(m.id) ? 'line-through opacity-50' : ''}`}
          >
            <MarkIcon mark={m} label="" /> {m.name}
          </button>
        ))}
        {expected && <span className="mx-1 shrink-0 rounded border border-dashed border-muted/50 px-1.5 text-muted">Expected</span>}
        <button
          type="button"
          aria-haspopup="dialog"
          onClick={() => {
            setEditing(true)
            dialog.current?.showModal()
          }}
          className="shrink-0 px-2 py-1 text-bar underline"
        >
          Edit marks
        </button>
      </div>
      <dialog
        ref={dialog}
        aria-labelledby="marks-title"
        onClose={() => setEditing(false)}
        onClick={(e) => e.target === dialog.current && dialog.current?.close()}
        className="fixed inset-x-0 top-auto bottom-0 m-0 max-h-[85dvh] w-full max-w-none overflow-y-auto rounded-t-2xl bg-surface p-0 text-ink shadow-lg backdrop:bg-black/40 sm:mx-auto sm:max-w-md lg:inset-0 lg:m-auto lg:rounded-2xl"
      >
        {editing && <Manage onDone={() => dialog.current?.close()} />}
      </dialog>
    </>
  )
}

function Manage({ onDone }: { onDone: () => void }) {
  const { marks, changed } = useMarks()
  const [open, setOpen] = useState<number | 'new' | null>(null)
  const saved = () => {
    setOpen(null)
    changed()
  }
  return (
    <div className="space-y-4 p-4">
      <h2 id="marks-title" className="text-base font-semibold">
        Marks
      </h2>
      <p className="text-xs text-muted">Marks only highlight: they never change a total. Put one on by opening a transaction and choosing Mark.</p>
      <ul className="divide-y divide-hairline">
        {marks.map((m) => (
          <li key={m.id} className="py-2">
            {open === m.id ? (
              <div className="space-y-3">
                <MarkForm mark={m} onSaved={saved} onCancel={() => setOpen(null)} />
                <Uses mark={m} onChanged={changed} onDeleted={saved} />
              </div>
            ) : (
              <button type="button" onClick={() => setOpen(m.id)} className="flex w-full items-center gap-2 py-1 text-left text-sm">
                <MarkIcon mark={m} label="" />
                <span className="min-w-0 flex-1 truncate">{m.name}</span>
                <span className="text-xs text-muted">{uses(m)}</span>
                <span aria-hidden className="text-muted">
                  ›
                </span>
              </button>
            )}
          </li>
        ))}
      </ul>
      {open === 'new' ? (
        <MarkForm onSaved={saved} onCancel={() => setOpen(null)} />
      ) : (
        <button type="button" onClick={() => setOpen('new')} className={secondary}>
          + New mark
        </button>
      )}
      <button type="button" onClick={onDone} className={`${primary} w-full py-2`}>
        Done
      </button>
    </div>
  )
}

function uses(m: Mark): string {
  if (m.automatic) return 'automatic'
  const parts = [
    ...(m.merchants.length > 0 ? [`${m.merchants.length} ${m.merchants.length === 1 ? 'person or shop' : 'people or shops'}`] : []),
    ...(m.singles > 0 ? [`${m.singles} single`] : []),
  ]
  return parts.join(', ') || 'not used yet'
}

/** Who the mark is on, each removable; and deleting a mark of the user's own, which asks once. */
function Uses({ mark, onChanged, onDeleted }: { mark: Mark; onChanged: () => void; onDeleted: () => void }) {
  const [asking, setAsking] = useState(false)
  const [status, setStatus] = useState<string | null>(null)
  const done = (response: Response, then: () => void) =>
    response.ok ? then() : setStatus(isDemo ? DEMO_NOTE : `Could not save (HTTP ${response.status}).`)
  const remove = async (id: number) => {
    const { response } = await api.DELETE('/api/merchants/{id}/mark', { params: { path: { id } } })
    done(response, onChanged)
  }
  const del = async () => {
    const { response } = await api.DELETE('/api/marks/{id}', { params: { path: { id: mark.id } } })
    done(response, onDeleted)
  }
  return (
    <div className="space-y-2 text-xs text-ink-2">
      {mark.merchants.length > 0 && (
        <ul aria-label={`Marked ${mark.name}`} className="space-y-1">
          {mark.merchants.map((x) => (
            <li key={x.merchantId} className="flex items-center justify-between gap-2">
              <span className="truncate">All from {x.name}</span>
              <button type="button" onClick={() => void remove(x.merchantId)} aria-label={`Take the mark off ${x.name}`} className="text-bar underline">
                Remove
              </button>
            </li>
          ))}
        </ul>
      )}
      {!mark.code &&
        (asking ? (
          <p className="flex flex-wrap items-center gap-2">
            Delete {mark.name} and take it off everything?
            <button type="button" onClick={() => void del()} className="font-medium text-bad underline">
              Delete
            </button>
            <button type="button" onClick={() => setAsking(false)} className="underline">
              Keep
            </button>
          </p>
        ) : (
          <button type="button" onClick={() => setAsking(true)} className="text-bad underline">
            Delete mark
          </button>
        ))}
      {status && <p role="status">{status}</p>}
    </div>
  )
}
