import { useEffect, useRef, useState, type ReactNode } from 'react'
import { Link } from 'react-router'
import { api, isDemo } from '../api/client'
import type { Category, Inbox, RecurringOverview, ReviewCard } from '../api/types'
import { cadenceWord, decimalToMinor, formatDay, formatMoney, formatSince, minorToDecimal } from '../lib/format'
import { START, answered, back, canGoBack, currentKey, orderCategories, skip, type QueueState } from '../lib/reviewQueue'
import { card as cardClass, primary, quiet, secondary } from '../lib/ui'
import { ShopTools } from '../transactions/ShopTools'
import { CategoryButtons, isTyping } from './CategoryButtons'
import { useApi } from '../lib/useApi'

type Cadence = NonNullable<ReviewCard['cadence']>

type Answer = (label: string, call: () => Promise<{ response: Response }>) => Promise<void>

/**
 * The review inbox (DESIGN: Review inbox): every decision the system needs, one card per merchant, most money first.
 * By default one question at a time (CP7.2): the card on screen, how far along the user is, Skip and Back; "See all"
 * shows the whole list (where Skip hides a card until the next upload). Swipe right accepts, left skips.
 */
export function ReviewPage() {
  const [version, setVersion] = useState(0)
  const [status, setStatus] = useState<string | null>(null)
  const [view, setView] = useState<'focus' | 'list'>('focus')
  const [queue, setQueue] = useState<QueueState>(START)
  const [done, setDone] = useState(0) // answered in this visit
  // "Sweep the small ones" (CP7.4): set aside for this visit, and the last sweep, to undo it.
  const [sweepAside, setSweepAside] = useState(false)
  const [lastSweep, setLastSweep] = useState<{ merchantIds: number[]; categoryId: number; label: string } | null>(null)
  const loaded = useApi<Inbox>(`review:${version}`, () => api.GET('/api/review'))
  // Keep the answered inbox on screen while the next one loads: no flash between questions.
  const lastInbox = useRef<Inbox | null>(null)
  if (loaded.kind === 'ok') lastInbox.current = loaded.data
  const categories = useApi<Category[]>('categories', () => api.GET('/api/categories'))
  const recurring = useApi<RecurringOverview>(`recurring:${version}`, () => api.GET('/api/subscriptions'))
  const splits = useApi(`balances:${version}`, () => api.GET('/api/splits/balances'))
  // What people owe for shared expenses, per currency: settled on its own page (CP6.22).
  const owed = new Map<string, number>()
  if (splits.kind === 'ok')
    for (const p of splits.data.people) if (p.openMinor > 0) owed.set(p.currency, (owed.get(p.currency) ?? 0) + p.openMinor)
  // And what the user owes people who paid for them (CP6.23).
  const ious = useApi(`ious:${version}`, () => api.GET('/api/ious'))
  const owing = new Map<string, number>()
  if (ious.kind === 'ok')
    for (const p of ious.data.people) if (p.openMinor > 0) owing.set(p.currency, (owing.get(p.currency) ?? 0) + p.openMinor)
  const sum = (m: Map<string, number>) => [...m].map(([currency, minor]) => formatMoney(minor, currency)).join(' + ')

  const inbox = lastInbox.current
  const keys = inbox ? inbox.cards.map((c) => c.key) : []
  const current = currentKey(keys, queue)

  const answerFor =
    (key: string): Answer =>
    async (label, call) => {
      setStatus(`${label}…`)
      const { response } = await call()
      if (response.ok) {
        setStatus(`${label}: done.`)
        setQueue((q) => answered(q, key))
        setDone((n) => n + 1)
        setVersion((v) => v + 1)
      } else {
        setStatus(isDemo ? 'Answering needs the real app: the demo has no server.' : `${label} failed (HTTP ${response.status}).`)
      }
    }
  // The list's Skip hides a card until the next upload; the one-at-a-time Skip only moves it to the end of the line.
  const hide = (card: ReviewCard) =>
    answerFor(card.key)('Skipped until the next upload', () => api.POST('/api/review/skip', { body: { key: card.key } }))
  const later = (card: ReviewCard) => setQueue((q) => skip(q, card.key))

  useEffect(() => {
    if (view !== 'focus' || !current) return
    const onKey = (e: KeyboardEvent) => {
      if (e.metaKey || e.ctrlKey || e.altKey || isTyping(e.target)) return
      if (e.key === 's' || e.key === 'S') {
        e.preventDefault()
        setQueue((q) => skip(q, current))
      } else if (e.key === 'b' || e.key === 'B') {
        e.preventDefault()
        setQueue((q) => back(keys, q))
      }
    }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [view, current, keys.join('|')])

  if (!inbox && loaded.kind === 'error')
    return (
      <p role="alert" className="py-12 text-center text-bad">
        Could not load the review inbox ({loaded.message}).
      </p>
    )
  if (!inbox) return <p className="py-12 text-center text-muted">Loading…</p>
  const { cards, possible } = inbox
  const categoryList = categories.kind === 'ok' ? categories.data : []
  // "Same as…" targets for a proposal: the confirmed recurring payments and the other proposals.
  const payments: MergeTarget[] = [
    ...(recurring.kind === 'ok'
      ? recurring.data.groups.flatMap((g) =>
          g.items.map((i) => ({ id: i.id, name: i.name, merchantId: i.merchantId, income: g.kind === 'INCOME' })),
        )
      : []),
    ...[...cards, ...possible]
      .filter((c) => c.kind === 'SUBSCRIPTION')
      .map((c) => ({ id: c.subscriptionId!, name: c.name, merchantId: c.merchantId, income: c.direction === 'IN' })),
  ]

  const render = (card: ReviewCard, focus: boolean) => {
    const answer = answerFor(card.key)
    const who = (
      <div className="mt-1">
        <ShopTools merchantId={card.merchantId} onRenamed={() => setVersion((v) => v + 1)} />
      </div>
    )
    const skipIt = () => (focus ? later(card) : void hide(card))
    return card.kind === 'SUBSCRIPTION' ? (
      <SubscriptionCard
        key={card.key}
        who={who}
        card={card}
        answer={answer}
        skip={skipIt}
        targets={payments.filter(
          (p) => p.id !== card.subscriptionId && p.merchantId !== card.merchantId && p.income === (card.direction === 'IN'),
        )}
      />
    ) : card.kind === 'POSSIBLE_DUPLICATE' ? (
      <DuplicateCard key={card.key} card={card} answer={answer} skip={skipIt} />
    ) : card.kind === 'TRANSFER_TIE' ? (
      <TransferTieCard key={card.key} card={card} answer={answer} skip={skipIt} />
    ) : card.kind === 'CONFIRM_CATEGORY' ? (
      <ConfirmCategoryCard key={card.key} who={who} card={card} categories={categoryList} usage={inbox.categoryOrder} answer={answer} skip={skipIt} hotkeys={focus} />
    ) : card.kind === 'UPCOMING_CHARGE' ? (
      <ReminderCard key={card.key} card={card} answer={answer} skip={skipIt} />
    ) : card.kind === 'PRICE_CHANGE' || card.kind === 'MISSED_CHARGE' ? (
      <AlertCard key={card.key} card={card} answer={answer} skip={skipIt} />
    ) : (
      <MerchantCard key={card.key} who={who} card={card} categories={categoryList} usage={inbox.categoryOrder} answer={answer} skip={skipIt} hotkeys={focus} />
    )
  }

  const splitsLink = (owed.size > 0 || owing.size > 0) && (
    <Link to="/splits" className="flex items-center justify-between rounded-2xl bg-surface px-4 py-3 text-sm shadow-card ring-1 ring-hairline">
      <span className="text-ink">
        Splits to settle: {[owed.size > 0 && `people owe you ${sum(owed)}`, owing.size > 0 && `you owe ${sum(owing)}`]
          .filter(Boolean)
          .join(', ')}
      </span>
      <span aria-hidden className="text-muted">
        ›
      </span>
    </Link>
  )
  const progress = (
    <div>
      <div className="flex items-baseline justify-between text-sm">
        <span className="text-ink-2">Spending with a category</span>
        <span className="font-medium text-ink tabular-nums">{inbox.categorizedPct}%</span>
      </div>
      <div role="meter" aria-label="Spending with a category" aria-valuemin={0} aria-valuemax={100} aria-valuenow={inbox.categorizedPct} className="mt-1.5 h-2 rounded-full bg-bar-track">
        <div className="h-2 rounded-full bg-bar transition-[width] duration-500" style={{ width: `${inbox.categorizedPct}%` }} />
      </div>
    </div>
  )
  const card = cards.find((c) => c.key === current)
  const sweep = inbox.sweep
  // The sweep comes up when the next question would be one of its small merchants.
  const sweepNow =
    view === 'focus' && !!sweep && !sweepAside && card?.kind === 'UNCATEGORIZED_MERCHANT' && sweep.merchantIds.includes(card.merchantId)
  const doSweep = (categoryId: number, name: string) => {
    const body = { merchantIds: sweep!.merchantIds, categoryId }
    const label = `${sweep!.merchantIds.length} small shops → ${name}`
    void answerFor('sweep')(label, async () => {
      const r = await api.POST('/api/review/merchants/sweep', { body })
      if (r.response.ok) setLastSweep({ ...body, label })
      return r
    })
  }
  const undoSweep = () => {
    const body = lastSweep!
    setLastSweep(null)
    void answerFor('sweep-undo')('Sweep undone', () =>
      api.POST('/api/review/merchants/sweep/undo', { body: { merchantIds: body.merchantIds, categoryId: body.categoryId } }),
    )
  }
  const sweepCard = sweep && (
    <SweepCard
      sweep={sweep}
      categories={categoryList}
      usage={inbox.categoryOrder}
      hotkeys={sweepNow}
      onSweep={doSweep}
      onAside={view === 'focus' ? () => setSweepAside(true) : undefined}
    />
  )

  return (
    <div className="space-y-4">
      <div className="flex items-start justify-between gap-3">
        <div>
          <h1 className="text-xl font-semibold text-ink">Review</h1>
          <p className="mt-1 text-sm text-ink-2">
            {cards.length === 0
              ? 'Nothing needs your attention.'
              : view === 'focus'
                ? `${cards.length} left${done > 0 ? ` · ${done} answered` : ''}, most money first.`
                : `${cards.length} ${cards.length === 1 ? 'question' : 'questions'}, most money first. A few answers fix most of the picture.`}
          </p>
        </div>
        {cards.length > 0 && (
          <button type="button" className={secondary} onClick={() => setView(view === 'focus' ? 'list' : 'focus')}>
            {view === 'focus' ? 'See all' : 'One at a time'}
          </button>
        )}
      </div>
      {progress}
      {splitsLink}
      <p aria-live="polite" className="min-h-5 text-sm text-ink-2">
        {status}
        {lastSweep && (
          <button type="button" className="ml-2 text-bar underline" onClick={undoSweep}>
            Undo
          </button>
        )}
      </p>
      {sweepNow && sweepCard}
      {view === 'list' && sweepCard}
      {view === 'focus' && card && !sweepNow && (
        <>
          <ul key={card.key} className="animate-[fadein_.2s_ease-out]">
            {render(card, true)}
          </ul>
          <div className="flex items-center gap-2">
            <button type="button" className={secondary} disabled={!canGoBack(keys, queue)} onClick={() => setQueue((q) => back(keys, q))}>
              ‹ Back
            </button>
            <button type="button" className={secondary} onClick={() => later(card)}>
              Skip for now
            </button>
            <span className="ml-auto hidden text-xs text-muted [@media(pointer:fine)]:inline">
              <kbd>1</kbd>–<kbd>9</kbd> answer · <kbd>S</kbd> skip · <kbd>B</kbd> back
            </span>
          </div>
        </>
      )}
      {view === 'focus' && cards.length === 0 && (
        <div className={`${cardClass} text-center`}>
          <p className="text-ink">All caught up.</p>
          <p className="mt-1 text-sm text-ink-2">New questions come with your next upload.</p>
        </div>
      )}
      {view === 'list' && cards.length > 0 && <ul className="space-y-3">{cards.map((c) => render(c, false))}</ul>}
      {possible.length > 0 && (
        <details className="rounded-2xl bg-surface p-4 shadow-card ring-1 ring-hairline">
          <summary className="cursor-pointer text-sm font-medium text-ink-2">
            Possible recurring payments ({possible.length})
          </summary>
          <p className="mt-2 text-xs text-muted">Weaker patterns: fewer charges or less regular. Confirm the ones you recognise.</p>
          <ul className="mt-3 space-y-3">{possible.map((c) => render(c, false))}</ul>
        </details>
      )}
      <Link to="/" className="inline-block text-sm text-bar underline">
        Back to the overview
      </Link>
    </div>
  )
}

/**
 * "Sweep the small ones" (CP7.4): after the merchants worth a question each, the many small ones left are answered
 * together (one rule each, as if answered one by one; hand-set categories stay). Undo is offered right after.
 */
function SweepCard({
  sweep,
  categories,
  usage,
  hotkeys,
  onSweep,
  onAside,
}: {
  sweep: NonNullable<Inbox['sweep']>
  categories: Category[]
  usage: number[]
  hotkeys: boolean
  onSweep: (categoryId: number, name: string) => void
  onAside?: () => void
}) {
  const money = (minor: number) => formatMoney(minor, sweep.currency)
  const other = categories.find((c) => c.code === 'OTHER')
  const choices = orderCategories(
    categories.filter((c) => c.kind === 'SPEND' && c.id !== other?.id),
    usage,
    'OUT',
  ).map((c) => ({ key: String(c.id), label: c.name, onPick: () => onSweep(c.id, c.name) }))
  return (
    <section aria-label="Small shops" className={`${cardClass} space-y-3`}>
      <div>
        <p className="text-xs font-medium tracking-wide text-muted uppercase">The small ones</p>
        <p className="mt-1 text-lg text-ink">
          {sweep.merchants.length} small shops, each under {money(sweep.eachUnderMinor)}
        </p>
        <p className="mt-1 text-sm text-ink-2">
          {money(sweep.totalMinor)} together, {sweep.sharePct}% of your spending. Answer them all at once, or one by one.
        </p>
      </div>
      {other && (
        <button type="button" className={primary} onClick={() => onSweep(other.id, other.name)}>
          Put them all in {other.name}
        </button>
      )}
      <div>
        <p className="mb-1.5 text-xs text-ink-2">Or all in</p>
        <CategoryButtons label="Category for all the small shops" choices={choices} hotkeys={hotkeys} limit={6} />
      </div>
      <details className="text-sm">
        <summary className="cursor-pointer text-ink-2">Show them</summary>
        <ul className="mt-2 max-h-72 space-y-1 overflow-y-auto pr-1">
          {sweep.merchants.map((m) => (
            <li key={m.merchantId} className="flex justify-between gap-3 text-ink-2">
              <span className="truncate">{m.name}</span>
              <span className="shrink-0 tabular-nums">{money(m.sentMinor)}</span>
            </li>
          ))}
        </ul>
      </details>
      {onAside && (
        <button type="button" className="text-sm text-muted hover:underline" onClick={onAside}>
          Answer them one by one
        </button>
      )}
    </section>
  )
}

/** A card that follows the finger: past 80 px right accepts, left rejects; buttons do the same without swiping. */
function Swipeable({ onRight, onLeft, children }: { onRight?: () => void; onLeft: () => void; children: ReactNode }) {
  const start = useRef<number | null>(null)
  const [dx, setDx] = useState(0)
  const end = () => {
    if (dx > 80 && onRight) onRight()
    else if (dx < -80) onLeft()
    start.current = null
    setDx(0)
  }
  return (
    <li
      onPointerDown={(e) => {
        if (e.pointerType !== 'mouse' && !(e.target as HTMLElement).closest('a, button, input, select, label')) start.current = e.clientX
      }}
      onPointerMove={(e) => start.current !== null && setDx(e.clientX - start.current)}
      onPointerUp={end}
      onPointerCancel={() => {
        start.current = null
        setDx(0)
      }}
      style={{ transform: dx ? `translateX(${dx}px)` : undefined, touchAction: 'pan-y' }}
      className="rounded-2xl bg-surface p-4 shadow-card ring-1 ring-hairline transition-transform"
    >
      {children}
    </li>
  )
}

type MergeTarget = { id: number; name: string; merchantId: number; income: boolean }

function SubscriptionCard({
  who,
  card,
  answer,
  skip,
  targets,
}: {
  who: ReactNode
  card: ReviewCard
  answer: Answer
  skip: () => void
  targets: MergeTarget[]
}) {
  const [editing, setEditing] = useState(false)
  const id = card.subscriptionId!
  const amount = formatMoney(card.expectedAmountMinor!, card.currency)
  const confirm = (body: { name?: string; cadence?: Cadence; expectedAmountMinor?: number } = {}) =>
    void answer(`${body.name ?? card.name} confirmed`, () =>
      api.POST('/api/subscriptions/{id}/confirm', { params: { path: { id } }, body }),
    )
  const reject = () =>
    void answer(`${card.name} is not recurring`, () => api.POST('/api/subscriptions/{id}/reject', { params: { path: { id } } }))
  const income = card.direction === 'IN'
  // A salary in two parts is two cards: the day of month tells them apart.
  const day =
    card.cadence === 'MONTHLY' && card.nextExpectedDate ? ` around the ${ordinal(Number(card.nextExpectedDate.slice(8, 10)))}` : ''

  return (
    <Swipeable onRight={() => confirm()} onLeft={reject}>
      <p className="text-xs font-medium tracking-wide text-muted uppercase">{income ? 'Recurring income?' : 'Subscription?'}</p>
      <p className="mt-1 text-ink">
        <span className="font-medium">{card.name}</span>, {card.amountKind === 'VARIABLE' ? 'about ' : ''}
        {amount} {cadenceWord(card.cadence!)}
        {income ? day : ''} since {formatSince(card.since!)}.{' '}
        {income ? 'Is this regular income, like a salary?' : 'Is this a subscription?'}
      </p>
      <p className="mt-1 text-xs text-muted">
        {card.occurrences} {income ? 'payments received' : 'charges'}, {formatMoney(card.affectedMinor, card.currency)} so far
        {card.nextExpectedDate ? ` · next around ${formatDay(card.nextExpectedDate)}` : ''}
      </p>
      {who}
      {editing ? (
        <>
          <EditForm card={card} onSave={confirm} onCancel={() => setEditing(false)} />
          {card.lowestMinor != null && card.highestMinor != null && card.lowestMinor < card.highestMinor && (
            <SplitForm card={card} answer={answer} />
          )}
          {targets.length > 0 && <MergeForm card={card} targets={targets} answer={answer} />}
        </>
      ) : (
        <div className="mt-3 flex flex-wrap items-center gap-2">
          <button type="button" className={primary} onClick={() => confirm()}>
            Yes
          </button>
          <button type="button" className={secondary} onClick={reject}>
            Not recurring
          </button>
          <button type="button" className={secondary} onClick={() => setEditing(true)}>
            Edit
          </button>
          <button type="button" className={quiet} onClick={skip}>
            Skip
          </button>
        </div>
      )}
    </Swipeable>
  )
}

function EditForm({
  card,
  onSave,
  onCancel,
}: {
  card: ReviewCard
  onSave: (body: { name?: string; cadence?: Cadence; expectedAmountMinor?: number }) => void
  onCancel: () => void
}) {
  const [name, setName] = useState(card.name)
  const [amount, setAmount] = useState(minorToDecimal(card.expectedAmountMinor!, card.currency) as string)
  const [cadence, setCadence] = useState<Cadence>(card.cadence ?? 'MONTHLY')
  const minor = decimalToMinor(amount, card.currency)
  const valid = name.trim() !== '' && name.trim().length <= 100 && minor !== null && minor > 0
  const field = 'mt-1 block w-full rounded-lg bg-page px-2 py-1.5 text-sm text-ink ring-1 ring-hairline'
  return (
    <form
      className="mt-3 space-y-2"
      onSubmit={(e) => {
        e.preventDefault()
        if (valid) onSave({ name: name.trim(), cadence, expectedAmountMinor: minor })
      }}
    >
      <label className="block text-xs text-ink-2">
        Name
        <input value={name} onChange={(e) => setName(e.target.value)} maxLength={100} className={field} />
      </label>
      <div className="flex gap-2">
        <label className="block flex-1 text-xs text-ink-2">
          Amount ({card.currency})
          <input
            value={amount}
            onChange={(e) => setAmount(e.target.value)}
            inputMode="decimal"
            aria-invalid={minor === null}
            className={field}
          />
        </label>
        <label className="block flex-1 text-xs text-ink-2">
          How often
          <select value={cadence} onChange={(e) => setCadence(e.target.value as Cadence)} className={field}>
            <option value="DAILY">Daily</option>
            <option value="WEEKLY">Weekly</option>
            <option value="BIWEEKLY">Every two weeks</option>
            <option value="MONTHLY">Monthly</option>
            <option value="QUARTERLY">Quarterly</option>
            <option value="YEARLY">Yearly</option>
          </select>
        </label>
      </div>
      {minor === null && <p className="text-xs text-bad">Type the amount like 49.99.</p>}
      <div className="flex gap-2">
        <button type="submit" className={primary} disabled={!valid}>
          Confirm
        </button>
        <button type="button" className={secondary} onClick={onCancel}>
          Cancel
        </button>
      </div>
    </form>
  )
}

/**
 * "Two plans?" (DESIGN: split, "two plans from one merchant"): charges below an amount and those at or above it are
 * separate from now on, e.g. a 9.99 plan and occasional 11–12 purchases at the same merchant.
 */
function SplitForm({ card, answer }: { card: ReviewCard; answer: Answer }) {
  const low = card.lowestMinor!
  const high = card.highestMinor!
  const [at, setAt] = useState(minorToDecimal(Math.round((low + high) / 2), card.currency) as string)
  const minor = decimalToMinor(at, card.currency)
  const valid = minor !== null && minor > low && minor <= high
  const split = () =>
    valid &&
    void answer(`${card.name} split at ${formatMoney(minor, card.currency)}`, () =>
      api.POST('/api/subscriptions/{id}/split', { params: { path: { id: card.subscriptionId! } }, body: { atMinor: minor } }),
    )
  return (
    <div className="mt-3 space-y-2 border-t border-hairline pt-3">
      <label className="block text-xs text-ink-2">
        Two different things? Its charges go from {formatMoney(low, card.currency)} to {formatMoney(high, card.currency)}.
        Split at ({card.currency})
        <input
          value={at}
          onChange={(e) => setAt(e.target.value)}
          inputMode="decimal"
          aria-invalid={!valid}
          className="mt-1 block w-full rounded-lg bg-page px-2 py-1.5 text-sm text-ink ring-1 ring-hairline"
        />
      </label>
      <p className={`text-xs ${valid ? 'text-muted' : 'text-bad'}`}>
        {valid
          ? `Below ${formatMoney(minor, card.currency)} is one plan, from it upwards the other; each recurring part is asked about on its own.`
          : `Type an amount above ${formatMoney(low, card.currency)} and up to ${formatMoney(high, card.currency)}.`}
      </p>
      <button type="button" className={secondary} disabled={!valid} onClick={split}>
        Split
      </button>
    </div>
  )
}

/**
 * "Same as…" (DESIGN: merge, "same service, two merchant keys"): the proposal is another recurring payment under a new
 * merchant name (a renamed service, a second billing entity). Its merchant is treated as that one's from then on.
 */
function MergeForm({ card, targets, answer }: { card: ReviewCard; targets: MergeTarget[]; answer: Answer }) {
  const [into, setInto] = useState('')
  const target = targets.find((t) => t.id === Number(into))
  const merge = () =>
    target &&
    void answer(`${card.name} merged into ${target.name}`, () =>
      api.POST('/api/subscriptions/{id}/merge', { params: { path: { id: card.subscriptionId! } }, body: { into: target.id } }),
    )
  return (
    <div className="mt-3 space-y-2 border-t border-hairline pt-3">
      <label className="block text-xs text-ink-2">
        Or is it one you already have, under another name?
        <select
          value={into}
          onChange={(e) => setInto(e.target.value)}
          className="mt-1 block w-full rounded-lg bg-page px-2 py-1.5 text-sm text-ink ring-1 ring-hairline"
        >
          <option value="">Choose…</option>
          {targets.map((t) => (
            <option key={t.id} value={t.id}>
              {t.name}
            </option>
          ))}
        </select>
      </label>
      {target && (
        <p className="text-xs text-muted">
          {card.name} will count as {target.name} everywhere, including future imports.
        </p>
      )}
      <button type="button" className={secondary} disabled={!target} onClick={merge}>
        Same as {target?.name ?? '…'}
      </button>
    </div>
  )
}

type AlertAction = 'GOT_IT' | 'END' | 'STILL_ACTIVE' | 'CANCELLED'

/** "Netflix went from 49.99 to 59.99 RON" · "Gym usually charges around the 5th: nothing this time". */
function AlertCard({ card, answer, skip }: { card: ReviewCard; answer: Answer; skip: () => void }) {
  const id = card.alertId!
  const price = card.kind === 'PRICE_CHANGE'
  const act = (action: AlertAction, label: string) =>
    void answer(`${card.name}: ${label}`, () => api.POST('/api/review/alerts/{id}', { params: { path: { id } }, body: { action } }))
  const income = card.direction === 'IN'
  const [accept, reject] = price
    ? ([['GOT_IT', 'Got it'], ['END', 'Mark ended']] as const)
    : ([['STILL_ACTIVE', 'Still active'], ['CANCELLED', income ? 'Stopped' : 'Cancelled']] as const)
  // DESIGN: "usually charges around the 5th" for monthly payments; the due date itself for the other cadences.
  const due = !card.dueDate ? '' : card.cadence === 'MONTHLY' ? `the ${ordinal(Number(card.dueDate.slice(8, 10)))}` : formatDay(card.dueDate)
  return (
    <Swipeable onRight={() => act(accept[0], accept[1].toLowerCase())} onLeft={() => act(reject[0], reject[1].toLowerCase())}>
      <p className="text-xs font-medium tracking-wide text-muted uppercase">
        {price ? (income ? 'Income changed' : 'Price change') : income ? 'Missed income' : 'Missed charge'}
      </p>
      <p className="mt-1 text-ink">
        {price ? (
          <>
            <span className="font-medium">{card.name}</span> went from {formatMoney(card.previousAmountMinor!, card.currency)} to{' '}
            {formatMoney(card.newAmountMinor!, card.currency)}.
          </>
        ) : (
          <>
            <span className="font-medium">{card.name}</span> usually {income ? 'pays you' : 'charges'} around {due} ({cadenceWord(card.cadence!)}).
            Nothing has arrived since {formatDay(card.dueDate!)}. {income ? 'Has it stopped?' : 'Cancelled?'}
          </>
        )}
      </p>
      <p className="mt-1 text-xs text-muted">
        {price
          ? `Got it keeps it with the new ${income ? 'amount' : 'price'}.`
          : `Still active skips this one; ${income ? 'Stopped' : 'Cancelled'} ends it.`}
      </p>
      <div className="mt-3 flex flex-wrap items-center gap-2">
        <button type="button" className={primary} onClick={() => act(accept[0], accept[1].toLowerCase())}>
          {accept[1]}
        </button>
        <button type="button" className={secondary} onClick={() => act(reject[0], reject[1].toLowerCase())}>
          {reject[1]}
        </button>
        <button type="button" className={quiet} onClick={skip}>
          Skip
        </button>
      </div>
    </Swipeable>
  )
}

/**
 * "Kaufland → Groceries?": a merchant only a keyword categorized. "Right" makes that category the user's (a rule for
 * money sent), which is what makes its spending reviewed; "Change" picks another one.
 */
function ConfirmCategoryCard({
  who,
  card,
  categories,
  usage,
  answer,
  skip,
  hotkeys = false,
}: {
  who: ReactNode
  card: ReviewCard
  categories: Category[]
  usage: number[]
  answer: Answer
  skip: () => void
  hotkeys?: boolean
}) {
  const [changing, setChanging] = useState(false)
  const count = card.transactionCount ?? 0
  const set = (categoryId: number, name: string) =>
    void answer(`${card.name} → ${name}`, () =>
      api.POST('/api/review/merchants/{merchantId}/category', {
        params: { path: { merchantId: card.merchantId } },
        body: { categoryId, direction: 'OUT' },
      }),
    )
  const right = () => set(card.categoryId!, card.categoryName!)
  useEffect(() => {
    if (!hotkeys || changing) return
    const onKey = (e: KeyboardEvent) => {
      if (e.key !== 'Enter' || e.metaKey || e.ctrlKey || e.altKey || isTyping(e.target)) return
      if (e.target instanceof HTMLButtonElement || e.target instanceof HTMLAnchorElement) return // Enter on a focused button or link is for that
      e.preventDefault()
      right()
    }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  })
  const spend = orderCategories(
    categories.filter((c) => (c.kind === 'SPEND' || c.kind === 'TRANSFER') && c.id !== card.categoryId),
    usage,
    'OUT',
  )
  return (
    <Swipeable onRight={right} onLeft={skip}>
      <p className="text-xs font-medium tracking-wide text-muted uppercase">Is this right?</p>
      <p className="mt-1 text-lg text-ink">
        <span className="font-medium">{card.name}</span> → <span className="font-medium">{card.categoryName}</span>
      </p>
      {who}
      <p className="mt-1 text-xs text-muted">
        {formatMoney(card.affectedMinor, card.currency)} in {count} {count === 1 ? 'payment' : 'payments'}, categorized by a
        keyword. Your answer applies to all of them, past and future.
      </p>
      {changing ? (
        <div className="mt-3 space-y-2">
          <p className="text-xs text-ink-2">It is</p>
          <CategoryButtons
            label={`Category for ${card.name}`}
            choices={spend.map((c) => ({ key: String(c.id), label: c.name, onPick: () => set(c.id, c.name) }))}
            hotkeys={hotkeys}
          />
          <button type="button" className="text-sm text-muted hover:underline" onClick={() => setChanging(false)}>
            Cancel
          </button>
        </div>
      ) : (
        <div className="mt-3 flex flex-wrap items-center gap-2">
          <button type="button" className={primary} onClick={right}>
            Right
            {hotkeys && <kbd className="ml-1.5 hidden rounded bg-white/20 px-1 text-[10px] [@media(pointer:fine)]:inline">Enter</kbd>}
          </button>
          <button type="button" className={secondary} onClick={() => setChanging(true)}>
            No, it is…
          </button>
          {!hotkeys && (
            <button type="button" className={quiet} onClick={skip}>
              Skip
            </button>
          )}
        </div>
      )}
    </Swipeable>
  )
}

/** "Netflix charges 49.99 RON on Aug 15 (in 2 days)": the reminder the user asked for on the Recurring screen. */
function ReminderCard({ card, answer, skip }: { card: ReviewCard; answer: Answer; skip: () => void }) {
  const id = card.subscriptionId!
  const due = card.dueDate!
  const today = new Date()
  const days = Math.round(
    (Date.UTC(Number(due.slice(0, 4)), Number(due.slice(5, 7)) - 1, Number(due.slice(8, 10))) -
      Date.UTC(today.getFullYear(), today.getMonth(), today.getDate())) /
      86_400_000,
  )
  const when = days <= 0 ? 'today' : days === 1 ? 'tomorrow' : `in ${days} days`
  const gotIt = () =>
    void answer(`${card.name}: reminder answered`, () => api.POST('/api/review/reminders/{subscriptionId}', { params: { path: { subscriptionId: id } } }))
  return (
    <Swipeable onRight={gotIt} onLeft={skip}>
      <p className="text-xs font-medium tracking-wide text-muted uppercase">Upcoming charge</p>
      <p className="mt-1 text-ink">
        <span className="font-medium">{card.name}</span> charges {card.amountKind === 'VARIABLE' ? 'about ' : ''}
        {formatMoney(card.expectedAmountMinor!, card.currency)} on {formatDay(due)} ({when}).
      </p>
      <p className="mt-1 text-xs text-muted">The reminder you set on the Recurring screen. Got it hides it until the next charge.</p>
      <div className="mt-3 flex flex-wrap items-center gap-2">
        <button type="button" className={primary} onClick={gotIt}>
          Got it
        </button>
        <button type="button" className={quiet} onClick={skip}>
          Skip
        </button>
      </div>
    </Swipeable>
  )
}

/** 1 → "1st", 22 → "22nd", 13 → "13th". */
function ordinal(n: number): string {
  const suffix = n % 100 >= 11 && n % 100 <= 13 ? 'th' : ({ 1: 'st', 2: 'nd', 3: 'rd' } as Record<number, string>)[n % 10] ?? 'th'
  return `${n}${suffix}`
}

/** "Same 120 RON at Emag, pending and posted": the pending one is replaced, or both stay. */
function DuplicateCard({ card, answer, skip }: { card: ReviewCard; answer: Answer; skip: () => void }) {
  const id = card.duplicateId!
  const decide = (same: boolean) =>
    void answer(same ? `${card.name}: same payment` : `${card.name}: different payments`, () =>
      api.POST('/api/review/duplicates/{id}', { params: { path: { id } }, body: { same } }),
    )
  const pending = formatMoney(Math.abs(card.pendingAmountMinor!), card.currency)
  const posted = formatMoney(Math.abs(card.postedAmountMinor!), card.currency)
  return (
    <Swipeable onRight={() => decide(true)} onLeft={() => decide(false)}>
      <p className="text-xs font-medium tracking-wide text-muted uppercase">Possible duplicate</p>
      <p className="mt-1 text-ink">
        {pending === posted ? `Same ${pending}` : `${pending} then ${posted}`} at <span className="font-medium">{card.name}</span>,
        pending on {formatDay(card.pendingDate!)} and posted on {formatDay(card.postedDate!)}. Is it one payment?
      </p>
      <p className="mt-1 text-xs text-muted">If it is, only the posted one counts.</p>
      <div className="mt-3 flex flex-wrap items-center gap-2">
        <button type="button" className={primary} onClick={() => decide(true)}>
          Same
        </button>
        <button type="button" className={secondary} onClick={() => decide(false)}>
          Different
        </button>
        <button type="button" className={quiet} onClick={skip}>
          Skip
        </button>
      </div>
    </Swipeable>
  )
}

/**
 * "Which transfer is this?": money that matches the same amount in more than one of your accounts, equally well. Picking
 * one pairs them (neither is spending any more); "None of these" leaves it ordinary money and never asks again.
 */
function TransferTieCard({ card, answer, skip }: { card: ReviewCard; answer: Answer; skip: () => void }) {
  const tie = card.transferTie!
  const out = tie.amountMinor < 0
  const amount = formatMoney(Math.abs(tie.amountMinor), card.currency)
  // Between currencies the other side is another amount: show it (CP6.19).
  const converted = tie.options.some((o) => o.currency !== card.currency)
  const decide = (pairWith?: number, label = 'Not a transfer between your accounts') =>
    void answer(label, () =>
      api.POST('/api/review/transfers/{transactionId}', {
        params: { path: { transactionId: tie.transactionId } },
        body: pairWith === undefined ? {} : { pairWith },
      }),
    )
  return (
    <Swipeable onLeft={skip}>
      <p className="text-xs font-medium tracking-wide text-muted uppercase">Which transfer is this?</p>
      <p className="mt-1 text-ink">
        {amount} {out ? 'left' : 'arrived in'} <span className="font-medium">{tie.accountName}</span> on {formatDay(tie.date)}.
        {converted ? 'Money that fits your exchange rate' : 'The same amount'} {out ? 'arrived in' : 'left'} your accounts more
        than once around then. Which one is the other side?
      </p>
      <p className="mt-1 text-xs text-muted">
        A transfer between your own accounts is not spending. Until you answer, this money is not paired with anything.
      </p>
      <div className="mt-3 flex flex-wrap items-center gap-2">
        {tie.options.map((o) => (
          <button
            key={o.transactionId}
            type="button"
            className={secondary}
            title={o.description}
            onClick={() => decide(o.transactionId, `Paired with ${o.accountName} on ${formatDay(o.date)}`)}
          >
            {o.accountName}, {formatDay(o.date)}
            {o.currency !== card.currency && `, ${formatMoney(Math.abs(o.amountMinor), o.currency)}`}
          </button>
        ))}
        <button type="button" className={secondary} onClick={() => decide()}>
          None of these
        </button>
        <button type="button" className={quiet} onClick={skip}>
          Skip
        </button>
      </div>
    </Swipeable>
  )
}

type Direction = 'IN' | 'OUT'

/**
 * An uncategorized merchant or person. Money sent and money received are answered separately (a person you pay rent
 * to may also pay you back, and that is not rent); a card with only one of them asks only about that one. One tap on
 * a category answers a one-way card (CP7.2); a two-way card takes one tap per direction.
 */
function MerchantCard({
  who,
  card,
  categories,
  usage,
  answer,
  skip,
  hotkeys = false,
}: {
  who: ReactNode
  card: ReviewCard
  categories: Category[]
  usage: number[]
  answer: Answer
  skip: () => void
  hotkeys?: boolean
}) {
  const [sent, setSent] = useState<Category | null>(null)
  const [received, setReceived] = useState<Category | 'same' | null>(null)
  const hasSent = (card.sentCount ?? 0) > 0
  const hasReceived = (card.receivedCount ?? 0) > 0
  const both = hasSent && hasReceived
  const money = (minor: number | undefined) => formatMoney(minor ?? 0, card.currency)
  const transfer = categories.find((c) => c.code === 'TRANSFER')

  const post = (categoryId: number, direction?: Direction) =>
    api.POST('/api/review/merchants/{merchantId}/category', {
      params: { path: { merchantId: card.merchantId } },
      body: { categoryId, ...(direction ? { direction } : {}) },
    })
  /** `paidBack`: the money received pays the sent money back, so it nets the sent category. */
  const apply = (out: Category | undefined, into: Category | undefined, paidBack = false) => {
    const parts = [out && `sent → ${out.name}`, into && (paidBack ? 'received → paying me back' : `received → ${into.name}`)]
      .filter(Boolean)
    if (parts.length === 0) return
    void answer(`${card.name}: ${parts.join(', ')}`, async () => {
      if (out && into && out.id === into.id) return post(out.id)
      if (out) {
        const r = await post(out.id, 'OUT')
        if (!into || !r.response.ok) return r
      }
      return post(into!.id, 'IN')
    })
  }
  const pickSent = (c: Category) => {
    if (!both) return apply(c, undefined)
    setSent(c)
    if (received) apply(c, received === 'same' ? c : received, received === 'same')
  }
  const pickReceived = (c: Category | 'same') => {
    if (!both) return c === 'same' ? undefined : apply(undefined, c)
    setReceived(c)
    if (sent) apply(sent, c === 'same' ? sent : c, c === 'same')
  }
  // A category suggested from the user's answers for similar names (CP7.3) comes first; only one-way cards get one.
  const suggested = categories.find((c) => c.id === card.suggestedCategoryId)
  const choices = (direction: Direction, pick: (c: Category) => void, chosen: Category | 'same' | null) => [
    ...(suggested && !both
      ? [{ key: 'suggested', label: `Suggested: ${suggested.name}`, onPick: () => pick(suggested), accent: true }]
      : []),
    ...orderCategories(categories, usage, direction)
      .filter((c) => both || c.id !== suggested?.id)
      .map((c) => ({
        key: String(c.id),
        label: c.name,
        onPick: () => pick(c),
        selected: chosen !== 'same' && chosen?.id === c.id,
      })),
  ]
  useEffect(() => {
    if (!hotkeys || !suggested || both) return
    const onKey = (e: KeyboardEvent) => {
      if (e.key !== 'Enter' || e.metaKey || e.ctrlKey || e.altKey || isTyping(e.target)) return
      if (e.target instanceof HTMLButtonElement || e.target instanceof HTMLAnchorElement) return // Enter on a focused button or link is for that
      e.preventDefault()
      if (hasSent) pickSent(suggested)
      else pickReceived(suggested)
    }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  })
  const paidBackChoice =
    sent?.kind === 'SPEND'
      ? [{ key: 'same', label: `Paying me back (less ${sent.name})`, onPick: () => pickReceived('same'), selected: received === 'same', accent: true }]
      : []

  return (
    <Swipeable onLeft={skip}>
      <p className="text-xs font-medium tracking-wide text-muted uppercase">{both ? 'Money both ways' : 'Uncategorized'}</p>
      <p className="mt-1 text-lg text-ink">
        <span className="font-medium">{card.name}</span>
        {card.firstDate && <span className="text-sm text-ink-2"> · since {formatSince(card.firstDate)}</span>}
      </p>
      {who}
      {suggested && !both && (card.suggestedBecause?.length ?? 0) > 0 && (
        <p className="mt-1 text-xs text-accent-ink">
          Like {card.suggestedBecause!.join(' and ')}, which you put in {suggested.name}.
          {hotkeys && <span className="hidden text-muted [@media(pointer:fine)]:inline"> Enter accepts.</span>}
        </p>
      )}
      <dl className="mt-2 grid grid-cols-[auto_1fr_auto] gap-x-3 gap-y-0.5 text-sm">
        {hasSent && (
          <>
            <dt className="text-ink-2">Sent</dt>
            <dd className="text-ink-2">
              {card.sentCount} {card.sentCount === 1 ? 'payment' : 'payments'}
            </dd>
            <dd className="text-right text-ink tabular-nums">{money(card.sentMinor)}</dd>
          </>
        )}
        {hasReceived && (
          <>
            <dt className="text-ink-2">Received</dt>
            <dd className="text-ink-2">
              {card.receivedCount} {card.receivedCount === 1 ? 'payment' : 'payments'}
            </dd>
            <dd className="text-right text-ink tabular-nums">{money(card.receivedMinor)}</dd>
          </>
        )}
      </dl>
      {hasSent && (
        <div className="mt-3">
          {both && <p className="mb-1.5 text-xs text-ink-2">Money sent is</p>}
          <CategoryButtons label={`Money sent to ${card.name} is`} choices={choices('OUT', pickSent, sent)} hotkeys={hotkeys && !sent} />
        </div>
      )}
      {hasReceived && (
        <div className="mt-3">
          {both && <p className="mb-1.5 text-xs text-ink-2">Money received is</p>}
          <CategoryButtons
            label={`Money received from ${card.name} is`}
            choices={[...paidBackChoice, ...choices('IN', pickReceived, received)]}
            hotkeys={hotkeys && (!hasSent || !!sent)}
          />
        </div>
      )}
      {both && transfer && (
        <p className="mt-3 text-xs text-ink-2">
          Moving your own money, or the household&apos;s?{' '}
          <button type="button" className="text-bar underline" onClick={() => apply(transfer, transfer)}>
            Both ways are a transfer
          </button>{' '}
          (neither spending nor income).
        </p>
      )}
      {!hotkeys && (
        <div className="mt-3 flex">
          <button type="button" className={quiet} onClick={skip}>
            Skip
          </button>
        </div>
      )}
    </Swipeable>
  )
}
