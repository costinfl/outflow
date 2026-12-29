package dev.costinfl.outflow.counterpart;

import dev.costinfl.outflow.counterpart.CounterpartService.Belongs;
import dev.costinfl.outflow.ingest.UploadService;
import dev.costinfl.outflow.merchant.MerchantService;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping(path = "/api/counterparts", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "counterparts")
public class CounterpartController {

    static final int NAME_MAX = 60;

    public record CounterpartAnswer(
            @Schema(description = "What to call it, up to 60 characters; absent = no name") String name,
            @Schema(description = "Whose it is; absent = not said") Belongs belongs,
            @Schema(description = "It is this uploaded account (instead of belongs)") Long accountId) {}

    private final JdbcTemplate jdbc;
    private final CounterpartService counterparts;
    private final MerchantService merchants;
    private final UploadService uploads;

    public CounterpartController(JdbcTemplate jdbc, CounterpartService counterparts, MerchantService merchants,
            UploadService uploads) {
        this.jdbc = jdbc;
        this.counterparts = counterparts;
        this.merchants = merchants;
        this.uploads = uploads;
    }

    /** The most used first. */
    @GetMapping
    public List<CounterpartView> counterparts() {
        var ownNames = merchants.ownNames();
        var normalizer = merchants.normalizer();
        Set<Long> underOwnName = new HashSet<>();
        jdbc.query("""
                SELECT DISTINCT account_id, counterparty_raw, counterpart_id FROM transaction
                WHERE counterpart_id IS NOT NULL AND counterparty_raw IS NOT NULL""", rs -> {
            if (ownNames.getOrDefault(rs.getLong(1), Set.of()).contains(normalizer.key(rs.getString(2)))) {
                underOwnName.add(rs.getLong(3));
            }
        });
        return jdbc.query("SELECT cp.*, " + CounterpartService.LABEL_SQL + """
                 AS label, x.n, x.last FROM counterpart cp
                JOIN (SELECT counterpart_id, count(*) AS n, max(booking_date) AS last FROM transaction
                      WHERE superseded_by IS NULL GROUP BY counterpart_id) x ON x.counterpart_id = cp.id
                ORDER BY x.n DESC, cp.id""", (rs, i) -> {
            var belongs = rs.getString("belongs") == null ? null : Belongs.valueOf(rs.getString("belongs"));
            Long account = (Long) rs.getObject("account_id");
            boolean roundUp = rs.getBoolean("round_up");
            return new CounterpartView(rs.getLong("id"), rs.getString("label"), rs.getString("iban_masked"),
                    rs.getString("holder"), rs.getString("name"), belongs, account, "AUTO".equals(rs.getString("account_source")),
                    roundUp, belongs == null && account == null && !roundUp && underOwnName.contains(rs.getLong("id")),
                    rs.getInt("n"), rs.getObject("last", LocalDate.class));
        });
    }

    /** Names an account and says whose it is; transfers, categories and recurring payments follow. */
    @PutMapping(path = "/{id}", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Transactional
    public CounterpartView answerCounterpart(@PathVariable long id, @RequestBody CounterpartAnswer body) {
        String name = body.name() == null || body.name().isBlank() ? null : body.name().strip();
        if (name != null && name.length() > NAME_MAX) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "name must be at most " + NAME_MAX + " characters");
        }
        try {
            if (!counterparts.answer(id, name, body.belongs(), body.accountId())) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No counterpart " + id);
            }
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
        uploads.derive();
        return counterparts().stream().filter(c -> c.id() == id).findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No counterpart " + id));
    }
}
