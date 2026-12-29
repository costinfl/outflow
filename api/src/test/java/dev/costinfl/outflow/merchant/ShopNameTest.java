package dev.costinfl.outflow.merchant;

import static org.assertj.core.api.Assertions.assertThat;

import dev.costinfl.outflow.TestcontainersConfiguration;
import dev.costinfl.outflow.ingest.ImportFixtures;
import dev.costinfl.outflow.ingest.UploadService;
import dev.costinfl.outflow.merchant.MerchantController.MerchantSummary;
import dev.costinfl.outflow.merchant.MerchantController.NewShopName;
import dev.costinfl.outflow.merchant.MerchantService.Shop;
import dev.costinfl.outflow.txn.TransactionController.TransactionList;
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
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

/** CP9.4: the user's own name for a shop. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
class ShopNameTest {

    @Autowired TestRestTemplate http;
    @Autowired UploadService uploads;
    @Autowired MerchantService merchants;
    @Autowired JdbcTemplate jdbc;

    long account;

    @BeforeEach
    void setUp() throws Exception {
        ImportFixtures.reset(jdbc);
        account = ImportFixtures.newAccount(jdbc, "Main");
        load("generic-2026-01-to-03.csv");
    }

    void load(String file) throws Exception {
        uploads.importOne(file, ImportFixtures.sample(file), Optional.of(account), Optional.empty());
    }

    long id(String key) {
        return jdbc.queryForObject("SELECT id FROM merchant WHERE key = ?", Long.class, key);
    }

    String name(String key) {
        return jdbc.queryForObject("SELECT display_name FROM merchant WHERE key = ?", String.class, key);
    }

    <T> ResponseEntity<T> rename(long id, String name, Class<T> type) {
        return http.exchange("/api/merchants/" + id + "/name", HttpMethod.PUT, new HttpEntity<>(new NewShopName(name)), type);
    }

    void alias(String type, String pattern, String key) {
        assertThat(http.postForEntity("/api/merchants/aliases", Map.of("matchType", type, "pattern", pattern, "merchantKey", key),
                String.class).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void aNewNameShowsAndIsFoundEverywhereAndCanBeUndone() {
        long id = id("STARBUCKS");
        var shop = rename(id, "  Coffee downstairs ", Shop.class).getBody();
        assertThat(shop.name()).isEqualTo("Coffee downstairs");
        assertThat(shop.statementName()).isEqualTo("Starbucks");

        for (String q : new String[] {"downstairs", "starbucks"}) {
            var found = http.getForObject("/api/transactions?month=2026-03&q=" + q, TransactionList.class);
            assertThat(found.items()).isNotEmpty().allSatisfy(t -> {
                assertThat(t.merchantName()).isEqualTo("Coffee downstairs");
                assertThat(t.merchantId()).isEqualTo(id);
                assertThat(t.merchantKey()).isEqualTo("STARBUCKS");
            });
        }

        assertThat(rename(id, null, Shop.class).getBody()).satisfies(s -> {
            assertThat(s.name()).isEqualTo("Starbucks");
            assertThat(s.statementName()).isNull();
        });
    }

    @Test
    void itSurvivesUploadsAndRecomputing() throws Exception {
        rename(id("STARBUCKS"), "Coffee", Shop.class);
        load("generic-2026-02-to-04.csv");
        merchants.reassignAll();
        assertThat(name("STARBUCKS")).isEqualTo("Coffee");
        assertThat(List.of(http.getForObject("/api/merchants", MerchantSummary[].class)))
                .filteredOn(m -> m.key().equals("STARBUCKS")).singleElement()
                .satisfies(m -> assertThat(m.transactionCount()).isEqualTo(8));
    }

    @Test
    void theNameFollowsToANewKeyButNotOntoAnotherShop() {
        rename(id("RENT PROPRIETAR"), "Our flat", Shop.class);
        alias("EXACT", "RENT PROPRIETAR", "LANDLORD");
        assertThat(name("LANDLORD")).isEqualTo("Our flat");

        rename(id("SALARIU ACME SRL"), "Work", Shop.class);
        alias("EXACT", "SALARIU ACME SRL", "LIDL");
        assertThat(name("LIDL")).as("holds Lidl's own purchases too").isEqualTo("Lidl");
    }

    @Test
    void recurringPaymentsCalledAfterTheShopFollowButNotOnesTheUserNamed() {
        var names = new HashMap<Long, String>();
        jdbc.query("SELECT id, name FROM subscription WHERE merchant_id IN (?, ?)", rs -> {
            names.put(rs.getLong(1), rs.getString(2));
        }, id("NETFLIX"), id("SPOTIFY"));
        assertThat(names.values()).contains("Netflix", "Spotify");
        jdbc.update("UPDATE subscription SET name = 'Music' WHERE merchant_id = ?", id("SPOTIFY"));

        rename(id("NETFLIX"), "Films", Shop.class);
        rename(id("SPOTIFY"), "Songs", Shop.class);

        assertThat(jdbc.queryForList("SELECT DISTINCT name FROM subscription WHERE merchant_id IN (?, ?) ORDER BY name", String.class,
                id("NETFLIX"), id("SPOTIFY"))).containsExactly("Films", "Music");
    }

    @Test
    void onlyAShopCanBeLookedUpAndByTheStatementsName() {
        rename(id("STARBUCKS"), "Where I met Ana", Shop.class);
        assertThat(http.getForObject("/api/merchants/" + id("STARBUCKS"), Shop.class).search()).startsWith("Starbucks").doesNotContain("Ana");
        for (String key : new String[] {"RENT PROPRIETAR", "SALARIU ACME SRL", "CONT ECONOMII"}) {
            assertThat(http.getForObject("/api/merchants/" + id(key), Shop.class).search()).as(key).isNull();
        }
    }

    @Test
    void unusableRequestsAreRefused() {
        assertThat(rename(id("LIDL"), "x".repeat(61), String.class).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(rename(999_999, "x", String.class).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        long counterpart = jdbc.queryForObject("""
                INSERT INTO counterpart (household_id, iban_hash, iban_masked) VALUES (1, decode(repeat('ab', 32), 'hex'), 'RO49 •••• 0000')
                RETURNING id""", Long.class);
        long accountMerchant = jdbc.queryForObject("INSERT INTO merchant (key, display_name, counterpart_id) VALUES ('ACCOUNT X', 'X', ?) RETURNING id",
                Long.class, counterpart);
        assertThat(rename(accountMerchant, "x", String.class).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(http.getForObject("/api/merchants/" + accountMerchant, Shop.class).renamable()).isFalse();
    }
}
