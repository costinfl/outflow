package dev.costinfl.outflow.txn;

/**
 * The SQL predicates that define every number on the home screen. Insight totals and the transaction list both use
 * these, so a figure always equals the sum of the transactions it drills to (plan: "Insight queries").
 * Aliases: {@code t} = transaction, {@code c} = its category (LEFT JOIN).
 */
public final class Scope {

    /**
     * Spent: every transaction in a SPEND category (refunds there reduce it), plus uncategorized money out.
     * Income and own-account transfers are never spending (DESIGN: Home screen design rules).
     */
    public static final String SPEND = "(c.kind = 'SPEND' OR (t.category_id IS NULL AND t.amount_minor < 0))";

    /** Income: transactions in INCOME categories. Uncategorized money in is not income until identified. */
    public static final String INCOME = "(c.kind = 'INCOME')";

    /** Money in that nothing says what it is yet: not income, but worth saying it is there. */
    public static final String UNIDENTIFIED_IN = "(t.category_id IS NULL AND t.amount_minor > 0)";

    /**
     * A charge of a recurring payment the user confirmed or ended (DESIGN: Detail screens, "recurring payments inside
     * it listed first, separately from variable spending"). Proposed ones are still guesses.
     */
    public static final String RECURRING =
            "(t.subscription_id IS NOT NULL AND t.subscription_id IN (SELECT s.id FROM subscription s WHERE s.state IN ('CONFIRMED', 'ENDED')))";

    /**
     * Money moved between the user's own accounts: both sides found, or the other account recognised by its IBAN.
     * It is neither spending nor income.
     */
    public static final String OWN_TRANSFER = "(t.transfer_state IS NOT NULL)";

    /**
     * The id of the mark a transaction shows, 0 for none (CP8.3): the user's answer for this one (given on the pending
     * row it replaced, if any), else "between my accounts" for an own-account transfer, else the mark of its merchant.
     * Marks only highlight: no figure other than the mark's own line may use this.
     */
    public static final String MARK = "coalesce("
            + "(SELECT coalesce(x.mark_id, 0) FROM transaction_mark x JOIN transaction p ON p.id = x.transaction_id"
            + " WHERE p.id = t.id OR p.superseded_by = t.id ORDER BY p.id = t.id DESC, p.id LIMIT 1),"
            + " CASE WHEN " + OWN_TRANSFER + " THEN (SELECT k.id FROM mark k WHERE k.code = 'OWN_TRANSFER' AND k.household_id = t.household_id)"
            + " ELSE (SELECT mm.mark_id FROM merchant_mark mm WHERE mm.merchant_id = t.merchant_id) END, 0)";

    /** Money out, and money in, by the bank's own sign. */
    public static final String OUT = "(t.amount_minor < 0)";
    public static final String IN = "(t.amount_minor > 0)";

    /**
     * Reviewed (DESIGN: accuracy = share of spend "categorized and reviewed"): the category is the user's own (set by
     * hand, a rule they made, or learned from their edits), a paired own-account transfer, or the charge belongs to a
     * subscription the user confirmed or ended. A category guessed from a keyword is not reviewed.
     */
    public static final String REVIEWED = "(t.category_id IS NOT NULL AND (t.category_source IN ('USER', 'RULE', 'LEARNED', 'SYSTEM')"
            + " OR " + RECURRING + "))";

    /**
     * A {@link Period} by booking date: {@code ?} = its first day, then the day after its last. Superseded pending rows
     * (their posted version is in the ledger) are never part of any period, so nothing counts twice.
     */
    public static final String PERIOD = "(t.booking_date >= ?::date AND t.booking_date < ?::date"
            + " AND t.superseded_by IS NULL)";

    /**
     * The user's own part of a transaction, signed like its amount: the amount, less what other people owe of a shared
     * expense (CP6.21, {@code others_share_minor}) and less the part of money in that pays such a share back (CP6.22,
     * {@code repaid_minor}); both 0 when nothing is split. Every figure sums this, never the raw amount, and the
     * transaction list totals the same, so a split dinner counts as the user's share everywhere and its repayment is
     * neither income nor a refund.
     */
    public static final String MINE = "(t.amount_minor + t.others_share_minor - t.repaid_minor)";

    /** One currency, and the selected accounts or all of them: {@code ?} = currency, then the account ids twice. */
    public static final String SLICE =
            "(t.currency = ? AND (?::bigint[] IS NULL OR t.account_id = ANY (?::bigint[])))";

    private Scope() {}
}
