import type { TransactionView } from '../api/types'

const svg = 'inline-block size-3.5 shrink-0'
const stroke = { viewBox: '0 0 24 24', fill: 'none', stroke: 'currentColor', strokeWidth: 2.2, strokeLinecap: 'round', strokeLinejoin: 'round' } as const

/** A charge of a recurring payment the user confirmed or ended; a proposed one is still a guess (Scope.RECURRING). */
export const isRecurring = (t: TransactionView) => t.subscriptionState === 'CONFIRMED' || t.subscriptionState === 'ENDED'

/** Between the user's own accounts: both sides found, or the other account recognised by its IBAN. */
export const isOwnTransfer = (t: TransactionView) => t.transferState != null

export function RecurringIcon({ label = 'Recurring' }: { label?: string }) {
  return (
    <svg {...stroke} role="img" aria-label={label} className={svg}>
      <path d="M5 9a7 7 0 0 1 12.5-3.5L19 7M19 3.5V7h-3.5M19 15a7 7 0 0 1-12.5 3.5L5 17M5 20.5V17h3.5" />
    </svg>
  )
}

export function TransferIcon({ label = 'Between my accounts' }: { label?: string }) {
  return (
    <svg {...stroke} role="img" aria-label={label} className={`${svg} text-transfer`}>
      <path d="M4 8.5h15M15.5 5 19 8.5 15.5 12M20 15.5H5M8.5 12 5 15.5 8.5 19" />
    </svg>
  )
}

/** What a transaction is, at a glance: recurring, and/or between the user's own accounts. */
export function TransactionIcons({ t }: { t: TransactionView }) {
  return (
    <>
      {isRecurring(t) && <RecurringIcon />}
      {isOwnTransfer(t) && <TransferIcon />}
    </>
  )
}
