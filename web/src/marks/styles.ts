import type { CSSProperties } from 'react'
import type { Mark, TransactionView } from '../api/types'

/** In the order of the colour tokens in index.css, neutral last. The API stores the name, never a value. */
export const COLORS: Record<Mark['color'], string> = {
  BLUE: 'Blue',
  ORANGE: 'Orange',
  AQUA: 'Aqua',
  YELLOW: 'Yellow',
  MAGENTA: 'Pink',
  GREEN: 'Green',
  VIOLET: 'Violet',
  RED: 'Red',
  GRAY: 'Gray',
}

/** Name and strokes (24 × 24) of every icon. */
export const ICONS: Record<Mark['icon'], [name: string, path: string]> = {
  HEART: ['Heart', 'M12 20S4 15 4 9.2A4.2 4.2 0 0 1 12 7.5 4.2 4.2 0 0 1 20 9.2C20 15 12 20 12 20z'],
  PERSON: ['Person', 'M12 11.5a3.7 3.7 0 1 0 0-7.4 3.7 3.7 0 0 0 0 7.4zM5 20c.6-3.7 3.3-5.5 7-5.5s6.4 1.8 7 5.5'],
  HOME: ['Home', 'M4 11.5 12 5l8 6.5V20h-5.5v-5.5h-5V20H4z'],
  CAR: ['Car', 'M4 16.5v-4l2-5.5h12l2 5.5v4zM4.5 12h15M7 16.5V19M17 16.5V19'],
  GIFT: ['Gift', 'M5 12v8h14v-8M4 8h16v4H4zM12 8v12M12 8C9 8 8 4.5 10 4.5S12 8 12 8s0-3.5 2-3.5S15 8 12 8'],
  STAR: ['Star', 'M12 4l2.5 5.2 5.5.7-4 3.9 1 5.7-5-2.8-5 2.8 1-5.7-4-3.9 5.5-.7z'],
  PLANE: ['Plane', 'M21 3 3 10.5l7 3.5 3.5 7zM21 3 10 14'],
  TOOL: ['Tool', 'M14.5 9.5 5 19M14.5 9.5a4.5 4.5 0 0 1 5.5-5.5l-2.8 2.8 1.5 1.5L21 5.8'],
  BOOK: ['Book', 'M12 7c-2-1.7-4.5-2-8-2v13c3.5 0 6 .3 8 2 2-1.7 4.5-2 8-2V5c-3.5 0-6 .3-8 2zM12 7v13'],
  CART: ['Cart', 'M3 5h3l2.2 10H18l2-7H7M9.5 19.5h.01M17 19.5h.01'],
  HEALTH: ['Health', 'M9.5 4h5v5.5H20v5h-5.5V20h-5v-5.5H4v-5h5.5z'],
  PET: ['Pet', 'M12 12c-3 0-5 3-5 5.2 0 2.8 3 1.6 5 1.6s5 1.2 5-1.6C17 15 15 12 12 12zM6 10.5h.01M9.5 7h.01M14.5 7h.01M18 10.5h.01'],
  FLAG: ['Flag', 'M6 21V4M6 5h12l-2.5 4L18 13H6'],
  REPEAT: ['Repeat', 'M5 9a7 7 0 0 1 12.5-3.5L19 7M19 3.5V7h-3.5M19 15a7 7 0 0 1-12.5 3.5L5 17M5 20.5V17h3.5'],
  TRANSFER: ['Arrows', 'M4 8.5h15M15.5 5 19 8.5 15.5 12M20 15.5H5M8.5 12 5 15.5 8.5 19'],
}

/** Sets the colour that `mark-icon`, `mark-track` and `mark-swatch` (index.css) are drawn in. */
export const markStyle = (color: Mark['color']) => ({ '--mark': `var(--mark-${color.toLowerCase()})` }) as CSSProperties

/** A charge of a recurring payment the user confirmed or ended; a proposed one is still a guess (Scope.RECURRING). */
export const isRecurring = (t: TransactionView) => t.subscriptionState === 'CONFIRMED' || t.subscriptionState === 'ENDED'

/**
 * The marks of a transaction: recurring first, then the one it shows (Scope.MARK in the API). Hidden ones are left out.
 */
export function marksOf(t: TransactionView, marks: readonly Mark[], hidden: ReadonlySet<number> = NOTHING): Mark[] {
  return marks.filter((m) => !hidden.has(m.id) && (m.code === 'RECURRING' ? isRecurring(t) : m.id === t.markId))
}

const NOTHING: ReadonlySet<number> = new Set()

/** The one that colours a transaction: the one it shows. "Recurring" is only an icon, so it never hides the other. */
export const tintOf = (marks: readonly Mark[]) => marks.find((m) => m.code !== 'RECURRING')

/** The hidden marks as kept in the browser. */
export function parseHidden(stored: string | null): number[] {
  return [...new Set((stored ?? '').split(',').map(Number).filter((n) => Number.isInteger(n) && n > 0))]
}
