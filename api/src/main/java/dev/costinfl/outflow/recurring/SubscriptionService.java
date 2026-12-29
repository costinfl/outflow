package dev.costinfl.outflow.recurring;

import dev.costinfl.outflow.category.CategoryRule.Direction;
import dev.costinfl.outflow.recurring.Candidate.AmountKind;
import dev.costinfl.outflow.recurring.Subscription.Edits;
import dev.costinfl.outflow.recurring.Subscription.EndedBy;
import dev.costinfl.outflow.recurring.Subscription.State;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Keeps {@code subscription} in step with the detector and applies the user's decisions
 * (DESIGN: Subscription candidate lifecycle). The system never promotes a candidate on its own, never changes what the
 * user confirmed, and never re-proposes something rejected.
 */
@Service
public class SubscriptionService {

    static final long HOUSEHOLD = 1;

    private final JdbcTemplate jdbc;
    private final RecurrenceService recurrence;
    private final Clock clock;
    private final AlertService alerts;

    public SubscriptionService(JdbcTemplate jdbc, RecurrenceService recurrence, Clock clock, AlertService alerts) {
        this.jdbc = jdbc;
        this.recurrence = recurrence;
        this.clock = clock;
        this.alerts = alerts;
    }

    /** {@link #refresh(LocalDate)} as of today: after an upload, a category change or a merchant alias. */
    @Transactional
    public RefreshResult refreshNow() {
        return refresh(LocalDate.now(clock));
    }

    /**
     * SQL over {@code subscription s}: its latest charge moved money between the user's own accounts (CP9.3). The user's
     * confirmation stays, but it is no commitment, nothing to miss and nothing to be reminded of; the Recurring screen
     * shows it as a standing transfer. Should the account turn out not to be theirs, it is a payment again.
     */
    static final String OWN_TRANSFER = " coalesce((SELECT l.transfer_state IS NOT NULL FROM transaction l"
            + " WHERE l.subscription_id = s.id AND l.superseded_by IS NULL ORDER BY l.booking_date DESC, l.id DESC LIMIT 1), false) ";

    /** The subscriptions {@link #OWN_TRANSFER} is true for. */
    java.util.Set<Long> ownTransfers() {
        return new HashSet<>(jdbc.queryForList("SELECT s.id FROM subscription s WHERE " + OWN_TRANSFER, Long.class));
    }

    public record RefreshResult(int proposed, int updated, int dropped, int linked) {}

