package dev.costinfl.outflow.recurring;

import dev.costinfl.outflow.recurring.RecurrenceDetector.Anchor;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Prediction and alerts for confirmed subscriptions and recurring income (DESIGN: Recurrence detection, step 5); for
 * income, a "charge" is a payment received:
 * <ul>
 *   <li>new charges near the next due date link automatically, even when the price moved out of the detector's band;</li>
 *   <li>a charge outside expected ± tolerance → PRICE_CHANGE question;</li>
 *   <li>no charge by next expected + tolerance + {@value #GRACE_DAYS} days → MISSED question;</li>
 *   <li>two missed in a row → ENDED by the system (it resumes when charges return).</li>
 * </ul>
 * Missed means the account's statements reach past the deadline without the charge, not that today does (CP8.5).
 */
@Service
public class AlertService {

    /** Days past the cadence tolerance before a charge counts as missed. */
    static final int GRACE_DAYS = 3;

    private final JdbcTemplate jdbc;

    public AlertService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public enum Kind { PRICE_CHANGE, MISSED }

    /** Answers on an alert card: PRICE_CHANGE takes GOT_IT or END, MISSED takes STILL_ACTIVE or CANCELLED. */
    public enum Action { GOT_IT, END, STILL_ACTIVE, CANCELLED }

    record Sub(long id, long accountId, long merchantId, String currency, Cadence cadence, Integer anchorDay,
            Integer anchorMonth, long expected, long tolerance, LocalDate lastSeen, LocalDate next,
            LocalDate confirmedThrough, String state, String direction) {

        /** +1 for income (money in), -1 for payments: {@code sign × amount_minor} is the positive amount. */
        int sign() {
            return direction.equals("IN") ? 1 : -1;
        }

        Anchor anchor() {
            return new Anchor(cadence, anchorMonth == null ? 0 : anchorMonth, anchorDay == null ? 0 : anchorDay);
        }

        /** The last day a charge for {@code due} can arrive before it counts as missed. */
        LocalDate deadline(LocalDate due) {
            return due.plusDays(cadence.toleranceDays + GRACE_DAYS);
        }
    }

    /** Runs the checks for every confirmed (and system-ended) subscription. Returns how many charges it linked. */
    @Transactional
    public int check(LocalDate today) {
        List<Sub> subs = jdbc.query("""
                SELECT id, account_id, merchant_id, currency, cadence, anchor_day, anchor_month, expected_amount_minor,
                       tolerance_minor, last_seen, next_expected_date, confirmed_through, state, direction
                FROM subscription WHERE state = 'CONFIRMED' OR (state = 'ENDED' AND ended_by = 'SYSTEM')""",
                (rs, i) -> new Sub(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getString(4),
                        Cadence.valueOf(rs.getString(5)), rs.getObject(6, Integer.class), rs.getObject(7, Integer.class),
                        rs.getLong(8), rs.getLong(9), rs.getObject(10, LocalDate.class), rs.getObject(11, LocalDate.class),
                        rs.getObject(12, LocalDate.class), rs.getString(13), rs.getString(14)));
        int linked = 0;
        for (Sub s : subs) {
            int n = linkNewCharges(s);
            linked += n;
            LocalDate asOf = coveredTo(s.accountId(), today);
            withdrawUnproven(s, asOf);
            if (n > 0 && s.state().equals("ENDED")) {
                // Charges resumed after the system ended it (two missed): active again.
                jdbc.update("UPDATE subscription SET state = 'CONFIRMED', ended_by = NULL, updated_at = now() WHERE id = ?",
                        s.id());
            } else if (s.state().equals("ENDED")) {
                if (s.next() == null || missedTwice(s.anchor(), s.next(), asOf)) {
                    continue;
                }
                reactivate(s);
            }
            Sub now = reload(s.id());
            checkPrice(now);
            checkMissed(now, asOf);
        }
        return linked;
    }

    /**
     * Unlinked charges from the same account and merchant after the last one seen, each close to a due date
     * (± tolerance + grace), within 50% of the expected amount and on its side of the user's amount cuts, join the
     * subscription in date order.
     */
    int linkNewCharges(Sub s) {
        var anchor = s.anchor();
        List<Map<String, Object>> charges = jdbc.queryForList("""
                SELECT id, booking_date, ? * amount_minor AS amount FROM transaction
                WHERE account_id = ? AND merchant_id = ? AND currency = ? AND ? * amount_minor > 0 AND booking_date > ?
                  AND subscription_id IS NULL AND transfer_state IS NULL AND superseded_by IS NULL
                ORDER BY booking_date, id""", s.sign(), s.accountId(), s.merchantId(), s.currency(), s.sign(), s.lastSeen());
        // The user's splits (CP6.16): a charge on the other side of a cut is another plan, never this one's.
        List<Long> cuts = jdbc.queryForList("""
                SELECT cut_minor FROM subscription_split
                WHERE account_id = ? AND merchant_id = ? AND currency = ? AND direction = ?""",
                Long.class, s.accountId(), s.merchantId(), s.currency(), s.direction());
        long lastPeriod = anchor.nearestPeriod(s.lastSeen());
        LocalDate lastSeen = s.lastSeen();
        int linked = 0;
        for (Map<String, Object> c : charges) {
            LocalDate date = ((java.sql.Date) c.get("booking_date")).toLocalDate();
            long amount = ((Number) c.get("amount")).longValue();
            long period = anchor.nearestPeriod(date);
            boolean onTime = anchor.distance(date, period) <= s.cadence().toleranceDays + GRACE_DAYS;
            boolean samePlan = cuts.stream().allMatch(cut -> (amount < cut) == (s.expected() < cut));
            if (period > lastPeriod && onTime && samePlan && 2 * Math.abs(amount - s.expected()) <= s.expected()) {
                jdbc.update("UPDATE transaction SET subscription_id = ? WHERE id = ?", s.id(), c.get("id"));
                lastPeriod = period;
                lastSeen = date;
                linked++;
            }
        }
        if (linked > 0) {
            jdbc.update("UPDATE subscription SET last_seen = ?, next_expected_date = ?, updated_at = now() WHERE id = ?",
                    lastSeen, anchor.dateIn(lastPeriod + 1), s.id());
            // A charge that arrived late answers the missed question by itself.
            jdbc.update("""
                    UPDATE subscription_alert SET resolution = 'CHARGED', resolved_at = now()
                    WHERE subscription_id = ? AND kind = 'MISSED' AND resolution IS NULL AND due_date <= ?""",
                    s.id(), lastSeen.plusDays(s.cadence().toleranceDays + GRACE_DAYS));
        }
        return linked;
    }

    /** The latest charge since confirmation outside expected ± tolerance: one open question at a time. */
    void checkPrice(Sub s) {
        var latest = jdbc.queryForList("""
                SELECT id, ? * amount_minor AS amount FROM transaction
                WHERE subscription_id = ? AND booking_date > coalesce(?, '-infinity'::date)
                ORDER BY booking_date DESC, id DESC LIMIT 1""", s.sign(), s.id(), s.confirmedThrough());
        if (latest.isEmpty()) {
            return;
        }
        long amount = ((Number) latest.getFirst().get("amount")).longValue();
        boolean open = jdbc.queryForObject("""
                SELECT count(*) FROM subscription_alert WHERE subscription_id = ? AND kind = 'PRICE_CHANGE' AND resolution IS NULL""",
                Long.class, s.id()) > 0;
        if (Math.abs(amount - s.expected()) > s.tolerance() && !open) {
            jdbc.update("""
                    INSERT INTO subscription_alert (subscription_id, kind, transaction_id, previous_amount_minor, amount_minor)
                    VALUES (?, 'PRICE_CHANGE', ?, ?, ?)
                    ON CONFLICT ON CONSTRAINT subscription_alert_charge_uq DO NOTHING""",
                    s.id(), latest.getFirst().get("id"), s.expected(), amount);
        }
    }

    /**
     * The day up to which a missing charge means something: the account's last transaction, never later than today. A
     * due date past it is only a statement not uploaded yet (CP8.5).
     */
    private LocalDate coveredTo(long accountId, LocalDate today) {
        LocalDate last = jdbc.queryForObject("SELECT max(booking_date) FROM transaction WHERE account_id = ? AND superseded_by IS NULL",
                LocalDate.class, accountId);
        return last == null || last.isAfter(today) ? today : last;
    }

    /** Two due dates in a row passed without a charge: the payment stopped. */
    static boolean missedTwice(Anchor anchor, LocalDate next, LocalDate asOf) {
        return asOf.isAfter(anchor.nextDue(next).plusDays(anchor.cadence().toleranceDays + GRACE_DAYS));
    }

    /** Questions about dates the statements do not cover were asked too early. The user's own answers are kept. */
    private void withdrawUnproven(Sub s, LocalDate asOf) {
        jdbc.update("""
                DELETE FROM subscription_alert WHERE subscription_id = ? AND kind = 'MISSED'
                  AND (resolution IS NULL OR resolution = 'SYSTEM_ENDED') AND due_date >= ?""",
                s.id(), asOf.minusDays(s.cadence().toleranceDays + GRACE_DAYS));
    }

    /** Ended by the system on dates the statements do not cover: active again, with the questions that closed with it. */
    private void reactivate(Sub s) {
        jdbc.update("UPDATE subscription SET state = 'CONFIRMED', ended_by = NULL, updated_at = now() WHERE id = ?", s.id());
        jdbc.update("""
                UPDATE subscription_alert a SET resolution = NULL, resolved_at = NULL
                WHERE a.subscription_id = ? AND a.resolution = 'SYSTEM_ENDED' AND (a.due_date >= ? OR a.transaction_id IN (
                    SELECT t.id FROM transaction t WHERE t.subscription_id = a.subscription_id AND t.booking_date = ?))""",
                s.id(), s.next(), s.lastSeen());
    }

    /**
     * Nothing by the deadline → MISSED; the next due date missed too → ended by the system.
     *
     * @param asOf how far the statements are known, see {@link #coveredTo}
     */
    void checkMissed(Sub s, LocalDate asOf) {
        if (s.next() == null || !asOf.isAfter(s.deadline(s.next()))) {
            return;
        }
        jdbc.update("""
                INSERT INTO subscription_alert (subscription_id, kind, due_date, amount_minor)
                VALUES (?, 'MISSED', ?, ?)
                ON CONFLICT ON CONSTRAINT subscription_alert_due_uq DO NOTHING""", s.id(), s.next(), s.expected());
        if (missedTwice(s.anchor(), s.next(), asOf)) {
            jdbc.update("""
                    UPDATE subscription SET state = 'ENDED', ended_by = 'SYSTEM', updated_at = now() WHERE id = ?""", s.id());
            jdbc.update("""
                    UPDATE subscription_alert SET resolution = 'SYSTEM_ENDED', resolved_at = now()
                    WHERE subscription_id = ? AND resolution IS NULL""", s.id());
        }
    }

    /** Thrown for an answer that does not fit the alert, or one already answered. */
    public static class AnswerException extends IllegalStateException {
        final boolean conflict;

        AnswerException(String message, boolean conflict) {
            super(message);
            this.conflict = conflict;
        }

        public boolean conflict() {
            return conflict;
        }
    }

    /**
     * The user's answer. GOT_IT: the new amount is the expected one from now on. STILL_ACTIVE: skip the missed period.
     * END / CANCELLED: the user ends the subscription.
     */
    @Transactional
    public void answer(long alertId, Action action) {
        Map<String, Object> a = jdbc.queryForList("""
                SELECT a.subscription_id, a.kind, a.amount_minor, a.due_date, a.resolution, t.booking_date, s.state
                FROM subscription_alert a JOIN subscription s ON s.id = a.subscription_id
                LEFT JOIN transaction t ON t.id = a.transaction_id WHERE a.id = ?""", alertId)
                .stream().findFirst().orElseThrow(() -> new NoSuchElementException("No alert " + alertId));
        if (a.get("resolution") != null || !"CONFIRMED".equals(a.get("state"))) {
            throw new AnswerException("Alert " + alertId + " is closed", true);
        }
        Kind kind = Kind.valueOf((String) a.get("kind"));
        long sub = ((Number) a.get("subscription_id")).longValue();
        boolean fits = kind == Kind.PRICE_CHANGE ? action == Action.GOT_IT || action == Action.END
                : action == Action.STILL_ACTIVE || action == Action.CANCELLED;
        if (!fits) {
            throw new AnswerException(action + " does not answer a " + kind + " alert", false);
        }
        String resolution = switch (action) {
            case GOT_IT -> {
                jdbc.update("""
                        UPDATE subscription SET expected_amount_minor = ?, confirmed_through = ?, updated_at = now()
                        WHERE id = ?""", a.get("amount_minor"), a.get("booking_date"), sub);
                yield "ACKNOWLEDGED";
            }
            case STILL_ACTIVE -> {
                Sub s = reload(sub);
                LocalDate due = ((java.sql.Date) a.get("due_date")).toLocalDate();
                if (s.next() != null && !s.next().isAfter(due)) {
                    jdbc.update("UPDATE subscription SET next_expected_date = ?, updated_at = now() WHERE id = ?",
                            s.anchor().nextDue(due), sub);
                }
                yield "STILL_ACTIVE";
            }
            case END, CANCELLED -> {
                jdbc.update("""
                        UPDATE subscription SET state = 'ENDED', ended_by = 'USER', next_expected_date = NULL,
                            decided_at = now(), updated_at = now()
                        WHERE id = ?""", sub);
                jdbc.update("""
                        UPDATE subscription_alert SET resolution = 'ENDED', resolved_at = now()
                        WHERE subscription_id = ? AND resolution IS NULL AND id <> ?""", sub, alertId);
                yield action == Action.END ? "ENDED" : "CANCELLED";
            }
        };
        jdbc.update("UPDATE subscription_alert SET resolution = ?, resolved_at = now() WHERE id = ?", resolution, alertId);
    }

    /** Open alerts per subscription, for the Recurring screen's status chips. */
    public Map<Long, Kind> openBySubscription() {
        var open = new java.util.HashMap<Long, Kind>();
        jdbc.query("SELECT subscription_id, kind FROM subscription_alert WHERE resolution IS NULL ORDER BY id", rs -> {
            open.put(rs.getLong(1), Kind.valueOf(rs.getString(2)));
        });
        return open;
    }

    private Sub reload(long id) {
        return jdbc.queryForObject("""
                SELECT id, account_id, merchant_id, currency, cadence, anchor_day, anchor_month, expected_amount_minor,
                       tolerance_minor, last_seen, next_expected_date, confirmed_through, state, direction
                FROM subscription WHERE id = ?""",
                (rs, i) -> new Sub(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getString(4),
                        Cadence.valueOf(rs.getString(5)), rs.getObject(6, Integer.class), rs.getObject(7, Integer.class),
                        rs.getLong(8), rs.getLong(9), rs.getObject(10, LocalDate.class), rs.getObject(11, LocalDate.class),
                        rs.getObject(12, LocalDate.class), rs.getString(13), rs.getString(14)), id);
    }
}
