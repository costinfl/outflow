package dev.costinfl.outflow.recurring;

import dev.costinfl.outflow.recurring.Candidate.AmountKind;
import dev.costinfl.outflow.recurring.RecurrenceDetector.Anchor;
import dev.costinfl.outflow.txn.Slice;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Confirmed recurring payments and income after the last statement (CP8.4): what is still to come, never part of any
 * figure. Each account is judged by how far its own statements reach, not by today: a due date they do not cover says
 * nothing about whether the charge came, so a payment the system ended only because time passed is still expected.
 */
@Service
public class ExpectedCharges {

    /** How far past an account's last transaction charges are expected. */
    static final int MONTHS_AHEAD = 3;

    public record ExpectedCharge(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) long subscriptionId,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String name,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "The day it is due") LocalDate date,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Signed minor units; negative = money out")
            long amountMinor,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "VARIABLE: about this much") AmountKind amountKind) {}

    private final JdbcTemplate jdbc;

    public ExpectedCharges(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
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
                WHERE (s.state = 'CONFIRMED' OR (s.state = 'ENDED' AND s.ended_by = 'SYSTEM'))
                  AND s.next_expected_date IS NOT NULL
                  AND s.currency = ? AND (?::bigint[] IS NULL OR s.account_id = ANY (?::bigint[]))""",
                (rs, i) -> new Row(rs.getLong("id"), rs.getString("name"),
                        new Anchor(Cadence.valueOf(rs.getString("cadence")), rs.getInt("anchor_month"), rs.getInt("anchor_day")),
                        rs.getObject("next_expected_date", LocalDate.class), rs.getLong("amount"),
                        AmountKind.valueOf(rs.getString("amount_kind")), rs.getObject("reach", LocalDate.class)),
                slice.args());
        var expected = new ArrayList<ExpectedCharge>();
        for (Row r : rows) {
            if (stopped(r.anchor(), r.next(), r.reach())) {
                continue;
            }
            LocalDate horizon = r.reach().plusMonths(MONTHS_AHEAD);
            long period = r.anchor().nearestPeriod(r.next());
            for (LocalDate due = r.anchor().dateIn(period); !due.isAfter(horizon); due = r.anchor().dateIn(++period)) {
                if (due.isAfter(r.reach())) {
                    expected.add(new ExpectedCharge(r.id(), r.name(), due, r.amountMinor(), r.kind()));
                }
            }
        }
        expected.sort(Comparator.comparing(ExpectedCharge::date)
                .thenComparing(Comparator.comparingLong((ExpectedCharge e) -> Math.abs(e.amountMinor())).reversed())
                .thenComparing(ExpectedCharge::subscriptionId));
        return expected;
    }

    /** Two due dates in a row missed within the statements: AlertService's rule for an ended payment. */
    private static boolean stopped(Anchor anchor, LocalDate next, LocalDate reach) {
        return reach.isAfter(anchor.nextDue(next).plusDays(anchor.cadence().toleranceDays + AlertService.GRACE_DAYS));
    }
}