    /**
     * Runs the detector and reconciles its candidates with the stored rows (pipeline, after categories):
     * <ul>
     *   <li>no stored stream → a new PROPOSED row, unless a rejection covers it;</li>
     *   <li>PROPOSED → detected fields refreshed;</li>
     *   <li>CONFIRMED → new charges linked, last seen and next expected moved on; the user's fields stay;</li>
     *   <li>ENDED by the system → CONFIRMED again when a newer charge arrives; ended by the user → left alone;</li>
     *   <li>PROPOSED rows the detector no longer finds are dropped.</li>
     * </ul>
     */
    @Transactional
    public RefreshResult refresh(LocalDate today) {
        // A pending charge replaced by its posted version is no longer one of a subscription's charges.
        jdbc.update("UPDATE transaction SET subscription_id = NULL WHERE superseded_by IS NOT NULL AND subscription_id IS NOT NULL");
        // Its charges are under another name now (an alias, an account told apart): the subscription goes with them.
        jdbc.update("""
                UPDATE subscription s SET merchant_id = x.merchant_id, updated_at = now()
                FROM (SELECT subscription_id, min(merchant_id) AS merchant_id FROM transaction
                      WHERE subscription_id IS NOT NULL GROUP BY subscription_id HAVING min(merchant_id) = max(merchant_id)) x
                WHERE x.subscription_id = s.id AND s.merchant_id <> x.merchant_id""");
        // Confirmed subscriptions claim their new charges first, so a price change is not proposed as a new stream.
        int claimed = alerts.check(today);
        List<Subscription> live = new ArrayList<>(jdbc.query(
                SELECT + " WHERE state <> 'REJECTED' ORDER BY id", this::row));
        var seen = new HashSet<Long>();
        int proposed = 0, updated = 0, linked = 0;
        for (Candidate c : recurrence.detect(today)) {
            // A salary paid in two parts is two streams of one merchant: each goes to the row due nearest its day.
            Optional<Subscription> match = live.stream()
                    .filter(s -> !seen.contains(s.id()) && sameStream(s, c))
                    .min(java.util.Comparator.comparingInt(s -> anchorDistance(s, c)));
            if (match.isEmpty()) {
                if (rejected(c) || allLinkedElsewhere(c)) {
                    continue;
                }
                long id = insert(c);
                seen.add(id);
                linked += link(id, c.transactionIds());
                proposed++;
                continue;
            }
            Subscription s = match.get();
            seen.add(s.id());
            switch (s.state()) {
                case PROPOSED -> {
                    updateDetected(s.id(), c);
                    jdbc.update("UPDATE transaction SET subscription_id = NULL WHERE subscription_id = ? AND NOT id = ANY (?)",
                            s.id(), ids(c.transactionIds()));
                    linked += link(s.id(), c.transactionIds());
                    updated++;
                }
                case CONFIRMED -> {
                    linked += link(s.id(), c.transactionIds());
                    moveOn(s, c);
                    updated++;
                }
                case ENDED -> {
                    if (s.endedBy() == EndedBy.SYSTEM && c.lastDate().isAfter(s.lastSeen())) {
                        jdbc.update("UPDATE subscription SET state = 'CONFIRMED', ended_by = NULL, updated_at = now() WHERE id = ?",
                                s.id());
                        linked += link(s.id(), c.transactionIds());
                        moveOn(s, c);
                        updated++;
                    }
                }
                case REJECTED -> throw new IllegalStateException("rejected rows are not matched");
            }
        }
        int dropped = 0;
        for (Subscription s : live) {
            if (s.state() == State.PROPOSED && !seen.contains(s.id())) {
                jdbc.update("UPDATE transaction SET subscription_id = NULL WHERE subscription_id = ?", s.id());
                jdbc.update("DELETE FROM subscription WHERE id = ?", s.id());
                dropped++;
            }
        }
        linked += claimed + alerts.check(today);
        return new RefreshResult(proposed, updated, dropped, linked);
    }

    /**
     * PROPOSED or ENDED → CONFIRMED, with the user's edits. A changed cadence gets its anchor from the latest charge
     * (e.g. monthly on the 15th → weekly on that charge's weekday). Price checks start after the charges seen now.
     */
    @Transactional
    public Subscription confirm(long id, Edits edits) {
        Subscription s = require(id, State.PROPOSED, State.ENDED);
        Cadence cadence = edits.cadence() != null ? edits.cadence() : s.cadence();
        Integer anchorDay = s.anchorDay(), anchorMonth = s.anchorMonth();
        LocalDate next = s.nextExpectedDate();
        if (cadence != s.cadence()) {
            LocalDate last = s.lastSeen();
            var anchor = RecurrenceDetector.Anchor.of(cadence, List.of(last));
            anchorDay = cadence == Cadence.DAILY ? null : anchor.day();
            anchorMonth = anchor.hasMonth() ? anchor.month() : null;
            next = anchor.nextDue(last);
        } else if (next == null) {
            next = RecurrenceDetector.Anchor.of(s).nextDue(s.lastSeen());
        }
        jdbc.update("""
                UPDATE subscription SET state = 'CONFIRMED', ended_by = NULL, name = ?, cadence = ?, anchor_day = ?,
                    anchor_month = ?, next_expected_date = ?, expected_amount_minor = ?, confirmed_through = last_seen,
                    decided_at = now(), updated_at = now()
                WHERE id = ?""",
                edits.name() != null && !edits.name().isBlank() ? edits.name().strip() : s.name(),
                cadence.name(), anchorDay, anchorMonth, next,
                edits.expectedAmountMinor() != null ? edits.expectedAmountMinor() : s.expectedAmountMinor(),
                id);
        return find(id).orElseThrow();
    }

