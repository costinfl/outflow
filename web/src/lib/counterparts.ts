import type { CounterpartView } from '../api/types'

/** What the user can say about an account, as one choice: whose it is, or which uploaded one. */
export type Whose = '' | 'OTHER' | 'CURRENT' | 'SAVINGS' | `account:${number}`

export function whoseOf(c: Pick<CounterpartView, 'belongs' | 'accountId' | 'learned'>): Whose {
  if (c.belongs) return c.belongs
  return c.accountId != null && !c.learned ? `account:${c.accountId}` : ''
}

export function answerOf(name: string, whose: Whose): { name?: string; belongs?: 'OTHER' | 'CURRENT' | 'SAVINGS'; accountId?: number } {
  const named = name.trim() ? { name: name.trim() } : {}
  if (whose === '') return named
  if (whose.startsWith('account:')) return { ...named, accountId: Number(whose.slice(8)) }
  return { ...named, belongs: whose as 'OTHER' | 'CURRENT' | 'SAVINGS' }
}

/** How an account reads in a sentence: its name, or whose and which. */
export function title(c: Pick<CounterpartView, 'name' | 'holder' | 'label' | 'roundUp'>): string {
  return c.name ?? (c.roundUp ? 'ING Round Up' : (c.holder ?? c.label))
}
