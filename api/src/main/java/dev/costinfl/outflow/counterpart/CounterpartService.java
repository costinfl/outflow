package dev.costinfl.outflow.counterpart;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.costinfl.outflow.category.CategoryService;
import dev.costinfl.outflow.ingest.account.IbanHasher;
import dev.costinfl.outflow.ingest.parse.Iban;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The account on the other side of each transaction (CP9.2), read from its raw row. IBANs are held in memory only; the
 * table keeps their HMAC, masked form and bank.
 */
@Service
public class CounterpartService {

    private static final long HOUSEHOLD = CategoryService.HOUSEHOLD;
    private static final TypeReference<Map<String, String>> FIELDS = new TypeReference<>() {};

    /** What the user calls an account: the bank and the last four digits, e.g. "BCR ···3625". */
    public static final String LABEL_SQL = "(coalesce(cp.bank, 'Account') || ' ···' || right(cp.iban_masked, 4))";

    private final JdbcTemplate jdbc;
    private final IbanHasher hasher;
    private final ObjectMapper json;

    public CounterpartService(JdbcTemplate jdbc, IbanHasher hasher, ObjectMapper json) {
        this.jdbc = jdbc;
        this.hasher = hasher;
        this.json = json;
    }

    /** Reads the counterpart of every transaction not looked at yet (new ones, or all after an update). */
    @Transactional
    public void assignMissing() {
        record Row(long id, String payload, String text, byte[] own) {}
        List<Row> rows = jdbc.query("""
                SELECT t.id, r.payload::text, concat_ws(' ', t.counterparty_raw, t.description_raw), a.iban_hash
                FROM transaction t JOIN account a ON a.id = t.account_id
                LEFT JOIN LATERAL (SELECT min(raw_row_id) AS id FROM transaction_source WHERE transaction_id = t.id) s ON true
                LEFT JOIN raw_row r ON r.id = s.id
                WHERE t.household_id = ? AND NOT t.counterpart_checked""",
                (rs, i) -> new Row(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getBytes(4)), HOUSEHOLD);
        if (rows.isEmpty()) {
            return;
        }
        var ids = new HashMap<ByteBuffer, Long>();
        var updates = new ArrayList<Object[]>();
        for (Row r : rows) {
            Map<String, String> fields = fields(r.payload());
            Long id = null;
            for (Iban iban : candidates(fields, r.text())) {
                byte[] hash = hasher.hash(iban);
                if (!java.util.Arrays.equals(hash, r.own())) {
                    String bank = Banks.of(iban, fields.get("Banca"));
                    Long known = ids.get(ByteBuffer.wrap(hash));
                    if (known == null || bank != null) {
                        known = upsert(hash, iban, bank);
                        ids.put(ByteBuffer.wrap(hash), known);
                    }
                    id = known;
                    break;
                }
            }
            updates.add(new Object[] {id, r.id()});
        }
        jdbc.batchUpdate("UPDATE transaction SET counterpart_id = ?, counterpart_checked = true WHERE id = ?", updates);
        jdbc.update("""
                UPDATE counterpart cp SET holder = x.holder, round_up = x.round_up
                FROM (SELECT counterpart_id, mode() WITHIN GROUP (ORDER BY counterparty_raw)
                               FILTER (WHERE counterparty_raw IS DISTINCT FROM 'ING Round Up') AS holder,
                             bool_or(counterparty_raw IS NOT DISTINCT FROM 'ING Round Up') AS round_up
                      FROM transaction WHERE counterpart_id IS NOT NULL GROUP BY counterpart_id) x
                WHERE x.counterpart_id = cp.id AND (cp.holder, cp.round_up) IS DISTINCT FROM (x.holder, x.round_up)""");
    }

    /** The fields that name an account first ("In contul", "Din contul", "… IBAN"), then any other text. */
    private static List<Iban> candidates(Map<String, String> fields, String text) {
        var found = new ArrayList<Iban>();
        fields.forEach((key, value) -> {
            if (key.toLowerCase(java.util.Locale.ROOT).matches(".*(contul|iban).*")) {
                found.addAll(Iban.findAll(value));
            }
        });
        fields.values().forEach(value -> found.addAll(Iban.findAll(value)));
        found.addAll(Iban.findAll(text));
        return found;
    }

    private Map<String, String> fields(String payload) {
        try {
            return payload == null ? Map.of() : json.readValue(payload, FIELDS);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private long upsert(byte[] hash, Iban iban, String bank) {
        return jdbc.queryForObject("""
                INSERT INTO counterpart (household_id, iban_hash, iban_masked, bank) VALUES (?, ?, ?, ?)
                ON CONFLICT ON CONSTRAINT counterpart_iban_uq DO UPDATE SET bank = coalesce(excluded.bank, counterpart.bank)
                RETURNING id""", Long.class, HOUSEHOLD, hash, iban.masked(), bank);
    }

    /** The links that are known without learning: the user's, and accounts whose own IBAN the statements gave. */
    public Map<Long, Long> knownAccounts() {
        var links = new LinkedHashMap<Long, Long>();
        jdbc.query("""
                SELECT cp.id, coalesce(CASE WHEN cp.account_source = 'USER' THEN cp.account_id END, a.id)
                FROM counterpart cp LEFT JOIN account a ON a.iban_hash = cp.iban_hash AND a.household_id = cp.household_id
                WHERE cp.household_id = ? AND cp.belongs IS NULL AND (cp.account_source = 'USER' OR a.id IS NOT NULL)""",
                rs -> {
                    links.put(rs.getLong(1), rs.getLong(2));
                }, HOUSEHOLD);
        return links;
    }

    /** Stores what a run learned; links that no longer hold are dropped, the user's stay. */
    @Transactional
    public void storeAccounts(Map<Long, Long> links) {
        for (long id : jdbc.queryForList("SELECT id FROM counterpart WHERE account_source = 'AUTO'", Long.class)) {
            if (!links.containsKey(id)) {
                jdbc.update("UPDATE counterpart SET account_id = NULL, account_source = NULL WHERE id = ?", id);
            }
        }
        links.forEach((id, account) -> jdbc.update("""
                UPDATE counterpart SET account_id = ?, account_source = 'AUTO'
                WHERE id = ? AND belongs IS NULL AND account_source IS DISTINCT FROM 'USER' AND account_id IS DISTINCT FROM ?""",
                account, id, account));
    }

    /**
     * The user's answer: a name, and whose account it is. {@code accountId}: this is that uploaded account; otherwise
     * {@code belongs}; both null = not said (what is learned applies again).
     */
    @Transactional
    public boolean answer(long id, String name, Belongs belongs, Long accountId) {
        if (belongs != null && accountId != null) {
            throw new IllegalArgumentException("Either belongs or accountId");
        }
        if (accountId != null && jdbc.queryForObject("SELECT count(*) FROM account WHERE id = ? AND household_id = ?",
                Integer.class, accountId, HOUSEHOLD) == 0) {
            throw new IllegalArgumentException("Unknown account");
        }
        return jdbc.update("""
                UPDATE counterpart SET name = ?, belongs = ?, account_id = ?, account_source = CASE WHEN ?::bigint IS NULL THEN NULL ELSE 'USER' END
                WHERE id = ? AND household_id = ?""", name, belongs == null ? null : belongs.name(), accountId, accountId, id,
                HOUSEHOLD) > 0;
    }

    /** OTHER: somebody else's. CURRENT, SAVINGS: the user's own, not uploaded: money moved there is not spending. */
    public enum Belongs { OTHER, CURRENT, SAVINGS }
}
