import type { GetResponse } from '../api/types'

/**
 * The hand-computed ledger of InsightServiceTest / TransactionControllerTest, as the demo's transactions. Filters mirror
 * the backend's txn.Scope, so every number in the demo drills to rows that add up to it, like the real app.
 */
type TransactionView = GetResponse<'/api/transactions'>['items'][number]

const CATEGORIES: Record<number, { code: string; name: string; kind: 'SPEND' | 'INCOME' | 'TRANSFER' }> = {
  1: { code: 'GROCERIES', name: 'Groceries', kind: 'SPEND' },
  2: { code: 'RESTAURANTS', name: 'Restaurants & cafés', kind: 'SPEND' },
  3: { code: 'TRANSPORT', name: 'Transport', kind: 'SPEND' },
  4: { code: 'FUEL', name: 'Fuel', kind: 'SPEND' },
  5: { code: 'UTILITIES', name: 'Utilities', kind: 'SPEND' },
  10: { code: 'SUBSCRIPTIONS', name: 'Subscriptions & software', kind: 'SPEND' },
  11: { code: 'SHOPPING', name: 'Shopping', kind: 'SPEND' },
  15: { code: 'INCOME', name: 'Income', kind: 'INCOME' },
  16: { code: 'TRANSFER', name: 'Transfer', kind: 'TRANSFER' },
  21: { code: 'SAVINGS', name: 'Savings', kind: 'TRANSFER' },
}

// [date, merchant id, merchant key, display name, amount minor, category id | null, bank text]
const ROWS: [string, number, string, string, number, number | null, string][] = [
  ['2025-12-05', 1, 'LIDL', 'Lidl', -100000, 1, 'CUMPARARE POS LIDL'],
  ['2026-01-05', 1, 'LIDL', 'Lidl', -120000, 1, 'CUMPARARE POS LIDL'],
  ['2026-02-05', 1, 'LIDL', 'Lidl', -110000, 1, 'CUMPARARE POS LIDL'],
  ['2026-03-02', 1, 'LIDL', 'Lidl', -30000, 1, 'CUMPARARE POS LIDL'],
  ['2026-03-09', 1, 'LIDL', 'Lidl', -20000, 1, 'CUMPARARE POS LIDL'],
  ['2026-03-10', 1, 'LIDL', 'Lidl', 5000, 1, 'CUMPARARE POS LIDL'],
  ['2026-03-03', 2, 'STARBUCKS', 'Starbucks', -10000, 2, 'CUMPARARE POS STARBUCKS'],
  ['2026-03-04', 3, 'BOLT', 'Bolt', -8000, 3, 'BOLT.EU/R/1'],
  ['2026-03-05', 4, 'OMV', 'Omv', -25000, 4, 'CUMPARARE POS OMV'],
  ['2026-03-06', 5, 'NETFLIX', 'Netflix', -4999, 10, 'NETFLIX.COM'],
  ['2026-03-07', 6, 'EMAG', 'Emag', -12000, 11, 'PLATA CARD EMAG.RO'],
  ['2026-03-08', 7, 'ENEL', 'Enel', -21001, 5, 'ENEL ENERGIE FACTURA 1'],
  ['2026-03-11', 8, 'ZZ WIDGETS', 'Zz Widgets', -4000, null, 'CUMPARARE POS ZZ WIDGETS'],
  ['2026-03-10', 9, 'SALARIU ACME SRL', 'Salariu Acme Srl', 500000, 15, 'INCASARE SALARIU ACME SRL'],
  ['2026-03-12', 10, 'CONT ECONOMII', 'Cont Economii', -100000, 21, 'TRANSFER CATRE CONT ECONOMII'],
  ['2026-03-13', 11, 'ZZ INFLOW', 'Zz Inflow', 3000, null, 'INCASARE ZZ INFLOW'],
]

