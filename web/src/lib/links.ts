/** Drill-through targets. Every number on the home screen links to the transactions that make it up. */

export type TransactionScope = 'spend' | 'income'

export function transactionsLink(month: string, scope?: TransactionScope, extra?: { category?: number; uncategorized?: boolean }) {
  const p = new URLSearchParams({ month })
  if (scope) p.set('scope', scope)
  if (extra?.category !== undefined) p.set('category', String(extra.category))
  if (extra?.uncategorized) p.set('uncategorized', '1')
  return `/transactions?${p}`
}

/** A web search for a shop, opened only by the user's tap. `words` is what the API allows: its name and city. */
export function webSearchUrl(words: string) {
  return `https://www.google.com/search?${new URLSearchParams({ q: words })}`
}

/** Money put aside (or taken back), as the home screen's savings figures count it. */
export function savedLink(month: string, direction?: 'OUT' | 'IN') {
  return `/transactions?${new URLSearchParams({ month, savings: '1', ...(direction ? { direction } : {}) })}`
}

export function categoryLink(categoryId: number, month: string) {
  return `/categories/${categoryId}?${new URLSearchParams({ month })}`
}

/** The Recurring payments screen, as of today or as it stood in a month (the home block's drill-through). */
export function recurringLink(month?: string) {
  return month ? `/recurring?${new URLSearchParams({ month })}` : '/recurring'
}

/** The transactions of a run of days (the calendar's figures). */
export function daysLink(
  days: { from: string; to: string },
  extra: { scope?: TransactionScope; category?: number; uncategorized?: boolean; recurring?: boolean; transfers?: 'OUT' | 'IN'; direction?: 'OUT' | 'IN'; mark?: number } = {},
) {
  const p = new URLSearchParams({ from: days.from, to: days.to })
  if (extra.scope) p.set('scope', extra.scope)
  if (extra.category !== undefined) p.set('category', String(extra.category))
  if (extra.uncategorized) p.set('uncategorized', '1')
  if (extra.recurring !== undefined) p.set('recurring', String(extra.recurring))
  if (extra.mark !== undefined) p.set('mark', String(extra.mark))
  if (extra.direction) p.set('direction', extra.direction)
  if (extra.transfers) {
    p.set('transfers', '1')
    p.set('direction', extra.transfers)
  }
  return `/transactions?${p}`
}
