package dev.costinfl.outflow.ingest;

import static org.assertj.core.api.Assertions.assertThat;

import dev.costinfl.outflow.TestcontainersConfiguration;
import dev.costinfl.outflow.category.CategoryService;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

/** CP9.1: names and categories learned from real exports, and data imported by an older version catching up at start. */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class DerivationRefreshTest {

    @Autowired DerivationRefresh refresh;
    @Autowired UploadService uploads;
    @Autowired CategoryService categories;
    @Autowired JdbcTemplate jdbc;

    long main, savings;

    @BeforeEach
    void setUp() throws Exception {
        ImportFixtures.reset(jdbc);
        main = ImportFixtures.newAccount(jdbc, "Main");
        savings = ImportFixtures.newAccount(jdbc, "Savings");
        jdbc.update("UPDATE account SET kind = 'SAVINGS' WHERE id = ?", savings);
        load(main, """
                Date,Description,Amount,Currency
                2026-03-02,CUMPARARE POS DRM TITAN 3 C1 RO BUCURESTI,-50.00,RON
                2026-03-03,CUMPARARE POS DRM VITAN MALL C2 RO BUCURESTI,-60.00,RON
                2026-03-04,CUMPARARE POS NTP*jerryspizza RO BUCURESTI,-70.00,RON
                2026-03-05,CUMPARARE POS NTP*galantom RO BUCURESTI,-80.00,RON
                2026-03-06,CUMPARARE POS FUNDATIA TUNA,-20.00,RON
                2026-03-07,TRANZACTIE ROUND UP,-3.50,RON
                2026-03-10,TRANSFER HOME BANK ANA,-1000.00,RON
                """);
        load(savings, "Date,Description,Amount,Currency\n2026-03-10,INCASARE ANA,1000.00,RON\n");
    }

    void load(long account, String csv) throws Exception {
        uploads.importOne("a" + account + csv.hashCode() + ".csv", csv.replace("\n", "\r\n").getBytes(StandardCharsets.UTF_8),
                Optional.of(account), Optional.empty());
    }

    String shown(long account, String date) {
        return jdbc.queryForObject("""
                SELECT m.key || '/' || coalesce(c.code, '-') FROM transaction t JOIN merchant m ON m.id = t.merchant_id
                LEFT JOIN category c ON c.id = t.category_id WHERE t.account_id = ? AND t.booking_date = ?::date""",
                String.class, account, date);
    }

    @Test
    void namesOnReceiptsBecomeTheShop() {
        assertThat(shown(main, "2026-03-02")).isEqualTo("DR MAX/HEALTH");
        assertThat(shown(main, "2026-03-03")).as("another branch, the same pharmacy").isEqualTo("DR MAX/HEALTH");
        // NTP is the card processor (Netopia), not the shop.
        assertThat(shown(main, "2026-03-04")).startsWith("JERRYSPIZZA/");
        assertThat(shown(main, "2026-03-05")).startsWith("GALANTOM/");
        assertThat(shown(main, "2026-03-06")).isEqualTo("FUNDATIA TUNA/DONATIONS");
    }

    @Test
    void moneyToASavingsAccountIsSavings() {
        assertThat(shown(main, "2026-03-10")).endsWith("/SAVINGS");
        assertThat(shown(savings, "2026-03-10")).endsWith("/SAVINGS");
        assertThat(shown(main, "2026-03-07")).endsWith("/SAVINGS");
        // It follows the account's kind.
        jdbc.update("UPDATE account SET kind = 'CURRENT' WHERE id = ?", savings);
        uploads.derive();
        assertThat(shown(main, "2026-03-10")).endsWith("/TRANSFER");
    }

    @Test
    void anUpdateRecomputesOnceAndKeepsWhatTheUserDecided() {
        long byHand = jdbc.queryForObject("SELECT id FROM transaction WHERE booking_date = '2026-03-03'", Long.class);
        long other = jdbc.queryForObject("SELECT id FROM category WHERE code = 'OTHER'", Long.class);
        categories.setCategory(byHand, other, false);
        // As an older version left it: every branch and processor a shop of its own.
        jdbc.update("INSERT INTO merchant (key, display_name) VALUES ('NTP', 'Ntp')");
        jdbc.update("UPDATE transaction SET merchant_id = (SELECT id FROM merchant WHERE key = 'NTP'), category_id = NULL,"
                + " category_source = NULL, category_confidence = NULL WHERE booking_date IN ('2026-03-02', '2026-03-04')");
        jdbc.update("UPDATE derivation SET version = 0");

        assertThat(refresh.refresh()).isTrue();

        assertThat(shown(main, "2026-03-02")).isEqualTo("DR MAX/HEALTH");
        assertThat(shown(main, "2026-03-04")).startsWith("JERRYSPIZZA/");
        assertThat(shown(main, "2026-03-03")).isEqualTo("DR MAX/OTHER");
        assertThat(refresh.refresh()).as("only once per version").isFalse();
    }
}
