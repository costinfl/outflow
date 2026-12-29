package dev.costinfl.outflow.merchant;

import dev.costinfl.outflow.counterpart.CounterpartService;
import dev.costinfl.outflow.merchant.normalize.Alias;
import dev.costinfl.outflow.merchant.normalize.MerchantNormalizer;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Assigns {@code transaction.merchant_id} from each transaction's counterparty when the parser named one, else its raw
 * description (pipeline stage H, first half).
 * Classify merchants, not transactions: a key is resolved once and every transaction with it shares the row.
 */
@Service
public class MerchantService {

    private final JdbcTemplate jdbc;

    public MerchantService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** The normalizer with the current alias table. Built per call: aliases are few and change rarely. */
    public MerchantNormalizer normalizer() {
        return new MerchantNormalizer(jdbc.query("SELECT match_type, pattern, merchant_key FROM merchant_alias",
                (rs, i) -> new Alias(Alias.MatchType.valueOf(rs.getString(1)), rs.getString(2), rs.getString(3))));
    }

    /** Assigns a merchant to every transaction that has none yet (after an import). Returns how many were set. */
    @Transactional
    public int assignMissing() {
        return assign("t.merchant_id IS NULL");
    }

    /**
     * Recomputes every transaction's merchant from its raw description, e.g. after an alias change. Only rows whose
     * merchant actually changes are written. Returns how many moved.
     */
    @Transactional
    public int reassignAll() {
        return assign("true");
    }

    /** {@link #reassignAll()} for transactions with a known counterpart account, once it is known whose accounts are whose. */
    @Transactional
    public int separateAccounts() {
        return assign("t.counterpart_id IS NOT NULL");
    }

    /** A counterpart account, with what makes it one the user would tell apart. */
    private record Account(long id, String masked, String label, String name, String holder, boolean mine) {

        /** Its own row among the merchants: the user's name for it, else whose it is and which. */
        String displayName() {
            return name != null ? name : holder == null ? label : MerchantNormalizer.displayName(holder) + " · " + label;
        }
    }