    /** Thrown when a transaction cannot become a recurring payment of its own (already one's charge, or a transfer). */
    public static class ManualException extends IllegalStateException {
        ManualException(String message) {
            super(message);
        }
    }

    /**
     * Manual add (DESIGN: Subscription candidate lifecycle): the user marks one transaction as a recurring payment with
     * a cadence, e.g. a yearly renewal seen once so far. It is CONFIRMED at once: its amount is the charge's, its due
     * day the charge's date, and later charges link like any confirmed one's (near the due date, within 50%). Money in
     * becomes recurring income.
     */
    @Transactional
    public Subscription addManual(long transactionId, Cadence cadence, String name) {
        var t = jdbc.queryForList("""
                SELECT t.account_id, t.merchant_id, m.display_name, t.currency, t.booking_date, t.amount_minor,
                       t.subscription_id, t.transfer_state, t.superseded_by
                FROM transaction t LEFT JOIN merchant m ON m.id = t.merchant_id WHERE t.id = ?""", transactionId)
                .stream().findFirst().orElseThrow(() -> new NoSuchElementException("No transaction " + transactionId));
        if (t.get("subscription_id") != null) {
            throw new ManualException("Transaction " + transactionId + " is already a charge of recurring payment "
                    + t.get("subscription_id"));
        }
        if (t.get("transfer_state") != null) {
            throw new ManualException("Transaction " + transactionId + " is a transfer between your own accounts");
        }
        long amount = ((Number) t.get("amount_minor")).longValue();
        if (t.get("superseded_by") != null || t.get("merchant_id") == null || amount == 0) {
            throw new ManualException("Transaction " + transactionId + " cannot be a recurring payment");
        }
        LocalDate date = ((java.sql.Date) t.get("booking_date")).toLocalDate();
        var anchor = RecurrenceDetector.Anchor.of(cadence, List.of(date));
        long expected = Math.abs(amount);
        long id = jdbc.queryForObject("""
                INSERT INTO subscription (household_id, account_id, merchant_id, name, currency, cadence, anchor_day,
                    anchor_month, amount_kind, expected_amount_minor, tolerance_minor, band_min_minor, band_max_minor,
                    confidence, first_seen, last_seen, next_expected_date, state, direction, confirmed_through, decided_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'FIXED', ?, 0, ?, ?, 1.000, ?, ?, ?, 'CONFIRMED', ?, ?, now())
                RETURNING id""", Long.class,
                HOUSEHOLD, t.get("account_id"), t.get("merchant_id"),
                name != null && !name.isBlank() ? name.strip() : t.get("display_name"), t.get("currency"), cadence.name(),
                cadence == Cadence.DAILY ? null : anchor.day(), anchor.hasMonth() ? anchor.month() : null, expected,
                expected, expected, date, date, anchor.nextDue(date), amount > 0 ? "IN" : "OUT", date);
        jdbc.update("UPDATE transaction SET subscription_id = ? WHERE id = ?", id, transactionId);
        return find(id).orElseThrow();
    }

    /** Thrown when two recurring payments cannot be one (same one, same merchant, another account or currency). */
    public static class MergeException extends IllegalArgumentException {
        MergeException(String message) {
            super(message);
        }
    }

