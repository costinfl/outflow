package dev.costinfl.outflow.txn;

import dev.costinfl.outflow.counterpart.CounterpartService;
import dev.costinfl.outflow.ingest.parse.Iban;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Component;

/** Read side for transactions. */
@Component
public class TransactionQueries {

    static final String SELECT = """
            SELECT t.id, t.account_id, oa.name AS account_name, t.counterpart_id, cp.name AS counterpart_name,
                   """ + CounterpartService.LABEL_SQL + """
                    AS counterpart_label, t.booking_date, t.amount_minor, t.currency, t.others_share_minor, t.repaid_minor, t.description_raw,
                   t.merchant_id, m.key AS merchant_key, m.display_name, t.category_id, c.code AS category_code,
                   t.category_source, t.category_confidence, t.transfer_state, CASE WHEN t.transfer_state IS NOT NULL THEN coalesce(ta.name, cp.name, CASE WHEN cp.round_up THEN 'Round Up' END) END
                       AS transfer_account_name, t.status,
                   tt.amount_minor AS transfer_amount_minor, tt.currency AS transfer_currency,
                   t.subscription_id, s.name AS subscription_name, s.state AS subscription_state,
                   """ + Scope.MARK + """
                    AS mark_id
            FROM transaction t
            JOIN merchant m ON m.id = t.merchant_id
            JOIN account oa ON oa.id = t.account_id
            LEFT JOIN counterpart cp ON cp.id = t.counterpart_id
            LEFT JOIN category c ON c.id = t.category_id
            LEFT JOIN account ta ON ta.id = t.transfer_account_id
            LEFT JOIN transfer_pair tp ON tp.id = t.transfer_pair_id
            LEFT JOIN transaction tt ON tt.id = CASE WHEN tp.out_transaction_id = t.id
                                                     THEN tp.in_transaction_id ELSE tp.out_transaction_id END
            LEFT JOIN subscription s ON s.id = t.subscription_id
            """;

    static final RowMapper<TransactionView> ROW = (rs, i) -> new TransactionView(
            rs.getLong("id"), rs.getLong("account_id"), rs.getObject("booking_date", java.time.LocalDate.class),
            rs.getLong("amount_minor"), rs.getString("currency"), rs.getLong("others_share_minor"), rs.getLong("repaid_minor"), rs.getLong("merchant_id"), rs.getString("display_name"),
            rs.getString("merchant_key"), Iban.maskAll(rs.getString("description_raw")),
            (Long) rs.getObject("category_id"), rs.getString("category_code"), rs.getString("category_source"),
            rs.getBigDecimal("category_confidence"), rs.getString("transfer_state"),
            rs.getString("transfer_account_name"), (Long) rs.getObject("transfer_amount_minor"),
            rs.getString("transfer_currency"), rs.getString("status"), (Long) rs.getObject("subscription_id"),
            rs.getString("subscription_name"), rs.getString("subscription_state"),
            rs.getLong("mark_id") == 0 ? null : rs.getLong("mark_id"),
            rs.getString("account_name"), (Long) rs.getObject("counterpart_id"),
            rs.getObject("counterpart_id") == null ? null : rs.getString("counterpart_label"), rs.getString("counterpart_name"));

    private final JdbcTemplate jdbc;
    private final SavingsScope savings;

    public TransactionQueries(JdbcTemplate jdbc, SavingsScope savings) {
        this.jdbc = jdbc;
        this.savings = savings;
    }

    /** The transactions behind a home-screen number, newest first. */
    public List<TransactionView> list(TransactionFilter f) {
        var where = new StringBuilder(" WHERE " + Scope.PERIOD + " AND " + Scope.SLICE);
        var args = new ArrayList<Object>(java.util.Arrays.asList(f.slice().args(f.range().from(), f.range().toExclusive())));
        f.kind().ifPresent(k -> where.append(" AND ").append(k == TransactionFilter.Kind.SPEND ? Scope.SPEND : Scope.INCOME));
        f.category().ifPresent(id -> {
            where.append(" AND t.category_id = ?");
            args.add(id);
        });
        if (f.uncategorized()) {
            where.append(" AND t.category_id IS NULL");
        }
        f.merchant().ifPresent(id -> {
            where.append(" AND t.merchant_id = ?");
            args.add(id);
        });
        f.recurring().ifPresent(r -> where.append(r ? " AND " : " AND NOT ").append(Scope.RECURRING));
        f.subscription().ifPresent(id -> {
            where.append(" AND t.subscription_id = ?");
            args.add(id);
        });
        if (f.transfers()) {
            where.append(" AND " + Scope.OWN_TRANSFER);
        }
        if (f.savings()) {
            where.append(" AND ").append(savings.predicate(savings.onlySavings(f.slice())));
        }
        f.direction().ifPresent(d -> where.append(" AND ").append(d == TransactionFilter.Direction.OUT ? Scope.OUT : Scope.IN));
        f.mark().ifPresent(id -> {
            where.append(" AND " + Scope.MARK + " = ?");
            args.add(id);
        });
        f.search().ifPresent(q -> {
            var amount = amountMinor(q);
            if (amount.isPresent()) {
                where.append(" AND abs(t.amount_minor) = ?");
                args.add(amount.get());
            } else {
                where.append(" AND (m.display_name ILIKE ? OR m.key ILIKE ? OR t.description_raw ILIKE ?)");
                String like = "%" + q.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
                args.addAll(List.of(like, like, like));
            }
        });
        return jdbc.query(SELECT + where + " ORDER BY t.booking_date DESC, t.id DESC", ROW, args.toArray());
    }

    /** "18.50", "18,50", "1.234,56", "1850" → minor units; anything else is a text search. */
    static Optional<Long> amountMinor(String q) {
        String s = q.replace(" ", "");
        if (!s.matches("\\d{1,3}(?:[.,]\\d{3})*(?:[.,]\\d{1,2})?|\\d+(?:[.,]\\d{1,2})?")) {
            return Optional.empty();
        }
        int sep = Math.max(s.lastIndexOf('.'), s.lastIndexOf(','));
        boolean hasDecimals = sep >= 0 && s.length() - sep - 1 <= 2;
        String units = hasDecimals ? s.substring(0, sep).replaceAll("[.,]", "") : s.replaceAll("[.,]", "");
        String decimals = hasDecimals ? (s.substring(sep + 1) + "00").substring(0, 2) : "00";
        return Optional.of(Long.parseLong(units + decimals));
    }

    public Optional<TransactionView> find(long id) {
        return jdbc.query(SELECT + " WHERE t.id = ?", ROW, id).stream().findFirst();
    }
}
