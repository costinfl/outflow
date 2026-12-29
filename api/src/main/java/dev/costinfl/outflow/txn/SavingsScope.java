package dev.costinfl.outflow.txn;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Money put aside and taken back (CP9.3), seen from one side so that no transfer counts twice. With a current account
 * or card in the slice: what leaves it for savings, whether that account is uploaded or not (Round Up, a deposit). With
 * savings accounts only: what arrives there from the user's other accounts. The list behind a figure uses the same side.
 */
@Component
public class SavingsScope {

    private static final String SAVINGS_ACCOUNT = "(SELECT a.kind FROM account a WHERE a.id = t.account_id) = 'SAVINGS'";

    /** Category Savings, on an account that is not a savings account itself. */
    private static final String FROM_CURRENT = "(c.code = 'SAVINGS' AND NOT " + SAVINGS_ACCOUNT + ")";
    private static final String IN_SAVINGS = "(" + Scope.OWN_TRANSFER + " AND " + SAVINGS_ACCOUNT + ")";

    private final JdbcTemplate jdbc;

    public SavingsScope(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Only savings accounts are looked at: putting aside is money in, not out. */
    public boolean onlySavings(Slice slice) {
        return jdbc.queryForObject("SELECT count(*) > 0 AND bool_and(a.kind = 'SAVINGS') FROM account a WHERE EXISTS "
                + "(SELECT 1 FROM transaction t WHERE t.account_id = a.id AND " + Scope.SLICE + ")", Boolean.class, slice.args());
    }

    public String predicate(boolean onlySavings) {
        return onlySavings ? IN_SAVINGS : FROM_CURRENT;
    }
}