    private Map<Long, Account> accounts() {
        var accounts = new HashMap<Long, Account>();
        jdbc.query("SELECT cp.id, cp.iban_masked, " + CounterpartService.LABEL_SQL + """
                , coalesce(cp.name, a.name), CASE WHEN cp.round_up THEN 'ING Round Up' ELSE cp.holder END,
                       cp.account_id IS NOT NULL OR coalesce(cp.belongs IN ('CURRENT', 'SAVINGS'), false)
                           OR (cp.round_up AND cp.belongs IS NULL)
                FROM counterpart cp LEFT JOIN account a ON a.id = cp.account_id""", rs -> {
            accounts.put(rs.getLong(1), new Account(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4),
                    rs.getString(5), rs.getBoolean(6)));
        });
        return accounts;
    }

    /**
     * The names the bank prints for the user, by uploaded account: those on transfers with accounts known to be theirs.
     * Another account under such a name is most likely theirs too, so it is told apart from the start.
     */
    public Map<Long, Set<String>> ownNames() {
        var normalizer = normalizer();
        var names = new HashMap<Long, Set<String>>();
        jdbc.query("""
                SELECT DISTINCT t.account_id, t.counterparty_raw FROM transaction t JOIN counterpart cp ON cp.id = t.counterpart_id
                WHERE t.counterparty_raw IS NOT NULL AND t.counterparty_raw <> 'ING Round Up' AND (cp.account_id IS NOT NULL
                    OR cp.belongs IN ('CURRENT', 'SAVINGS') OR (cp.round_up AND cp.belongs IS NULL))""", rs -> {
            names.computeIfAbsent(rs.getLong(1), k -> new HashSet<>()).add(normalizer.key(rs.getString(2)));
        });
        return names;
    }

    private int assign(String where) {
        var normalizer = normalizer();
        var accounts = accounts();
        var ownNames = ownNames();
        var merchantIds = new HashMap<String, Long>();
        var accountMerchants = new HashMap<Long, Long>();
        record Row(long id, long accountId, String counterparty, String raw, Long merchantId, Long counterpartId) {}
        List<Row> rows = jdbc.query("""
                SELECT t.id, t.account_id, t.counterparty_raw, coalesce(t.counterparty_raw, t.description_raw), t.merchant_id, t.counterpart_id
                FROM transaction t WHERE """ + " " + where + " ORDER BY t.id", (rs, i) -> new Row(rs.getLong(1), rs.getLong(2),
                rs.getString(3), rs.getString(4), (Long) rs.getObject(5), (Long) rs.getObject(6)));
        int changed = 0;
        for (Row row : rows) {
            String key = normalizer.key(row.raw());
            Account account = row.counterpartId() == null ? null : accounts.get(row.counterpartId());
            // Round Up itself stays one thing; only transfers to and from an account take its name.
            boolean apart = account != null && row.counterparty() != null && !row.counterparty().equals("ING Round Up")
                    && (account.name() != null || account.mine() || ownNames.getOrDefault(row.accountId(), Set.of()).contains(key));
            long merchantId = apart
                    ? accountMerchants.computeIfAbsent(account.id(), k -> accountMerchant(account, row.merchantId(), key))
                    : merchantIds.computeIfAbsent(key, this::merchantId);
            if (row.merchantId() == null || row.merchantId() != merchantId) {
                jdbc.update("UPDATE transaction SET merchant_id = ? WHERE id = ?", merchantId, row.id());
                changed++;
            }
        }
        for (Account account : accounts.values()) {
            jdbc.update("UPDATE merchant SET display_name = ? WHERE counterpart_id = ? AND display_name <> ?",
                    account.displayName(), account.id(), account.displayName());
        }
        return changed;
    }

    /**
     * The row for one account. When it is new, what the user had decided for the name it was under comes along: the
     * category rule, a rejected suggestion, a plan split in two.
     */
    private long accountMerchant(Account account, Long previous, String previousKey) {
        var existing = jdbc.queryForList("SELECT id FROM merchant WHERE counterpart_id = ?", Long.class, account.id());
        if (!existing.isEmpty()) {
            return existing.getFirst();
        }
        String key = "ACCOUNT " + account.masked().replaceAll("[^A-Z0-9]+", " ");
        if (jdbc.queryForObject("SELECT count(*) FROM merchant WHERE key = ?", Integer.class, key) > 0) {
            key += " " + account.id(); // two accounts with the same visible digits
        }
        long id = jdbc.queryForObject("INSERT INTO merchant (key, display_name, counterpart_id) VALUES (?, ?, ?) RETURNING id",
                Long.class, key, account.displayName(), account.id());
        jdbc.update("""
                INSERT INTO category_rule (household_id, source, priority, match_type, pattern, category_id, direction)
                SELECT household_id, source, priority, match_type, ?, category_id, direction FROM category_rule
                WHERE source = 'USER' AND match_type = 'MERCHANT' AND pattern = ?""", key, previousKey);
        if (previous != null) {
            jdbc.update("""
                    INSERT INTO subscription_split (household_id, account_id, merchant_id, currency, direction, cut_minor)
                    SELECT household_id, account_id, ?, currency, direction, cut_minor FROM subscription_split WHERE merchant_id = ?""",
                    id, previous);
            jdbc.update("""
                    INSERT INTO subscription_rejection (household_id, merchant_id, currency, cadence, amount_minor, subscription_id, rejected_at, direction)
                    SELECT household_id, ?, currency, cadence, amount_minor, subscription_id, rejected_at, direction
                    FROM subscription_rejection WHERE merchant_id = ?""", id, previous);
        }
        return id;
    }

    /** The merchant row for a key, created on first sight with a default display name. */
    long merchantId(String key) {
        jdbc.update("INSERT INTO merchant (key, display_name) VALUES (?, ?) ON CONFLICT ON CONSTRAINT merchant_key_uq DO NOTHING",
                key, MerchantNormalizer.displayName(key));
        return jdbc.queryForObject("SELECT id FROM merchant WHERE key = ?", Long.class, key);
    }

    /** Merchant key → number of transactions, for tests and the debug view. */
    public Map<String, Long> transactionCountsByKey() {
        var counts = new java.util.TreeMap<String, Long>();
        jdbc.query("SELECT m.key, count(*) FROM transaction t JOIN merchant m ON m.id = t.merchant_id GROUP BY m.key",
                rs -> {
                    counts.put(rs.getString(1), rs.getLong(2));
                });
        return counts;
    }
}
