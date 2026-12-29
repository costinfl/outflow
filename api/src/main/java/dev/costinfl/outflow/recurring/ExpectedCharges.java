package dev.costinfl.outflow.recurring;

import dev.costinfl.outflow.recurring.Candidate.AmountKind;
import dev.costinfl.outflow.recurring.RecurrenceDetector.Anchor;
import dev.costinfl.outflow.txn.Slice;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Confirmed recurring payments and income after the last statement (CP8.4): what is still to come, never part of any
 * figure. Each account is judged by how far its own statements reach, not by today: a due date they do not cover says
 * nothing about whether the charge came. (AlertService ends payments by the same rule; one it ended by today's date
 * before CP8.5 is still expected, and active again at the next upload or edit.)
 */
@Service
public class ExpectedCharges {

    /** How far past an account's last transaction charges are expected. */
    static final int MONTHS_AHEAD = 3;

    public record ExpectedCharge(
            @Schema(description = "The confirmed payment; absent for a transfer") Long subscriptionId,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String name,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "The day it is due") LocalDate date,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Signed minor units; negative = money out")
            long amountMinor,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "VARIABLE: about this much") AmountKind amountKind,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED,
                    description = "A regular move between the user's own accounts: neither spending nor income") boolean transfer) {}

    private final JdbcTemplate jdbc;

    private final RecurrenceService recurrence;
    private final Clock clock;

    public ExpectedCharges(JdbcTemplate jdbc, RecurrenceService recurrence, Clock clock) {
        this.jdbc = jdbc;
        this.recurrence = recurrence;
        this.clock = clock;
    }

    /** By day, the largest first. */
    public List<ExpectedCharge> list(Slice slice) {
        record Row(long id, String name, Anchor anchor, LocalDate next, long amountMinor, AmountKind kind, LocalDate reach) {}
        List<Row> rows = jdbc.query("""
                SELECT s.id, s.name, s.cadence, s.anchor_day, s.anchor_month, s.next_expected_date,
                       CASE WHEN s.direction = 'IN' THEN s.expected_amount_minor ELSE -s.expected_amount_minor END AS amount,
                       s.amount_kind, r.reach
                FROM subscription s
                JOIN (SELECT account_id, max(booking_date) AS reach FROM transaction WHERE superseded_by IS NULL
                      GROUP BY account_id) r ON r.account_id = s.account_id
                WHERE NOT """ + SubscriptionService.OWN_TRANSFER + """
                  AND (s.state = 'CONFIRMED' OR (s.state = 'ENDED' AND s.ended_by = 'SYSTEM'))
                  AND s.next_expected_date IS NOT NULL
                  AND s.currency = ? AND (?::bigint[] IS NULL OR s.account_id = ANY (?::bigint[]))""",
                (rs, i) -> new Row(rs.getLong("id"), rs.getString("name"),
                        new Anchor(Cadence.valueOf(rs.getString("cadence")), rs.getInt("anchor_month"), rs.getInt("anchor_day")),
                        rs.getObject("next_expected_date", LocalDate.class), rs.getLong("amount"),
                        AmountKind.valueOf(rs.getString("amount_kind")), rs.getObject("reach", LocalDate.class)),
                slice.args());
        var expected = new ArrayList<ExpectedCharge>();
        for (Row r : rows) {
            if (AlertService.missedTwice(r.anchor(), r.next(), r.reach())) {
                continue;
            }
            LocalDate horizon = r.reach().plusMonths(MONTHS_AHEAD);
            long period = r.anchor().nearestPeriod(r.next());
            for (LocalDate due = r.anchor().dateIn(period); !due.isAfter(horizon); due = r.anchor().dateIn(++period)) {
                if (due.isAfter(r.reach())) {
                    expected.add(new ExpectedCharge(r.id(), r.name(), due, r.amountMinor(), r.kind(), false));
                }
            }
        }
        expected.addAll(transfers(slice));
        expected.sort(Comparator.comparing(ExpectedCharge::date)
                .thenComparing(Comparator.comparingLong((ExpectedCharge e) -> Math.abs(e.amountMinor())).reversed())
                .thenComparing(ExpectedCharge::name));
        return expected;
    }

    /**
     * Standing transfers the Recurring page lists as active (CP9.3), from the account they leave, or into the one they reach when only that
     * one is looked at. Daily ones (Round Up change) would only fill the calendar.
     */
    private List<ExpectedCharge> transfers(Slice slice) {
        var names = new java.util.HashMap<Long, String>();
        jdbc.query("SELECT id, name FROM account", rs -> {
            names.put(rs.getLong(1), rs.getString(2));
        });
        var expected = new ArrayList<ExpectedCharge>();
        for (var stream : recurrence.detectTransfers(LocalDate.now(clock), Slice.all(slice.currency()))) {
            Candidate c = stream.candidate();
            boolean out = slice.includes(c.accountId());
            boolean in = !out && stream.toAccountId() != null && slice.includes(stream.toAccountId());
            var anchor = new Anchor(c.cadence(), c.anchorMonth() == null ? 0 : c.anchorMonth(), c.anchorDay() == null ? 0 : c.anchorDay());
            if ((!out && !in) || c.cadence() == Cadence.DAILY || !stream.active()) {
                continue;
            }
            String name = in ? names.get(c.accountId()) : stream.toAccountId() != null ? names.get(stream.toAccountId())
                    : jdbc.queryForObject("SELECT display_name FROM merchant WHERE id = ?", String.class, c.merchantId());
            LocalDate horizon = stream.coveredTo().plusMonths(MONTHS_AHEAD);
            long period = anchor.nearestPeriod(c.nextExpectedDate());
            for (LocalDate due = anchor.dateIn(period); !due.isAfter(horizon); due = anchor.dateIn(++period)) {
                if (due.isAfter(stream.coveredTo())) {
                    expected.add(new ExpectedCharge(null, name, due, in ? c.expectedAmountMinor() : -c.expectedAmountMinor(),
                            c.amountKind(), true));
                }
            }
        }
        return expected;
    }
}
