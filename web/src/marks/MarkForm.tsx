import { useState } from 'react'
import { api, isDemo } from '../api/client'
import type { Mark } from '../api/types'
import { primary, secondary } from '../lib/ui'
import { MarkIcon } from './MarksProvider'
import { COLORS, ICONS, markStyle } from './styles'

export const DEMO_NOTE = 'Marks need the real app to be saved (the demo has no server).'

/** Creates a mark, or changes one's name, colour and icon. */
export function MarkForm({ mark, onSaved, onCancel }: { mark?: Mark; onSaved: (mark: Mark) => void; onCancel: () => void }) {
  const [name, setName] = useState(mark?.name ?? '')
  const [color, setColor] = useState<Mark['color']>(mark?.color ?? 'BLUE')
  const [icon, setIcon] = useState<Mark['icon']>(mark?.icon ?? 'STAR')
  const [status, setStatus] = useState<string | null>(null)

  async function save() {
    setStatus('Saving…')
    const body = { name, color, icon }
    const { data, response } = mark
      ? await api.PUT('/api/marks/{id}', { params: { path: { id: mark.id } }, body })
      : await api.POST('/api/marks', { body })
    if (data) return onSaved(data)
    setStatus(
      isDemo ? DEMO_NOTE : response.status === 409 ? 'You already have a mark with this name.' : `Could not save (HTTP ${response.status}).`,
    )
  }

  return (
    <form
      className="space-y-3 rounded-lg p-3 ring-1 ring-hairline"
      onSubmit={(e) => {
        e.preventDefault()
        void save()
      }}
    >
      <label className="block text-xs text-ink-2">
        Name
        <span className="mt-1 flex items-center gap-2 rounded-lg bg-page px-2 ring-1 ring-hairline">
          <MarkIcon mark={{ name, color, icon }} label="" />
          <input value={name} maxLength={40} onChange={(e) => setName(e.target.value)} className="min-w-0 flex-1 bg-transparent py-1.5 text-sm text-ink outline-none" />
        </span>
      </label>
      <div role="group" aria-label="Colour" className="flex flex-wrap gap-1.5">
        {(Object.keys(COLORS) as Mark['color'][]).map((c) => (
          <button
            key={c}
            type="button"
            aria-label={COLORS[c]}
            title={COLORS[c]}
            aria-pressed={color === c}
            onClick={() => setColor(c)}
            className={`grid size-8 place-items-center rounded-full ${color === c ? 'ring-2 ring-ink' : ''}`}
          >
            <span style={markStyle(c)} className="mark-swatch size-6 rounded-full" />
          </button>
        ))}
      </div>
      <div role="group" aria-label="Icon" className="flex flex-wrap gap-1">
        {(Object.keys(ICONS) as Mark['icon'][]).map((i) => (
          <button
            key={i}
            type="button"
            aria-label={ICONS[i][0]}
            title={ICONS[i][0]}
            aria-pressed={icon === i}
            onClick={() => setIcon(i)}
            className={`grid size-9 place-items-center rounded-lg [&_svg]:size-5 ${icon === i ? 'bg-bar-track ring-2 ring-bar' : 'hover:bg-page'}`}
          >
            <MarkIcon mark={{ name: '', color, icon: i }} label="" />
          </button>
        ))}
      </div>
      <div className="flex items-center gap-2">
        <button type="submit" disabled={name.trim() === ''} className={primary}>
          {mark ? 'Save' : 'Create'}
        </button>
        <button type="button" onClick={onCancel} className={secondary}>
          Cancel
        </button>
      </div>
      {status && (
        <p role="status" className="text-xs text-ink-2">
          {status}
        </p>
      )}
    </form>
  )
}