    /**
     * Merge (DESIGN: Subscription candidate lifecycle, "same service, two merchant keys"): the proposal {@code id} is
     * the recurring payment {@code into}, under another merchant name. Its merchant becomes {@code into}'s everywhere (a
     * user alias, as on the merchant debug view) and the proposal goes; the caller recomputes merchants, categories and
     * subscriptions, after which its charges join {@code into}. What the user set on {@code into} stays.
     */
    @Transactional
    public void mergeInto(long id, long into) {
        if (id == into) {
            throw new MergeException("A recurring payment cannot be merged into itself");
        }
        Subscription s = require(id, State.PROPOSED);
        Subscription target = find(into).orElseThrow(() -> new NoSuchElementException("No subscription " + into));
        if (target.state() == State.REJECTED) {
            throw new TransitionException("Subscription " + into + " is REJECTED");
        }
        if (s.accountId() != target.accountId() || !s.currency().equals(target.currency())
                || s.direction() != target.direction()) {
            throw new MergeException("Only recurring payments of one account, currency and direction can be merged");
        }
        if (s.merchantId() == target.merchantId()) {
            throw new MergeException("Both are from the same merchant");
        }
        String from = jdbc.queryForObject("SELECT key FROM merchant WHERE id = ?", String.class, s.merchantId());
        String to = jdbc.queryForObject("SELECT key FROM merchant WHERE id = ?", String.class, target.merchantId());
        jdbc.update("DELETE FROM merchant_alias WHERE match_type = 'EXACT' AND pattern = ?", from);
        jdbc.update("INSERT INTO merchant_alias (match_type, pattern, merchant_key, source) VALUES ('EXACT', ?, ?, 'USER')",
                from, to);
        jdbc.update("UPDATE transaction SET subscription_id = NULL WHERE subscription_id = ?", id);
        jdbc.update("DELETE FROM subscription WHERE id = ?", id);
    }

    /** Thrown when an amount does not split a proposal's charges (all on one side). */
    public static class SplitException extends IllegalArgumentException {
        SplitException(String message) {
            super(message);
        }
    }

    /**
     * Split (DESIGN: Subscription candidate lifecycle, "two plans from one merchant"): the proposal's charges below
     * {@code atMinor} and those at or above it are two streams. The cut is kept for the merchant on that account; the
     * proposal goes, and the caller's refresh proposes each side that recurs on its own.
     */
    @Transactional
    public void split(long id, long atMinor) {
        Subscription s = require(id, State.PROPOSED);
        var amounts = jdbc.queryForMap("""
                SELECT count(*) FILTER (WHERE abs(amount_minor) < ?) AS below,
                       count(*) FILTER (WHERE abs(amount_minor) >= ?) AS above
                FROM transaction WHERE subscription_id = ?""", atMinor, atMinor, id);
        if (((Number) amounts.get("below")).longValue() == 0 || ((Number) amounts.get("above")).longValue() == 0) {
            throw new SplitException("Split at an amount between the lowest and the highest charge");
        }
        jdbc.update("""
                INSERT INTO subscription_split (household_id, account_id, merchant_id, currency, direction, cut_minor)
                VALUES (?, ?, ?, ?, ?, ?)
                ON CONFLICT ON CONSTRAINT subscription_split_uq DO NOTHING""",
                HOUSEHOLD, s.accountId(), s.merchantId(), s.currency(), s.direction().name(), atMinor);
        jdbc.update("UPDATE transaction SET subscription_id = NULL WHERE subscription_id = ?", id);
        jdbc.update("DELETE FROM subscription WHERE id = ?", id);
    }

    /** PROPOSED → REJECTED: its charges are unlinked and the (merchant, cadence, amount) is never proposed again. */
    @Transactional
    public Subscription reject(long id) {
        Subscription s = require(id, State.PROPOSED);
        jdbc.update("""
                INSERT INTO subscription_rejection (household_id, merchant_id, currency, cadence, amount_minor, subscription_id,
                    direction)
                VALUES (?, ?, ?, ?, ?, ?, ?)""",
                HOUSEHOLD, s.merchantId(), s.currency(), s.cadence().name(), s.expectedAmountMinor(), id,
                s.direction().name());
        jdbc.update("UPDATE transaction SET subscription_id = NULL WHERE subscription_id = ?", id);
        jdbc.update("UPDATE subscription SET state = 'REJECTED', decided_at = now(), updated_at = now() WHERE id = ?", id);
        return find(id).orElseThrow();
    }

