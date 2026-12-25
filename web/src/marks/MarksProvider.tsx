import { createContext, useContext, useMemo, useState, type ReactNode } from 'react'
import { api } from '../api/client'
import type { Mark } from '../api/types'
import { useApi, useKept } from '../lib/useApi'
import { ICONS, markStyle, parseHidden } from './styles'

type Marks = {
  marks: Mark[]
  /** Part of the request key of whatever shows marks: it changes when a mark, or what it is on, does. */
  version: number
  changed: () => void
  /** Marks the calendar does not highlight now; a convenience of this browser. */
  hidden: ReadonlySet<number>
  toggle: (id: number) => void
}

const MarksContext = createContext<Marks>({ marks: [], version: 0, changed: () => {}, hidden: new Set(), toggle: () => {} })
export const useMarks = () => useContext(MarksContext)

const HIDDEN_KEY = 'outflow-hidden-marks'

function storedHidden(): number[] {
  try {
    return parseHidden(localStorage.getItem(HIDDEN_KEY))
  } catch {
    return [] // private windows and blocked storage: show them all
  }
}

/** The user's marks (CP8.3), once for the whole app: transactions only say which mark they show. */
export function MarksProvider({ children }: { children: ReactNode }) {
  const [version, setVersion] = useState(0)
  const [hidden, setHidden] = useState<number[]>(storedHidden)
  const marks = useKept(useApi<Mark[]>(`marks:${version}`, () => api.GET('/api/marks')))
  const value = useMemo<Marks>(
    () => ({
      marks: marks ?? [],
      version,
      changed: () => setVersion((v) => v + 1),
      hidden: new Set(hidden),
      toggle: (id) => {
        const next = hidden.includes(id) ? hidden.filter((x) => x !== id) : [...hidden, id]
        setHidden(next)
        try {
          localStorage.setItem(HIDDEN_KEY, next.join())
        } catch {
          // Holds for this page only.
        }
      },
    }),
    [marks, version, hidden],
  )
  return <MarksContext value={value}>{children}</MarksContext>
}

/** A mark's icon in its colour. `label` "" when the name is written next to it. */
export function MarkIcon({ mark, label = mark.name }: { mark: Pick<Mark, 'name' | 'color' | 'icon'>; label?: string }) {
  return (
    <svg
      viewBox="0 0 24 24"
      fill="none"
      stroke="currentColor"
      strokeWidth="2.2"
      strokeLinecap="round"
      strokeLinejoin="round"
      {...(label ? { role: 'img', 'aria-label': label } : { 'aria-hidden': true })}
      style={markStyle(mark.color)}
      className="mark-icon inline-block size-3.5 shrink-0"
    >
      <path d={ICONS[mark.icon][1]} />
    </svg>
  )
}
