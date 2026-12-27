package dev.costinfl.outflow.recurring;

import java.time.LocalDate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * How far an account's statements reach. Something recurring that did not come has stopped only if the statements cover
 * the day it was due; past them there is just nothing uploaded yet (CP8.5, CP8.6).
 */
@Component
class StatementCoverage {

    private final JdbcTemplate jdbc;

    StatementCoverage(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** The account's last transaction, never later than {@code asOf}; {@code asOf} for an account without any. */
    LocalDate coveredTo(long accountId, LocalDate asOf) {
        LocalDate last = jdbc.queryForObject("SELECT max(booking_date) FROM transaction WHERE account_id = ? AND superseded_by IS NULL",
                LocalDate.class, accountId);
        return last == null || last.isAfter(asOf) ? asOf : last;
    }
}
