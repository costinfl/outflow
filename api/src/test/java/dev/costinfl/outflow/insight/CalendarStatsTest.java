package dev.costinfl.outflow.insight;

import static org.assertj.core.api.Assertions.assertThat;

import dev.costinfl.outflow.TestcontainersConfiguration;
import dev.costinfl.outflow.ingest.ImportFixtures;
import dev.costinfl.outflow.ingest.UploadService;
import dev.costinfl.outflow.recurring.RecurringFixtures;
import dev.costinfl.outflow.recurring.SubscriptionService;
import dev.costinfl.outflow.recurring.Subscription.Edits;
import dev.costinfl.outflow.txn.TransactionController.TransactionList;
import dev.costinfl.outflow.txn.TransactionView;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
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

/**
 * CP8.2: pay days and the statistics of a run of days. Main holds the seeded recurring ledger (January–July 2026); the
 * rest by hand: a savings account that received February's and March's 1,000 transfers, and on Card a 300.00 dinner of
 * 26 February split three ways, of which 100.00 came back on 5 March, and Lidl 80.00 on 9 March and 70.00 on the 10th.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
class CalendarStatsTest {

    @Autowired UploadService uploads;
    @Autowired SubscriptionService subscriptions;
    @Autowired TestRestTemplate http;
    @Autowired JdbcTemplate jdbc;

    long main, savings, card, euro;

    @BeforeEach
    void setUp() throws Exception {
        ImportFixtures.reset(jdbc);
        main = ImportFixtures.newAccount(jdbc, "Main");
        savings = ImportFixtures.newAccount(jdbc, "Savings");
        card = ImportFixtures.newAccount(jdbc, "Card");
        euro = ImportFixtures.newAccount(jdbc, "Euro");
        jdbc.update("UPDATE account SET currency = 'EUR' WHERE id = ?", euro);
        load(main, RecurringFixtures.LEDGER);
        load(savings, """
                Date,Description,Amount,Currency
                2026-02-02,TRANSFER DIN CONT CURENT,1000.00,RON
                2026-03-02,TRANSFER DIN CONT CURENT,1000.00,RON
                """);
        load(card, """
                Date,Description,Amount,Currency
                2026-02-26,CUMPARARE POS LA MAMA RESTAURANT,-300.00,RON
                2026-03-05,INCASARE DAN POPA,100.00,RON
                2026-03-09,CUMPARARE POS LIDL,-80.00,RON
                2026-03-10,CUMPARARE POS LIDL,-70.00,RON
                """);
        load(euro, """
                Date,Description,Amount,Currency
                2026-03-03,CUMPARARE POS LIDL,-12.00,EUR
                """);
        long dinner = id("LA MAMA");
        var split = http.exchange("/api/transactions/" + dinner + "/split", HttpMethod.PUT, new HttpEntity<>(
                Map.of("mode", "EQUAL", "people", List.of(Map.of("name", "Dan"), Map.of("name", "Ana")))), String.class);
        assertThat(split.getStatusCode()).isEqualTo(HttpStatus.OK);
        long dan = jdbc.queryForObject("SELECT id FROM expense_split_person WHERE name = 'Dan'", Long.class);
        var settled = http.postForEntity("/api/splits/settlements",
                Map.of("splitPersonId", dan, "transactionId", id("DAN POPA"), "amountMinor", 10_000), String.class);
        assertThat(settled.getStatusCode().is2xxSuccessful()).isTrue();
        // The salary and Netflix are confirmed; every other recurring payment stays a proposal.
        for (var s : subscriptions.list()) {
            if (s.name().equals("Netflix") || s.name().startsWith("Salariu")) {
                subscriptions.confirm(s.id(), Edits.NONE);
            }
        }
    }

    void load(long account, String csv) throws Exception {
        uploads.importOne("f" + account + ".csv", csv.replace("\n", "\r\n").getBytes(StandardCharsets.UTF_8),
                Optional.of(account), Optional.empty());
    }

    long id(String text) {
        return jdbc.queryForObject("SELECT id FROM transaction WHERE description_raw LIKE ?", Long.class, "%" + text + "%");
    }

    PeriodStats stats(String query) {
        var r = http.getForEntity("/api/calendar/stats?" + query, PeriodStats.class);
        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.OK);
        return r.getBody();
    }

    TransactionList list(String query) {
        var r = http.getForEntity("/api/transactions?" + query, TransactionList.class);
        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.OK);
        return r.getBody();
    }

    CalendarOverview calendar(String query) {
        return http.getForObject("/api/calendar" + query, CalendarOverview.class);
    }

    ResponseEntity<String> setPayDays(String days) {
        var headers = new org.springframework.http.HttpHeaders();
        headers.setContentType(org.springframework.http.MediaType.APPLICATION_JSON);
        return http.exchange("/api/calendar/pay-days", HttpMethod.PUT, new HttpEntity<>("{\"days\":" + days + "}", headers),
                String.class);
    }

    @Test
    void everyFigureEqualsTheListItOpens() {
        var ranges = List.of("from=2026-02-25&to=2026-03-09", "from=2026-03-10&to=2026-03-24", "from=2026-01-01&to=2026-07-31",
                "from=2026-03-02&to=2026-03-02");
        var filters = List.of("", "&accounts=" + main, "&accounts=" + savings, "&accounts=" + card + "&accounts=" + savings,
                "&currency=EUR");
        for (String range : ranges) {
            for (String filter : filters) {
                String q = range + filter;
                var s = stats(q);
                assertThat(s.spentMinor()).as("spent " + q).isEqualTo(list(q + "&scope=SPEND").totalMinor());
                assertThat(s.incomeMinor()).as("income " + q).isEqualTo(list(q + "&scope=INCOME").totalMinor());
                assertThat(s.leftMinor()).isEqualTo(s.incomeMinor() - s.spentMinor());
                assertThat(s.unidentifiedInMinor()).as("unidentified " + q)
                        .isEqualTo(list(q + "&uncategorized=true&direction=IN").totalMinor());
                assertThat(s.recurringMinor()).as("recurring " + q)
                        .isEqualTo(list(q + "&scope=SPEND&recurring=true").totalMinor());
                assertThat(s.variableMinor()).as("variable " + q)
                        .isEqualTo(list(q + "&scope=SPEND&recurring=false").totalMinor());
                assertThat(s.transfersOutMinor()).as("moved out " + q)
                        .isEqualTo(-list(q + "&transfers=true&direction=OUT").totalMinor());
                assertThat(s.transfersInMinor()).as("moved in " + q)
                        .isEqualTo(list(q + "&transfers=true&direction=IN").totalMinor());
                for (var c : s.categories()) {
                    var rows = list(q + "&scope=SPEND&" + (c.categoryId() == null ? "uncategorized=true" : "category=" + c.categoryId()));
                    assertThat(rows.totalMinor()).as(c.name() + " " + q).isEqualTo(c.spentMinor());
                }
                assertThat(s.rest().stream().mapToLong(PeriodStats.PeriodCategory::spentMinor).sum()).isEqualTo(s.restMinor());
                assertThat(s.rest()).hasSize(s.restCount());
                assertThat(s.categories().stream().mapToLong(PeriodStats.PeriodCategory::spentMinor).sum() + s.restMinor())
                        .as("categories add up " + q).isEqualTo(s.spentMinor());
            }
        }
    }

    @Test
    void aPayPeriodByHand() {
        // Card, 25 Feb – 9 Mar: my third of the dinner (100.00) and Lidl 80.00; the 100.00 paid back is not income.
        var first = stats("from=2026-02-25&to=2026-03-09&accounts=" + card);
        assertThat(first.spentMinor()).isEqualTo(18_000);
        assertThat(first.incomeMinor()).isZero();
        assertThat(first.leftMinor()).isEqualTo(-18_000);
        assertThat(first.unidentifiedInMinor()).as("paid back: nothing left to identify").isZero();
        // The day after belongs to the next period only.
        assertThat(stats("from=2026-03-10&to=2026-03-24&accounts=" + card).spentMinor()).isEqualTo(7_000);
        // February's salary is in the period it opens, and March's transfer moved without being spent.
        var all = stats("from=2026-02-25&to=2026-03-09");
        assertThat(all.incomeMinor()).isEqualTo(500_000);
        assertThat(all.transfersOutMinor()).isEqualTo(100_000);
        assertThat(all.transfersInMinor()).isEqualTo(100_000);
    }

    @Test
    void moneyInWithoutACategoryIsShownApartFromIncome() throws Exception {
        load(card, "Date,Description,Amount,Currency\n2026-03-20,INCASARE ZZ INFLOW,30.00,RON\n");
        var s = stats("from=2026-03-10&to=2026-03-24&accounts=" + card);
        assertThat(s.unidentifiedInMinor()).isEqualTo(3_000);
        assertThat(s.incomeMinor()).isZero();
        assertThat(s.leftMinor()).isEqualTo(-7_000);
    }

    @Test
    void aWholeMonthEqualsHome() {
        var home = http.getForObject("/api/insights/month?month=2026-03", MonthSummary.class);
        var s = stats("from=2026-03-01&to=2026-03-31");
        assertThat(s.spentMinor()).isEqualTo(home.spentMinor()).isPositive();
        assertThat(s.incomeMinor()).isEqualTo(home.incomeMinor());
        assertThat(s.categories().getFirst().spentMinor()).isEqualTo(home.categories().getFirst().spentMinor());
    }

    @Test
    void transferAndDirectionFilters() {
        var moved = list("from=2026-03-01&to=2026-03-09&transfers=true");
        assertThat(moved.items()).extracting(TransactionView::amountMinor).containsExactlyInAnyOrder(-100_000L, 100_000L);
        assertThat(list("from=2026-03-01&to=2026-03-31&direction=IN").items())
                .isNotEmpty().allSatisfy(t -> assertThat(t.amountMinor()).isPositive());
        assertThat(http.getForEntity("/api/transactions?month=2026-03&direction=UP", String.class).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void payDaysAreSuggestedFromConfirmedIncomeButOnlyTheUserSetsThem() {
        var before = calendar("");
        assertThat(before.payDays()).isEmpty();
        assertThat(before.suggestedPayDays()).as("the salary's day").containsExactly(25);

        assertThat(setPayDays("[25,10,25]").getStatusCode()).isEqualTo(HttpStatus.OK);
        var after = calendar("");
        assertThat(after.payDays()).containsExactly(10, 25);
        assertThat(after.suggestedPayDays()).isEmpty();

        subscriptions.refreshNow();
        assertThat(calendar("").payDays()).as("recomputing keeps them").containsExactly(10, 25);

        assertThat(setPayDays("[]").getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(calendar("").payDays()).isEmpty();
    }

    @Test
    void interestIsNobodysPayDay() throws Exception {
        load(savings, """
                Date,Description,Amount,Currency
                2026-01-31,ACTUALIZARE SALARIU DOBANDA,10.00,RON
                2026-02-28,ACTUALIZARE SALARIU DOBANDA,11.00,RON
                2026-03-31,ACTUALIZARE SALARIU DOBANDA,10.50,RON
                2026-04-30,ACTUALIZARE SALARIU DOBANDA,10.80,RON
                """);
        for (var s : subscriptions.list()) {
            // The salary too: the ledger has none after April, so the import above ended it.
            if (s.accountId() == savings || s.name().startsWith("Salariu")) subscriptions.confirm(s.id(), Edits.NONE);
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM subscription WHERE account_id = ? AND direction = 'IN' AND state = 'CONFIRMED' AND cadence = 'MONTHLY'",
                Integer.class, savings)).as("the interest is confirmed monthly income").isEqualTo(1);
        assertThat(calendar("").suggestedPayDays()).as("only the salary's day").containsExactly(25);
    }

    @Test
    void invalidPayDaysChangeNothing() {
        setPayDays("[10]");
        for (String bad : List.of("[0]", "[32]", "[5,-1]", "[null]", "null")) {
            assertThat(setPayDays(bad).getStatusCode()).as(bad).isEqualTo(HttpStatus.BAD_REQUEST);
        }
        assertThat(calendar("").payDays()).containsExactly(10);
    }

    @Test
    void theCalendarReachesFromTheFirstToTheLastTransactionOfTheAccounts() {
        var c = calendar("?accounts=" + card);
        assertThat(c.firstDay()).isEqualTo(LocalDate.of(2026, 2, 26));
        assertThat(c.lastDay()).isEqualTo(LocalDate.of(2026, 3, 10));
        assertThat(calendar("").currencies()).containsExactly("RON", "EUR");
        assertThat(calendar("?currency=EUR").lastDay()).isEqualTo(LocalDate.of(2026, 3, 3));
        ImportFixtures.reset(jdbc);
        assertThat(calendar("").firstDay()).isNull();
    }

    @Test
    void statsNeedAValidRange() {
        for (String query : List.of("", "from=2026-03-01", "from=2026-03-02&to=2026-03-01", "from=2025-01-01&to=2026-01-02")) {
            assertThat(http.getForEntity("/api/calendar/stats?" + query, String.class).getStatusCode()).as(query)
                    .isEqualTo(HttpStatus.BAD_REQUEST);
        }
    }
}