    /** CONFIRMED → ENDED by the user: it stays ended whatever is imported later. Its past charges stay linked. */
    @Transactional
    public Subscription end(long id) {
        require(id, State.CONFIRMED);
        jdbc.update("""
                UPDATE subscription SET state = 'ENDED', ended_by = 'USER', next_expected_date = NULL,
                    decided_at = now(), updated_at = now()
                WHERE id = ?""", id);
        jdbc.update("""
                UPDATE subscription_alert SET resolution = 'ENDED', resolved_at = now()
                WHERE subscription_id = ? AND resolution IS NULL""", id);
        return find(id).orElseThrow();
    }

    /** Rename a confirmed or ended subscription (the name is the user's; refresh never changes it). */
    @Transactional
    public Subscription rename(long id, String name) {
        require(id, State.CONFIRMED, State.ENDED);
        jdbc.update("UPDATE subscription SET name = ?, updated_at = now() WHERE id = ?", name.strip(), id);
        return find(id).orElseThrow();
    }

    public Optional<Subscription> find(long id) {
        return jdbc.query(SELECT + " WHERE id = ?", this::row, id).stream().findFirst();
    }

    public List<Subscription> list() {
        return jdbc.query(SELECT + " ORDER BY id", this::row);
    }

    /** Thrown when a transition is not allowed from the row's current state. */
    public static class TransitionException extends IllegalStateException {
        TransitionException(String message) {
            super(message);
        }
    }

    private Subscription require(long id, State... allowed) {
        Subscription s = find(id).orElseThrow(() -> new NoSuchElementException("No subscription " + id));
        for (State state : allowed) {
            if (s.state() == state) {
                return s;
            }
        }
        throw new TransitionException("Subscription " + id + " is " + s.state());
    }

    /**
     * Same account, merchant, currency and direction, and amount bands that overlap once each is allowed 25% upwards
     * (the band split threshold). Cadence is not compared: the user may have corrected it when confirming.
     */
    static boolean sameStream(Subscription s, Candidate c) {
        return s.accountId() == c.accountId() && s.merchantId() == c.merchantId() && s.currency().equals(c.currency())
                && s.direction() == c.direction()
                && c.bandMinMinor() * 4 <= s.bandMaxMinor() * 5 && s.bandMinMinor() * 4 <= c.bandMaxMinor() * 5;
    }

    /** Days between the stored and the detected due day of month, around the month; 0 when either has none. */
    static int anchorDistance(Subscription s, Candidate c) {
        if (s.anchorDay() == null || c.anchorDay() == null || s.cadence() != c.cadence()) {
            return 0;
        }
        int d = Math.abs(s.anchorDay() - c.anchorDay());
        return Math.min(d, 31 - d);
    }

    /** Every charge of the candidate already belongs to a subscription (e.g. a confirmed one after a price change). */
    private boolean allLinkedElsewhere(Candidate c) {
        return jdbc.queryForObject("SELECT count(*) FROM transaction WHERE id = ANY (?) AND subscription_id IS NULL",
                Long.class, (Object) ids(c.transactionIds())) == 0;
    }

    /** A rejection covers the candidate unless its cadence differs or its amount moved more than 50%. */
    private boolean rejected(Candidate c) {
        List<Long> amounts = jdbc.queryForList("""
                SELECT amount_minor FROM subscription_rejection
                WHERE household_id = ? AND merchant_id = ? AND currency = ? AND cadence = ? AND direction = ?""",
                Long.class, HOUSEHOLD, c.merchantId(), c.currency(), c.cadence().name(), c.direction().name());
        return amounts.stream().anyMatch(a -> 2 * Math.abs(c.expectedAmountMinor() - a) <= a);
    }

