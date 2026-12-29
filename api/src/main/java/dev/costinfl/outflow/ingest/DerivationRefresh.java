package dev.costinfl.outflow.ingest;

import dev.costinfl.outflow.mark.MarkService;
import dev.costinfl.outflow.merchant.MerchantService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * After an update that changes how merchants, categories or transfers are recognised, recomputes them once at start, from
 * the raw rows, so the user does not have to upload or edit something first (CP9.1). What the user decided stays: the
 * derived stages never touch it, and marks follow their merchant.
 */
@Component
public class DerivationRefresh implements ApplicationRunner {

    /** Raise it with every change of those rules (names, seed aliases and keywords, pairing, recurrence). */
    static final int VERSION = 2;

    private static final Logger log = LoggerFactory.getLogger(DerivationRefresh.class);

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final MerchantService merchants;
    private final MarkService marks;
    private final UploadService uploads;

    public DerivationRefresh(JdbcTemplate jdbc, TransactionTemplate tx, MerchantService merchants, MarkService marks,
            UploadService uploads) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.merchants = merchants;
        this.marks = marks;
        this.uploads = uploads;
    }

    @Override
    public void run(ApplicationArguments args) {
        refresh();
    }

    /** Returns whether anything had to be recomputed. */
    boolean refresh() {
        return Boolean.TRUE.equals(tx.execute(s -> {
            int stored = jdbc.queryForObject("SELECT version FROM derivation FOR UPDATE", Integer.class);
            if (stored >= VERSION) {
                return false;
            }
            int moved = marks.following(merchants::reassignAll);
            uploads.derive();
            jdbc.update("UPDATE derivation SET version = ?", VERSION);
            log.info("Recomputed merchants, categories and transfers for this version ({} transactions renamed)", moved);
            return true;
        }));
    }
}
