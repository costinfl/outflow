package dev.costinfl.outflow.mark;

import dev.costinfl.outflow.category.CategoryService;
import dev.costinfl.outflow.mark.Mark.Code;
import dev.costinfl.outflow.mark.Mark.Color;
import dev.costinfl.outflow.mark.Mark.Icon;
import dev.costinfl.outflow.mark.Mark.MarkedMerchant;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The user's marks and what they are on. Which one a transaction shows is {@link dev.costinfl.outflow.txn.Scope#MARK}:
 * its own, else "between my accounts", else its merchant's.
 */
@Service
public class MarkService {

    private static final long HOUSEHOLD = CategoryService.HOUSEHOLD;
    static final int NAME_MAX = 40;

    /**
     * What the user decided for a transaction and its merchant: enough to put it back.
     *
     * @param single       this transaction has its own answer, which may be "no mark" ({@code singleMarkId} absent)
     */
    public record MarkChoice(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "This transaction has its own answer") boolean single,
            @Schema(description = "Its own mark; absent with single = true means it has none, whatever its merchant has")
            Long singleMarkId,
            @Schema(description = "The mark on everything from its merchant") Long merchantMarkId) {}

    private final JdbcTemplate jdbc;

    public MarkService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<Mark> list() {
        Map<Long, List<MarkedMerchant>> merchants = new HashMap<>();
        jdbc.query("""
                SELECT mm.mark_id, m.id, m.display_name FROM merchant_mark mm JOIN merchant m ON m.id = mm.merchant_id
                WHERE EXISTS (SELECT 1 FROM transaction t WHERE t.merchant_id = m.id) ORDER BY m.display_name, m.id""", rs -> {
            merchants.computeIfAbsent(rs.getLong(1), k -> new java.util.ArrayList<>())
                    .add(new MarkedMerchant(rs.getLong(2), rs.getString(3)));
        });
        return jdbc.query("""
                SELECT k.id, k.code, k.name, k.color, k.icon,
                       (SELECT count(*) FROM transaction_mark x WHERE x.mark_id = k.id) AS singles
                FROM mark k WHERE k.household_id = ? ORDER BY k.code IS NULL, k.id""", (rs, i) -> {
            var code = rs.getString("code") == null ? null : Code.valueOf(rs.getString("code"));
            return new Mark(rs.getLong("id"), code, rs.getString("name"), Color.valueOf(rs.getString("color")),
                    Icon.valueOf(rs.getString("icon")), code == Code.RECURRING || code == Code.OWN_TRANSFER,
                    List.copyOf(merchants.getOrDefault(rs.getLong("id"), List.of())), rs.getInt("singles"));
        }, HOUSEHOLD);
    }

    public Optional<Mark> find(long id) {
        return list().stream().filter(m -> m.id() == id).findFirst();
    }

    @Transactional
    public Mark create(String name, Color color, Icon icon) {
        String clean = checked(name, color, icon, null);
        long id = jdbc.queryForObject("INSERT INTO mark (household_id, name, color, icon) VALUES (?, ?, ?, ?) RETURNING id",
                Long.class, HOUSEHOLD, clean, color.name(), icon.name());
        return find(id).orElseThrow();
    }

    /** Also for the predefined ones: their name, colour and icon are the user's to choose. */
    @Transactional
    public Optional<Mark> edit(long id, String name, Color color, Icon icon) {
        if (find(id).isEmpty()) {
            return Optional.empty();
        }
        String clean = checked(name, color, icon, id);
        jdbc.update("UPDATE mark SET name = ?, color = ?, icon = ? WHERE id = ?", clean, color.name(), icon.name(), id);
        return find(id);
    }

    /** Takes it off everything it is on. */
    @Transactional
    public void delete(long id) {
        if (find(id).map(m -> m.code() != null).orElse(false)) {
            throw new IllegalArgumentException("A predefined mark cannot be deleted");
        }
        jdbc.update("DELETE FROM mark WHERE id = ? AND household_id = ?", id, HOUSEHOLD);
    }

    /** The transaction's own answer: from the pending row it replaced when it has none itself. */
    public MarkChoice choice(long transactionId) {
        record Own(Long markId) {}
        var own = jdbc.query("""
                SELECT x.mark_id FROM transaction_mark x JOIN transaction p ON p.id = x.transaction_id
                WHERE p.id = ? OR p.superseded_by = ? ORDER BY p.id = ? DESC, p.id LIMIT 1""",
                (rs, i) -> new Own((Long) rs.getObject(1)), transactionId, transactionId, transactionId).stream().findFirst();
        Long merchant = jdbc.query("""
                SELECT mm.mark_id FROM merchant_mark mm JOIN transaction t ON t.merchant_id = mm.merchant_id
                WHERE t.id = ?""", (rs, i) -> rs.getLong(1), transactionId).stream().findFirst().orElse(null);
        return new MarkChoice(own.isPresent(), own.map(Own::markId).orElse(null), merchant);
    }

    /** How many transactions "all from this merchant" is. */
    public int similar(long transactionId) {
        return jdbc.queryForObject("""
                SELECT count(*) FROM transaction t WHERE t.superseded_by IS NULL
                  AND t.merchant_id = (SELECT merchant_id FROM transaction WHERE id = ?)""", Integer.class, transactionId);
    }

    /**
     * Marks one transaction, or everything from its merchant, now and in future imports; null takes the mark off.
     * "All" also drops this transaction's own answer, so it follows; other single answers stay.
     *
     * @return the choice before, for undo
     */
    @Transactional
    public MarkChoice set(long transactionId, Long markId, boolean applyToMerchant) {
        var before = choice(transactionId);
        restore(transactionId, applyToMerchant ? new MarkChoice(false, null, markId)
                : new MarkChoice(true, markId, before.merchantMarkId()));
        return before;
    }

    /** Puts a transaction's and its merchant's choices exactly as given. */
    @Transactional
    public void restore(long transactionId, MarkChoice choice) {
        requireAssignable(choice.singleMarkId());
        requireAssignable(choice.merchantMarkId());
        // The pending row's answer is moved over, not left behind to come back.
        jdbc.update("""
                DELETE FROM transaction_mark WHERE transaction_id = ?
                   OR transaction_id IN (SELECT id FROM transaction WHERE superseded_by = ?)""", transactionId, transactionId);
        if (choice.single()) {
            jdbc.update("INSERT INTO transaction_mark (transaction_id, mark_id) VALUES (?, ?)", transactionId, choice.singleMarkId());
        }
        setMerchant(jdbc.queryForObject("SELECT merchant_id FROM transaction WHERE id = ?", Long.class, transactionId),
                choice.merchantMarkId());
    }

    /** Marks everything from a merchant, or takes its mark off (null). */
    @Transactional
    public void setMerchant(long merchantId, Long markId) {
        requireAssignable(markId);
        if (markId == null) {
            jdbc.update("DELETE FROM merchant_mark WHERE merchant_id = ?", merchantId);
        } else {
            jdbc.update("""
                    INSERT INTO merchant_mark (merchant_id, mark_id) VALUES (?, ?)
                    ON CONFLICT (merchant_id) DO UPDATE SET mark_id = excluded.mark_id""", merchantId, markId);
        }
    }

    /**
     * Runs a change that moves transactions to other merchants (an alias) and lets marks follow: a merchant without a
     * mark gets the one of the merchant whose transactions it received. One that has a mark keeps it.
     */
    @Transactional
    public <T> T following(Supplier<T> move) {
        record Marked(long transactionId, long merchantId, long markId) {}
        var before = jdbc.query("""
                SELECT t.id, t.merchant_id, mm.mark_id FROM transaction t JOIN merchant_mark mm ON mm.merchant_id = t.merchant_id
                ORDER BY t.id""", (rs, i) -> new Marked(rs.getLong(1), rs.getLong(2), rs.getLong(3)));
        T result = move.get();
        for (var m : before) {
            jdbc.update("""
                    INSERT INTO merchant_mark (merchant_id, mark_id)
                    SELECT merchant_id, ? FROM transaction WHERE id = ? AND merchant_id <> ?
                    ON CONFLICT (merchant_id) DO NOTHING""", m.markId(), m.transactionId(), m.merchantId());
        }
        return result;
    }

    private void requireAssignable(Long markId) {
        if (markId != null && find(markId).filter(m -> !m.automatic()).isEmpty()) {
            throw new IllegalArgumentException("Unknown mark");
        }
    }

    private String checked(String name, Color color, Icon icon, Long self) {
        String clean = name == null ? "" : name.strip();
        if (clean.isEmpty() || clean.length() > NAME_MAX || color == null || icon == null) {
            throw new IllegalArgumentException("A mark needs a name of 1 to " + NAME_MAX + " characters, a colour and an icon");
        }
        if (jdbc.queryForObject("SELECT count(*) FROM mark WHERE household_id = ? AND lower(name) = lower(?) AND id IS DISTINCT FROM ?",
                Integer.class, HOUSEHOLD, clean, self) > 0) {
            throw new IllegalStateException("There is a mark with this name");
        }
        return clean;
    }
}