const LEDGER: TransactionView[] = ROWS.map(([date, merchantId, key, name, amountMinor, categoryId, description], i) => ({
  id: i + 1,
  accountId: 1,
  accountName: 'Main',
  bookingDate: date,
  amountMinor,
  currency: 'RON',
  sharedMinor: 0,
  repaidMinor: 0,
  merchantId,
  merchantName: name,
  merchantKey: key,
  description,
  status: 'POSTED',
  ...(categoryId != null
    ? { categoryId, categoryCode: CATEGORIES[categoryId]!.code, categorySource: 'KEYWORD', categoryConfidence: 0.7 }
    : {}),
  // The savings transfer: the demo has only Main's statement, so it is one-sided, recognised by the Savings IBAN.
  ...(key === 'CONT ECONOMII'
    ? { categorySource: 'SYSTEM', categoryConfidence: 1, transferState: 'PROVISIONAL', transferAccountName: 'Savings', counterpartId: 1, counterpartLabel: 'ING ···0001' }
    : {}),
  // Illustrative: the demo's own mark "Getting around" is on Bolt and Omv.
  ...(key === 'CONT ECONOMII' ? { markId: 2 } : merchantId === 3 || merchantId === 4 ? { markId: 4 } : {}),
}))


// Charges of the demo's confirmed recurring payments (recurring.ts), by merchant id: listed first in a category.
const RECURRING: Record<number, { subscriptionId: number; name: string; cadence: 'MONTHLY' }> = {
  5: { subscriptionId: 1, name: 'Netflix', cadence: 'MONTHLY' },
  7: { subscriptionId: 2, name: 'Enel', cadence: 'MONTHLY' },
  9: { subscriptionId: 5, name: 'Salariu Acme Srl', cadence: 'MONTHLY' },
}
const recurringOf = (t: TransactionView) => RECURRING[t.merchantId]
// Charges of the demo's confirmed recurring payments show which one they belong to.
for (const t of LEDGER) {
  const r = recurringOf(t)
  if (r) Object.assign(t, { subscriptionId: r.subscriptionId, subscriptionName: r.name, subscriptionState: 'CONFIRMED' })
}

const kindOf = (t: TransactionView) => (t.categoryId != null ? CATEGORIES[t.categoryId]!.kind : undefined)
const inSpend = (t: TransactionView) => kindOf(t) === 'SPEND' || (t.categoryId == null && t.amountMinor < 0)
const MONTHS_WITH_DATA = [...new Set(LEDGER.map((t) => t.bookingDate.slice(0, 7)))].sort()

function amountQuery(q: string): number | undefined {
  const s = q.replace(/ /g, '')
  if (!/^(\d{1,3}(?:[.,]\d{3})*|\d+)(?:[.,]\d{1,2})?$/.test(s)) return undefined
  const sep = Math.max(s.lastIndexOf('.'), s.lastIndexOf(','))
  const decimals = sep >= 0 && s.length - sep - 1 <= 2
  const units = (decimals ? s.slice(0, sep) : s).replace(/[.,]/g, '')
  return Number(units + (decimals ? (s.slice(sep + 1) + '00').slice(0, 2) : '00'))
}

/** One shop: only card purchases can be looked up on the web, as in the real API (ShopSearch). */
export function demoShop(url: URL): GetResponse<'/api/merchants/{id}'> {
  const id = Number(url.pathname.split('/').pop())
  const t = LEDGER.find((x) => x.merchantId === id)
  const bought = /^(CUMPARARE POS|PLATA CARD) /.test(t?.description ?? '')
  return { id, name: t?.merchantName ?? 'Shop', renamable: t != null && t.counterpartId == null, ...(t && bought ? { search: t.merchantName } : {}) }
}

/** The demo ledger rows in the accounts filter (?accounts=…, repeated); all rows are the Main account's. */
export function demoAccountsInclude(url: URL, accountId: number): boolean {
  const selected = url.searchParams.getAll('accounts').flatMap((v) => v.split(',')).map(Number)
  return selected.length === 0 || selected.includes(accountId)
}

function rowsFor(url: URL): TransactionView[] {
  return LEDGER.filter((t) => demoAccountsInclude(url, t.accountId))
}

