import { useState } from 'react'
import { api, isDemo } from '../api/client'
import type { Shop } from '../api/types'
import { webSearchUrl } from '../lib/links'
import { primary, secondary } from '../lib/ui'
import { useApi } from '../lib/useApi'

/**
 * "Who is this?" (CP9.4): a name of the user's own, and a web search. The search is a plain link: nothing leaves the
 * machine until it is tapped, and then only the words it shows. The API gives none for people and accounts.
 */
export function ShopTools({ merchantId, onRenamed }: { merchantId: number; onRenamed: () => void }) {
  const loaded = useApi<Shop>(`shop:${merchantId}`, () => api.GET('/api/merchants/{id}', { params: { path: { id: merchantId } } }))
  const [renamed, setRenamed] = useState<Shop | null>(null)
  const [name, setName] = useState<string | null>(null) // being edited
  const [status, setStatus] = useState<string | null>(null)
  const shop = renamed ?? (loaded.kind === 'ok' ? loaded.data : null)
  if (!shop || (!shop.renamable && !shop.search)) return null

  async function save(value: string | undefined) {
    setStatus('Saving…')
    const { data, response } = await api.PUT('/api/merchants/{id}/name', {
      params: { path: { id: merchantId } },
      body: value ? { name: value } : {},
    })
    if (data) {
      setStatus(null)
      setName(null)
      setRenamed(data)
      onRenamed()
    } else setStatus(isDemo ? 'Renaming needs the real app (the demo has no server).' : `Could not save (HTTP ${response.status}).`)
  }

  return (
    <div className="space-y-2 text-xs text-ink-2">
      <p className="flex flex-wrap gap-x-4 gap-y-1">
        {shop.search && (
          <a href={webSearchUrl(shop.search)} target="_blank" rel="noopener noreferrer" className="text-bar underline">
            Search the web for “{shop.search}” <span aria-hidden>↗</span>
            <span className="sr-only">(opens Google)</span>
          </a>
        )}
        {shop.renamable && name === null && (
          <button type="button" onClick={() => setName(shop.name)} className="text-bar underline">
            Rename
          </button>
        )}
      </p>
      {shop.statementName && name === null && <p className="text-muted">On the statement: {shop.statementName}</p>}
      {name !== null && (
        <form
          className="space-y-2 rounded-lg p-3 ring-1 ring-hairline"
          onSubmit={(e) => {
            e.preventDefault()
            void save(name.trim())
          }}
        >
          <label className="block">
            Your name for it
            <input
              value={name}
              maxLength={60}
              autoFocus
              onChange={(e) => setName(e.target.value)}
              className="mt-1 block w-full rounded-lg bg-page px-2 py-1.5 text-sm text-ink ring-1 ring-hairline"
            />
          </label>
          <p className="text-muted">For all of its transactions, past and future.</p>
          <div className="flex flex-wrap items-center gap-2">
            <button type="submit" disabled={!name.trim() || name.trim() === shop.name} className={primary}>
              Save
            </button>
            <button type="button" onClick={() => setName(null)} className={secondary}>
              Cancel
            </button>
            {shop.statementName && (
              <button type="button" onClick={() => void save(undefined)} className="text-sm text-bar underline">
                Back to “{shop.statementName}”
              </button>
            )}
          </div>
        </form>
      )}
      {status && <p role="status">{status}</p>}
    </div>
  )
}
