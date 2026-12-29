package dev.costinfl.outflow.insight;

import dev.costinfl.outflow.category.CategoryService;
import java.util.List;
import java.util.TreeSet;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The user's pay days: only ever set by the user, with the days of their confirmed income as a suggestion. */
@Service
public class PayDayService {

    private static final long HOUSEHOLD = CategoryService.HOUSEHOLD;

    private final JdbcTemplate jdbc;

    public PayDayService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<Integer> days() {
        return jdbc.queryForList("SELECT day FROM pay_day WHERE household_id = ? ORDER BY day", Integer.class, HOUSEHOLD);
    }

    /**
     * Where confirmed monthly income is due, whatever accounts or currency are being looked at. Income far below the
     * largest (interest, a refund every month) is nobody's pay day.
     */
    public List<Integer> suggested() {
        return jdbc.queryForList("""
                SELECT DISTINCT anchor_day FROM subscription
                WHERE household_id = ? AND direction = 'IN' AND state = 'CONFIRMED' AND cadence = 'MONTHLY'
                  AND expected_amount_minor * 10 >= (SELECT max(b.expected_amount_minor) FROM subscription b
                      WHERE b.household_id = subscription.household_id AND b.currency = subscription.currency
                        AND b.direction = 'IN' AND b.state = 'CONFIRMED' AND b.cadence = 'MONTHLY')
                  AND anchor_day IS NOT NULL AND anchor_day NOT IN (SELECT day FROM pay_day WHERE household_id = ?)
                ORDER BY anchor_day""", Integer.class, HOUSEHOLD, HOUSEHOLD);
    }

    /** Replaces them all; empty goes back to calendar months. */
    @Transactional
    public List<Integer> set(List<Integer> days) {
        if (days == null || days.stream().anyMatch(d -> d == null || d < 1 || d > 31)) {
            throw new IllegalArgumentException("days must be 1 to 31");
        }
        jdbc.update("DELETE FROM pay_day WHERE household_id = ?", HOUSEHOLD);
        for (int day : new TreeSet<>(days)) {
            jdbc.update("INSERT INTO pay_day (household_id, day) VALUES (?, ?)", HOUSEHOLD, day);
        }
        return days();
    }
}