    private long insert(Candidate c) {
        return jdbc.queryForObject("""
                INSERT INTO subscription (household_id, account_id, merchant_id, name, currency, cadence, anchor_day,
                    anchor_month, amount_kind, expected_amount_minor, tolerance_minor, band_min_minor, band_max_minor,
                    confidence, first_seen, last_seen, next_expected_date, state, direction)
                SELECT ?, ?, m.id, m.display_name, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'PROPOSED', ?
                FROM merchant m WHERE m.id = ?
                RETURNING id""", Long.class,
                HOUSEHOLD, c.accountId(), c.currency(), c.cadence().name(), c.anchorDay(), c.anchorMonth(),
                c.amountKind().name(), c.expectedAmountMinor(), c.toleranceMinor(), c.bandMinMinor(), c.bandMaxMinor(),
                confidence(c), c.firstDate(), c.lastDate(), c.nextExpectedDate(), c.direction().name(), c.merchantId());
    }

    private void updateDetected(long id, Candidate c) {
        jdbc.update("""
                UPDATE subscription SET cadence = ?, anchor_day = ?, anchor_month = ?, amount_kind = ?,
                    expected_amount_minor = ?, tolerance_minor = ?, band_min_minor = ?, band_max_minor = ?, confidence = ?,
                    first_seen = ?, last_seen = ?, next_expected_date = ?, updated_at = now()
                WHERE id = ?""",
                c.cadence().name(), c.anchorDay(), c.anchorMonth(), c.amountKind().name(), c.expectedAmountMinor(),
                c.toleranceMinor(), c.bandMinMinor(), c.bandMaxMinor(), confidence(c), c.firstDate(), c.lastDate(),
                c.nextExpectedDate(), id);
    }

    /** A confirmed stream's newest charge: only the dates move; name, cadence and amount are the user's. */
    private void moveOn(Subscription s, Candidate c) {
        if (c.lastDate().isAfter(s.lastSeen())) {
            jdbc.update("UPDATE subscription SET last_seen = ?, next_expected_date = ?, updated_at = now() WHERE id = ?",
                    c.lastDate(), c.nextExpectedDate(), s.id());
        }
    }

    /** Links charges not linked to any subscription yet. Returns how many were newly linked. */
    private int link(long subscriptionId, List<Long> transactionIds) {
        return jdbc.update("UPDATE transaction SET subscription_id = ? WHERE id = ANY (?) AND subscription_id IS NULL",
                subscriptionId, ids(transactionIds));
    }

    private Long[] ids(List<Long> ids) {
        return ids.toArray(Long[]::new);
    }

    private static BigDecimal confidence(Candidate c) {
        return BigDecimal.valueOf(c.confidence()).setScale(3, RoundingMode.HALF_UP);
    }

    private static final String SELECT = """
            SELECT id, account_id, merchant_id, name, currency, cadence, anchor_day, anchor_month, amount_kind,
                   expected_amount_minor, tolerance_minor, band_min_minor, band_max_minor, confidence, first_seen,
                   last_seen, next_expected_date, state, ended_by, direction, remind_days_before
            FROM subscription""";

    private Subscription row(ResultSet rs, int i) throws SQLException {
        String endedBy = rs.getString("ended_by");
        return new Subscription(rs.getLong("id"), rs.getLong("account_id"), rs.getLong("merchant_id"),
                rs.getString("name"), rs.getString("currency"), Cadence.valueOf(rs.getString("cadence")),
                rs.getObject("anchor_day", Integer.class), rs.getObject("anchor_month", Integer.class),
                AmountKind.valueOf(rs.getString("amount_kind")), rs.getLong("expected_amount_minor"),
                rs.getLong("tolerance_minor"), rs.getLong("band_min_minor"), rs.getLong("band_max_minor"),
                rs.getBigDecimal("confidence"), rs.getObject("first_seen", LocalDate.class),
                rs.getObject("last_seen", LocalDate.class), rs.getObject("next_expected_date", LocalDate.class),
                State.valueOf(rs.getString("state")), endedBy == null ? null : EndedBy.valueOf(endedBy),
                Direction.valueOf(rs.getString("direction")), rs.getObject("remind_days_before", Integer.class));
    }
}
