package dev.costinfl.outflow.recurring;

import dev.costinfl.outflow.category.CategoryRule.Direction;
import dev.costinfl.outflow.recurring.RecurrenceDetector.Group;
import dev.costinfl.outflow.txn.Scope;
import dev.costinfl.outflow.txn.Slice;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Runs the detector over every account's outgoing charges (DESIGN: Recurrence detection, step 1), and over its income.
 * Transfers, cash withdrawals and refunds are never subscriptions, so they are left out before grouping. Income is
 * money received in an INCOME category: uncategorized money in is not income until the user says so.
 */
@Service
public class RecurrenceService {

    private final JdbcTemplate jdbc;
    private final StatementCoverage coverage;
    private final RecurrenceDetector detector = new RecurrenceDetector();

    RecurrenceService(JdbcTemplate jdbc, StatementCoverage coverage) {
        this.jdbc = jdbc;
        this.coverage = coverage;
    }

    /**
     * Recurring transfers out (own-account pairs and the Transfer category), from transactions booked up to
     * {@code asOf} in one currency and the selected accounts, strongest first. Each comes with the own account most of
     * its transfers went to, when they are paired.
     */
    public List<TransferStream> detectTransfers(LocalDate asOf, Slice slice) {
        record Key(long accountId, long merchantId) {}
        var groups = new LinkedHashMap<Key, List<Occurrence>>();
        var destination = new java.util.HashMap<Long, Long>();
        jdbc.query("""
                SELECT t.account_id, t.merchant_id, t.id, t.booking_date, -t.amount_minor, t.transfer_account_id
                FROM transaction t LEFT JOIN category c ON c.id = t.category_id
                WHERE t.amount_minor < 0 AND t.merchant_id IS NOT NULL AND t.superseded_by IS NULL
                  AND t.booking_date <= ? AND (t.transfer_state IS NOT NULL OR c.kind = 'TRANSFER')
                  AND""" + " " + Scope.SLICE + """

                ORDER BY t.account_id, t.merchant_id, t.booking_date, t.id""", rs -> {
            groups.computeIfAbsent(new Key(rs.getLong(1), rs.getLong(2)), k -> new ArrayList<>())
                    .add(new Occurrence(rs.getLong(3), rs.getObject(4, LocalDate.class), rs.getLong(5)));
            if (rs.getObject(6) != null) {
                destination.put(rs.getLong(3), rs.getLong(6));
            }
        }, slice.args(asOf));
        var streams = new ArrayList<TransferStream>();
        var covered = new java.util.HashMap<Long, LocalDate>();
        groups.forEach((key, occurrences) -> {
            // How recent the last one is counts from the end of the account's statements, not from today.
            LocalDate until = covered.computeIfAbsent(key.accountId(), id -> coverage.coveredTo(id, asOf));
            for (Candidate c : detector.detect(new Group(key.accountId(), key.merchantId(), slice.currency(), occurrences), until)) {
                if (c.strength() != Candidate.Strength.PROPOSED) {
                    continue;
                }
                Long to = c.transactionIds().stream().map(destination::get).filter(java.util.Objects::nonNull)
                        .collect(java.util.stream.Collectors.groupingBy(id -> id, java.util.stream.Collectors.counting()))
                        .entrySet().stream().max(java.util.Map.Entry.comparingByValue()).map(java.util.Map.Entry::getKey)
                        .orElse(null);
                streams.add(new TransferStream(c, to, until));
            }
        });
        streams.sort((a, b) -> Double.compare(b.candidate().confidence(), a.candidate().confidence()));
        return streams;
    }

    /**
     * A detected standing transfer, the own account it goes to (null when not paired), and how far the statements of the
     * account it leaves reach.
     */
    public record TransferStream(Candidate candidate, Long toAccountId, LocalDate coveredTo) {

        /** The next one is not overdue by those statements: listed as active, and expected in the calendar. */
        boolean active() {
            return !coveredTo.isAfter(candidate.nextExpectedDate()
                    .plusDays(candidate.cadence().toleranceDays + AlertService.GRACE_DAYS));
        }
    }

    /**
     * Candidates across all accounts, payments and income, strongest first. How recent the last charge is counts from the
     * end of its account's statements, not from {@code today}: a suggestion does not fade while nothing is uploaded (CP8.7).
     */
    public List<Candidate> detect(LocalDate today) {
        record Key(long accountId, long merchantId, String currency, Direction direction) {}
        var groups = new LinkedHashMap<Key, List<Occurrence>>();
        jdbc.query("""
                SELECT t.account_id, t.merchant_id, t.currency, t.id, t.booking_date, abs(t.amount_minor),
                       CASE WHEN t.amount_minor < 0 THEN 'OUT' ELSE 'IN' END
                FROM transaction t LEFT JOIN category c ON c.id = t.category_id
                WHERE t.merchant_id IS NOT NULL AND t.transfer_state IS NULL AND t.superseded_by IS NULL
                  AND ((t.amount_minor < 0 AND (c.id IS NULL OR (c.kind <> 'TRANSFER' AND c.code <> 'CASH')))
                    OR (t.amount_minor > 0 AND c.kind = 'INCOME'))
                ORDER BY 7 DESC, t.account_id, t.merchant_id, t.currency, t.booking_date, t.id""", rs -> {
            var key = new Key(rs.getLong(1), rs.getLong(2), rs.getString(3), Direction.valueOf(rs.getString(7)));
            groups.computeIfAbsent(key, k -> new ArrayList<>())
                    .add(new Occurrence(rs.getLong(4), rs.getObject(5, LocalDate.class), rs.getLong(6)));
        });
        // The user's splits: "two plans from one merchant" (CP6.16).
        var cuts = new java.util.HashMap<Key, List<Long>>();
        jdbc.query("SELECT account_id, merchant_id, currency, direction, cut_minor FROM subscription_split", rs -> {
            cuts.computeIfAbsent(new Key(rs.getLong(1), rs.getLong(2), rs.getString(3), Direction.valueOf(rs.getString(4))),
                    k -> new ArrayList<>()).add(rs.getLong(5));
        });
        var candidates = new ArrayList<Candidate>();
        var covered = new java.util.HashMap<Long, LocalDate>();
        groups.forEach((key, occurrences) -> {
            LocalDate until = covered.computeIfAbsent(key.accountId(), id -> coverage.coveredTo(id, today));
            candidates.addAll(detector.detect(new Group(key.accountId(), key.merchantId(), key.currency(), occurrences,
                    key.direction(), cuts.getOrDefault(key, List.of())), until));
        });
        candidates.sort((a, b) -> Double.compare(b.confidence(), a.confidence()));
        return candidates;
    }
}