export function demoTransactions(url: URL): GetResponse<'/api/transactions'> {
  const p = url.searchParams
  const range = p.get('from') && p.get('to') ? { from: p.get('from')!, to: p.get('to')! } : null
  const month = p.get('month') ?? '2026-03'
  const months = p.get('months') === '3' ? 3 : 1
  const [y, m] = month.split('-').map(Number)
  const window = Array.from({ length: months }, (_, i) => {
    const d = new Date(y!, m! - 1 - i, 1)
    return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}`
  })
  const days = range ?? { from: `${window.at(-1)}-01`, to: `${month}-${String(new Date(y!, m!, 0).getDate()).padStart(2, '0')}` }
  const scope = (p.get('scope') ?? 'ALL') as 'SPEND' | 'INCOME' | 'ALL'
  const q = p.get('q')?.trim()
  const amount = q ? amountQuery(q) : undefined
  const items = rowsFor(url).filter((t) => t.bookingDate >= days.from && t.bookingDate <= days.to)
    .filter((t) => (scope === 'SPEND' ? inSpend(t) : scope === 'INCOME' ? kindOf(t) === 'INCOME' : true))
    .filter((t) => !p.get('category') || t.categoryId === Number(p.get('category')))
    .filter((t) => p.get('uncategorized') !== 'true' || t.categoryId == null)
    .filter((t) => !p.get('merchant') || t.merchantId === Number(p.get('merchant')))
    .filter((t) => !p.has('recurring') || (recurringOf(t) != null) === (p.get('recurring') === 'true'))
    .filter((t) => !p.get('subscription') || recurringOf(t)?.subscriptionId === Number(p.get('subscription')))
    .filter((t) => p.get('transfers') !== 'true' || t.transferState != null)
    .filter((t) => p.get('savings') !== 'true' || t.categoryCode === 'SAVINGS')
    .filter((t) => !p.get('mark') || t.markId === Number(p.get('mark')))
    .filter((t) => !p.get('direction') || (p.get('direction') === 'OUT' ? t.amountMinor < 0 : t.amountMinor > 0))
    .filter((t) =>
      !q ? true
      : amount !== undefined ? Math.abs(t.amountMinor) === amount
      : `${t.merchantName} ${t.merchantKey} ${t.description}`.toLowerCase().includes(q.toLowerCase()),
    )
    .sort((a, b) => b.bookingDate.localeCompare(a.bookingDate) || b.id - a.id)
  const sum = items.reduce((s, t) => s + t.amountMinor, 0)
  return { ...(range ? {} : { month, months }), ...days, currency: 'RON', scope, totalMinor: scope === 'SPEND' ? -sum : sum, count: items.length, items }
}

export function demoCategory(url: URL): GetResponse<'/api/insights/categories/{id}'> {
  const id = Number(url.pathname.split('/').pop())
  const month = url.searchParams.get('month') ?? '2026-03'
  const c = CATEGORIES[id] ?? { code: 'OTHER', name: 'Other', kind: 'SPEND' as const }
  const sign = c.kind === 'INCOME' ? 1 : -1
  const rows = rowsFor(url)
  const [y, m] = month.split('-').map(Number)
  const trend = Array.from({ length: 12 }, (_, i) => {
    const d = new Date(y!, m! - 1 - (11 - i), 1)
    const ym = `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}`
    const amountMinor = rows.filter((t) => t.categoryId === id && t.bookingDate.startsWith(ym)).reduce((s, t) => s + sign * t.amountMinor, 0)
    return { month: ym, amountMinor, hasData: rows.length > 0 && MONTHS_WITH_DATA.includes(ym) }
  })
  const withData = trend.filter((t) => t.hasData)
  const byMerchant = new Map<string, { merchantId: number; name: string; amountMinor: number; transactionCount: number }>()
  const recurring = new Map<number, { subscriptionId: number; name: string; cadence: 'MONTHLY'; state: string; amountMinor: number; transactionCount: number }>()
  for (const t of rows.filter((t) => t.categoryId === id && t.bookingDate.startsWith(month))) {
    const r = recurringOf(t)
    if (r) {
      const e = recurring.get(r.subscriptionId) ?? { ...r, state: 'CONFIRMED', amountMinor: 0, transactionCount: 0 }
      e.amountMinor += sign * t.amountMinor
      e.transactionCount++
      recurring.set(r.subscriptionId, e)
      continue
    }
    const e = byMerchant.get(t.merchantKey) ?? {
      merchantId: t.merchantId,
      name: t.merchantName,
      amountMinor: 0,
      transactionCount: 0,
    }
    e.amountMinor += sign * t.amountMinor
    e.transactionCount++
    byMerchant.set(t.merchantKey, e)
  }
  return {
    category: { id, code: c.code, name: c.name, kind: c.kind },
    month,
    currency: 'RON',
    amountMinor: trend[11]!.amountMinor,
    trend,
    averageMinor: withData.length ? Math.round(withData.reduce((s, t) => s + t.amountMinor, 0) / withData.length) : undefined,
    merchants: [...byMerchant.values()].sort((a, b) => b.amountMinor - a.amountMinor),
    recurringMinor: [...recurring.values()].reduce((s, r) => s + r.amountMinor, 0),
    recurring: [...recurring.values()].sort((a, b) => b.amountMinor - a.amountMinor),
  }
}

/** The demo is paid on the 10th; the 25th shows what two pay days look like. */
export function demoCalendar(url: URL): GetResponse<'/api/calendar'> {
  const dates = rowsFor(url).map((t) => t.bookingDate).sort()
  return {
    currency: 'RON',
    currencies: dates.length > 0 ? ['RON'] : [],
    ...(dates.length > 0 ? { firstDay: dates[0]!, lastDay: dates.at(-1)! } : {}),
    payDays: [10, 25],
    suggestedPayDays: [],
  }
}

/** Each figure is the total of the demo list it links to, as in the backend (InsightService.stats). */
export function demoStats(url: URL): GetResponse<'/api/calendar/stats'> {
  const total = (extra: Record<string, string>) => {
    const list = new URL(url)
    for (const [k, v] of Object.entries(extra)) list.searchParams.set(k, v)
    return demoTransactions(list)
  }
  const spent = total({ scope: 'SPEND' })
  const incomeMinor = total({ scope: 'INCOME' }).totalMinor
  const recurringMinor = total({ scope: 'SPEND', recurring: 'true' }).totalMinor
  const byCategory = new Map<number | undefined, number>()
  for (const t of spent.items) byCategory.set(t.categoryId, (byCategory.get(t.categoryId) ?? 0) - t.amountMinor)
  const ranked = [...byCategory]
    .map(([id, spentMinor]) => ({ ...(id != null ? { categoryId: id } : {}), name: id != null ? CATEGORIES[id]!.name : 'Uncategorized', spentMinor }))
    .sort((a, b) => b.spentMinor - a.spentMinor || a.name.localeCompare(b.name))
  const rest = ranked.slice(5)
  return {
    from: spent.from,
    to: spent.to,
    currency: 'RON',
    spentMinor: spent.totalMinor,
    incomeMinor,
    leftMinor: incomeMinor - spent.totalMinor,
    unidentifiedInMinor: total({ uncategorized: 'true', direction: 'IN' }).totalMinor,
    recurringMinor,
    variableMinor: spent.totalMinor - recurringMinor,
    transfersOutMinor: -total({ transfers: 'true', direction: 'OUT' }).totalMinor || 0,
    transfersInMinor: total({ transfers: 'true', direction: 'IN' }).totalMinor,
    categories: ranked.slice(0, 5),
    restMinor: rest.reduce((s, c) => s + c.spentMinor, 0),
    restCount: rest.length,
    rest,
    marks: [{ markId: 4, outMinor: -total({ mark: '4', direction: 'OUT' }).totalMinor || 0, inMinor: total({ mark: '4', direction: 'IN' }).totalMinor }],
  }
}

export const demoMarks: GetResponse<'/api/marks'> = [
  { id: 1, code: 'RECURRING', name: 'Recurring', color: 'GRAY', icon: 'REPEAT', automatic: true, merchants: [], singles: 0 },
  { id: 2, code: 'OWN_TRANSFER', name: 'Between my accounts', color: 'VIOLET', icon: 'TRANSFER', automatic: true, merchants: [], singles: 0 },
  { id: 3, code: 'FAMILY', name: 'Family', color: 'MAGENTA', icon: 'HEART', automatic: false, merchants: [], singles: 0 },
  {
    id: 4, name: 'Getting around', color: 'ORANGE', icon: 'CAR', automatic: false, singles: 0,
    merchants: [{ merchantId: 3, name: 'Bolt' }, { merchantId: 4, name: 'Omv' }],
  },
]

export function demoTransactionMark(url: URL): GetResponse<'/api/transactions/{id}/mark'> {
  const t = LEDGER.find((x) => x.id === Number(url.pathname.split('/').at(-2)))
  return {
    choice: { single: false, ...(t?.markId === 4 ? { merchantMarkId: 4 } : {}) },
    similar: LEDGER.filter((x) => x.merchantKey === t?.merchantKey).length,
  }
}

/** The demo's savings transfer names one account; Main itself is never on the other side. */
export const demoCounterparts: GetResponse<'/api/counterparts'> = [
  {
    id: 1, label: 'ING ···0001', ibanMasked: 'RO00 •••• 0001', holder: 'Cont Economii', accountId: 2, learned: true, roundUp: false,
    maybeMine: false, transactions: 1, lastDate: '2026-03-12',
  },
]
