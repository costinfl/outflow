package dev.costinfl.outflow.mark;

import static org.assertj.core.api.Assertions.assertThat;

import dev.costinfl.outflow.TestcontainersConfiguration;
import dev.costinfl.outflow.category.CategoryService;
import dev.costinfl.outflow.ingest.ImportFixtures;
import dev.costinfl.outflow.ingest.UploadService;
import dev.costinfl.outflow.insight.MonthSummary;
import dev.costinfl.outflow.insight.PeriodStats;
import dev.costinfl.outflow.insight.PeriodStats.PeriodMark;
import dev.costinfl.outflow.mark.Mark.Code;
import dev.costinfl.outflow.mark.Mark.MarkedMerchant;
import dev.costinfl.outflow.mark.MarkController.MarkChange;
import dev.costinfl.outflow.mark.MarkController.TransactionMarks;
import dev.costinfl.outflow.mark.MarkService.MarkChoice;
import dev.costinfl.outflow.txn.TransactionController.TransactionList;
import dev.costinfl.outflow.txn.TransactionView;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.jdbc.core.JdbcTemplate;

/** CP8.3: marks. Main, March 2026: Ana 200.00 and 50.00 out and 30.00 in, Lidl 100.00, and 1,000.00 moved to Savings. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
class MarkTest {

    static final String MARCH = "from=2026-03-01&to=2026-03-31";
    static final String LEDGER = """
            Date,Description,Amount,Currency
            2026-03-02,ANA IONESCU,-200.00,RON
            2026-03-05,ANA IONESCU,-50.00,RON
            2026-03-08,ANA IONESCU,30.00,RON
            2026-03-09,CUMPARARE POS LIDL,-100.00,RON
            2026-03-12,TRANSFER CATRE CONT ECONOMII,-1000.00,RON
            """;

    @Autowired UploadService uploads;
    @Autowired CategoryService categories;
    @Autowired TestRestTemplate http;
    @Autowired JdbcTemplate jdbc;

    long main, family;

    @BeforeEach
    void setUp() throws Exception {
        ImportFixtures.reset(jdbc);
        main = ImportFixtures.newAccount(jdbc, "Main");
        load(main, "march.csv", LEDGER);
        load(ImportFixtures.newAccount(jdbc, "Savings"), "savings.csv",
                "Date,Description,Amount,Currency\n2026-03-12,TRANSFER DIN CONT CURENT,1000.00,RON\n");
        family = mark(Code.FAMILY).id();
    }

    void load(long account, String name, String csv) throws Exception {
        uploads.importOne(name, csv.replace("\n", "\r\n").getBytes(StandardCharsets.UTF_8), Optional.of(account), Optional.empty());
    }

    List<Mark> marks() {
        return List.of(http.getForObject("/api/marks", Mark[].class));
    }

    Mark mark(Code code) {
        return marks().stream().filter(m -> m.code() == code).findFirst().orElseThrow();
    }

    List<TransactionView> list(String query) {
        return http.getForObject("/api/transactions?" + query, TransactionList.class).items();
    }

    long tx(long amountMinor) {
        return jdbc.queryForObject("SELECT id FROM transaction WHERE account_id = ? AND amount_minor = ? ORDER BY id LIMIT 1",
                Long.class, main, amountMinor);
    }

    Long shown(long id) {
        return list("month=2026-03").stream().filter(t -> t.id() == id).findFirst().orElseThrow().markId();
    }

    HttpStatusCode put(long id, Long markId, boolean all) {
        return http.exchange("/api/transactions/" + id + "/mark", HttpMethod.PUT, body(markId, all), String.class).getStatusCode();
    }

    MarkChange set(long id, Long markId, boolean all) {
        var r = http.exchange("/api/transactions/" + id + "/mark", HttpMethod.PUT, body(markId, all), MarkChange.class);
        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.OK);
        return r.getBody();
    }

    HttpEntity<Map<String, Object>> body(Long markId, boolean all) {
        var body = new HashMap<String, Object>();
        body.put("markId", markId);
        body.put("applyToMerchant", all);
        return new HttpEntity<>(body);
    }

    Mark create(String name) {
        return http.postForObject("/api/marks", Map.of("name", name, "color", "GREEN", "icon", "STAR"), Mark.class);
    }

    @Test
    void theAppsOwnMarksArePredefined() {
        assertThat(marks()).extracting(Mark::code).containsExactly(Code.RECURRING, Code.OWN_TRANSFER, Code.FAMILY);
        assertThat(marks()).extracting(Mark::automatic).containsExactly(true, true, false);
        assertThat(shown(tx(-100_000))).isEqualTo(mark(Code.OWN_TRANSFER).id());
        assertThat(shown(tx(-20_000))).isNull();
    }

    @Test
    void markAllSimilarCoversPastAndFuture() throws Exception {
        assertThat(http.getForObject("/api/transactions/" + tx(-20_000) + "/mark", TransactionMarks.class))
                .isEqualTo(new TransactionMarks(new MarkChoice(false, null, null), 3));

        assertThat(set(tx(-20_000), family, true).transaction().markId()).isEqualTo(family);

        assertThat(shown(tx(-5_000))).isEqualTo(family);
        assertThat(shown(tx(3_000))).as("money from them too").isEqualTo(family);
        assertThat(shown(tx(-10_000))).as("not Lidl").isNull();
        // The next statement overlaps this one and has a new row of theirs.
        load(main, "more.csv", LEDGER + "2026-03-20,ANA IONESCU,-70.00,RON\n");
        assertThat(shown(tx(-7_000))).isEqualTo(family);
        assertThat(list("month=2026-03&mark=" + family)).extracting(TransactionView::amountMinor)
                .containsExactlyInAnyOrder(-20_000L, -5_000L, 3_000L, -7_000L);
        assertThat(mark(Code.FAMILY).merchants()).extracting(MarkedMerchant::name).containsExactly("Ana Ionescu");
    }

    @Test
    void oneTransactionCanDifferFromTheRest() {
        var gift = create("Gifts");
        set(tx(-20_000), family, true);
        set(tx(-5_000), gift.id(), false);
        set(tx(3_000), null, false);
        assertThat(shown(tx(-20_000))).isEqualTo(family);
        assertThat(shown(tx(-5_000))).isEqualTo(gift.id());
        assertThat(shown(tx(3_000))).as("this one has none").isNull();

        // Marking all again leaves the other single answers alone; the one it was asked on follows.
        set(tx(-5_000), family, true);
        assertThat(shown(tx(-5_000))).isEqualTo(family);
        assertThat(shown(tx(3_000))).isNull();
    }

    @Test
    void undoPutsBackExactlyWhatWasThere() {
        var gift = create("Gifts");
        long id = tx(-20_000);
        set(id, gift.id(), false);
        var before = set(id, family, true).before();
        assertThat(before).isEqualTo(new MarkChoice(true, gift.id(), null));

        var undone = http.postForObject("/api/transactions/" + id + "/mark/undo", before, TransactionView.class);

        assertThat(undone.markId()).isEqualTo(gift.id());
        assertThat(shown(tx(-5_000))).isNull();
    }

    @Test
    void anOwnTransferKeepsItsMarkUnlessTheUserMarksThatOne() {
        long transfer = tx(-100_000);
        set(transfer, family, true);
        assertThat(shown(transfer)).isEqualTo(mark(Code.OWN_TRANSFER).id());
        set(transfer, family, false);
        assertThat(shown(transfer)).isEqualTo(family);
    }

    @Test
    void marksSurviveRecategorizingAndTheirPendingRowPosting() throws Exception {
        var gift = create("Gifts");
        set(tx(-20_000), family, true);
        set(tx(-5_000), gift.id(), false);
        categories.setCategory(tx(-20_000), jdbc.queryForObject("SELECT id FROM category WHERE code = 'OTHER'", Long.class), true);
        load(main, "march.csv", LEDGER);
        assertThat(shown(tx(-20_000))).isEqualTo(family);
        assertThat(shown(tx(-5_000))).isEqualTo(gift.id());

        // The marked reservation is replaced by the posted row, which is another transaction.
        long pending = tx(-5_000);
        load(main, "posted.csv", "Date,Description,Amount,Currency\n2026-03-06,ANA IONESCU,-51.00,RON\n");
        jdbc.update("UPDATE transaction SET status = 'PENDING', superseded_by = ?, superseded_source = 'USER' WHERE id = ?", tx(-5_100), pending);
        assertThat(shown(tx(-5_100))).isEqualTo(gift.id());
        // Its answer can be changed, and the reservation's does not come back.
        set(tx(-5_100), family, true);
        assertThat(shown(tx(-5_100))).isEqualTo(family);
    }

    @Test
    void aMarkFollowsAMerchantThatIsRenamedByAnAlias() {
        set(tx(-20_000), family, true);
        var alias = http.postForEntity("/api/merchants/aliases",
                Map.of("matchType", "EXACT", "pattern", "ANA IONESCU", "merchantKey", "ANA"), String.class);
        assertThat(alias.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(jdbc.queryForObject("SELECT m.key FROM transaction t JOIN merchant m ON m.id = t.merchant_id WHERE t.id = ?",
                String.class, tx(-20_000))).isEqualTo("ANA");
        assertThat(shown(tx(-20_000))).isEqualTo(family);

        // Moved into a merchant that has its own mark: that one stays.
        var shop = create("Food");
        set(tx(-10_000), shop.id(), true);
        http.postForEntity("/api/merchants/aliases", Map.of("matchType", "EXACT", "pattern", "ANA IONESCU", "merchantKey", "LIDL"),
                String.class);
        assertThat(shown(tx(-20_000))).isEqualTo(shop.id());
    }

    @Test
    void markingChangesNoFigureAndHasItsOwnLine() {
        var home = http.getForObject("/api/insights/month?month=2026-03", MonthSummary.class);
        var before = http.getForObject("/api/calendar/stats?" + MARCH, PeriodStats.class);
        assertThat(before.marks()).as("own transfers have their own figures").isEmpty();

        set(tx(-20_000), family, true);

        assertThat(http.getForObject("/api/insights/month?month=2026-03", MonthSummary.class)).isEqualTo(home);
        var after = http.getForObject("/api/calendar/stats?" + MARCH, PeriodStats.class);
        assertThat(after.marks()).containsExactly(new PeriodMark(family, 25_000, 3_000));
        assertThat(after.spentMinor()).isEqualTo(before.spentMinor());
        assertThat(after.incomeMinor()).isEqualTo(before.incomeMinor());
        assertThat(after.transfersOutMinor()).isEqualTo(100_000);
        assertThat(http.getForObject("/api/transactions?" + MARCH + "&direction=OUT&mark=" + family, TransactionList.class).totalMinor())
                .isEqualTo(-25_000);
        assertThat(http.getForObject("/api/transactions?" + MARCH + "&direction=IN&mark=" + family, TransactionList.class).totalMinor())
                .isEqualTo(3_000);
    }

    @Test
    void editingAndDeletingMarks() {
        var gift = create("  Gifts ");
        assertThat(gift.name()).isEqualTo("Gifts");
        set(tx(-20_000), gift.id(), true);
        set(tx(-10_000), gift.id(), false);
        var edited = http.exchange("/api/marks/" + gift.id(), HttpMethod.PUT,
                new HttpEntity<>(Map.of("name", "Presents", "color", "RED", "icon", "GIFT")), Mark.class).getBody();
        assertThat(edited.name()).isEqualTo("Presents");
        assertThat(edited.singles()).isEqualTo(1);
        assertThat(edited.merchants()).hasSize(1);

        long ana = edited.merchants().getFirst().merchantId();
        assertThat(delete("/api/merchants/" + ana + "/mark")).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(shown(tx(-20_000))).isNull();

        assertThat(delete("/api/marks/" + gift.id())).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(shown(tx(-10_000))).isNull();
        assertThat(list("month=2026-03")).as("only the mark is gone").hasSize(6);
        assertThat(delete("/api/marks/" + family)).as("predefined").isEqualTo(HttpStatus.BAD_REQUEST);
    }

    HttpStatusCode delete(String path) {
        return http.exchange(path, HttpMethod.DELETE, HttpEntity.EMPTY, String.class).getStatusCode();
    }

    @Test
    void badRequests() {
        assertThat(put(tx(-20_000), mark(Code.RECURRING).id(), true)).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(put(tx(-20_000), mark(Code.OWN_TRANSFER).id(), false)).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(put(tx(-20_000), 424_242L, false)).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(put(424_242, family, false)).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(style("", "RED", "GIFT")).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(style("x".repeat(41), "RED", "GIFT")).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(style("Pets", "PINK", "PET")).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(style("FAMILY", "RED", "GIFT")).as("the name is taken").isEqualTo(HttpStatus.CONFLICT);
        assertThat(marks()).hasSize(3);
    }

    HttpStatusCode style(String name, String color, String icon) {
        return http.postForEntity("/api/marks", Map.of("name", name, "color", color, "icon", icon), String.class).getStatusCode();
    }
}
