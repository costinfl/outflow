package dev.costinfl.outflow.insight;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import dev.costinfl.outflow.TestcontainersConfiguration;
import dev.costinfl.outflow.ingest.ImportFixtures;
import dev.costinfl.outflow.ingest.UploadService;
import dev.costinfl.outflow.insight.MonthSummary.SavedMonth;
import dev.costinfl.outflow.recurring.Candidate.AmountKind;
import dev.costinfl.outflow.recurring.ExpectedCharges.ExpectedCharge;
import dev.costinfl.outflow.recurring.RecurringOverview;
import dev.costinfl.outflow.recurring.Subscription.Edits;
import dev.costinfl.outflow.recurring.SubscriptionService;
import dev.costinfl.outflow.review.ReviewCard.Inbox;
import dev.costinfl.outflow.review.ReviewCard.Kind;
import dev.costinfl.outflow.txn.TransactionController.TransactionList;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * CP9.3, by hand: Main moves 1,000.00 to Savings on the 10th of January to April; in April 300.00 came back on the 20th and
 * Round Up took 4.00. Savings earned 12.00 interest in April and paid 50.00 to a shop. Today is 28 April 2026.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import({TestcontainersConfiguration.class, SavingsViewTest.FixedClock.class})
class SavingsViewTest {

    @TestConfiguration
    static class FixedClock {
        @Bean
        @Primary
        Clock fixedClock() {
            return Clock.fixed(LocalDate.of(2026, 4, 28).atStartOfDay(ZoneOffset.UTC).toInstant(), ZoneOffset.UTC);
        }
    }

    static final String HEADER = "Date,Description,Amount,Currency\n";
    static final String MAIN = HEADER + """
            2026-01-10,TRANSFER HOME BANK ION,-1000.00,RON
            2026-02-10,TRANSFER HOME BANK ION,-1000.00,RON
            2026-03-10,TRANSFER HOME BANK ION,-1000.00,RON
            2026-04-10,TRANSFER HOME BANK ION,-1000.00,RON
            2026-04-20,INCASARE ION,300.00,RON
            2026-04-21,TRANZACTIE ROUND UP,-4.00,RON
            2026-04-22,CUMPARARE POS LIDL,-96.00,RON
            2026-04-27,CUMPARARE POS LIDL,-10.00,RON
            """;
    static final String SAVINGS = HEADER + """
            2026-01-10,INCASARE ION,1000.00,RON
            2026-02-10,INCASARE ION,1000.00,RON
            2026-03-10,INCASARE ION,1000.00,RON
            2026-04-10,INCASARE ION,1000.00,RON
            2026-04-20,TRANSFER HOME BANK ION,-300.00,RON
            2026-04-25,DOBANDA AFERENTA DEPOZITULUI,12.00,RON
            2026-04-26,CUMPARARE POS KAUFLAND,-50.00,RON
            """;

    @Autowired UploadService uploads;
    @Autowired SubscriptionService subscriptions;
    @Autowired TestRestTemplate http;
    @Autowired JdbcTemplate jdbc;

    long main, savings;

    @BeforeEach
    void setUp() {
        ImportFixtures.reset(jdbc);
        main = ImportFixtures.newAccount(jdbc, "Main");
        savings = ImportFixtures.newAccount(jdbc, "Savings");
        jdbc.update("UPDATE account SET kind = 'SAVINGS' WHERE id = ?", savings);
    }

    void load(long account, String csv) throws Exception {
        uploads.importOne("a" + account + csv.hashCode() + ".csv", csv.replace("\n", "\r\n").getBytes(StandardCharsets.UTF_8),
                Optional.of(account), Optional.empty());
    }

    void loadBoth() throws Exception {
        load(main, MAIN);
        load(savings, SAVINGS);
    }

    MonthSummary april(String query) {
        return http.getForObject("/api/insights/month?month=2026-04" + query, MonthSummary.class);
    }

    long list(String query) {
        return http.getForObject("/api/transactions?month=2026-04&savings=true" + query, TransactionList.class).totalMinor();
    }

    List<ExpectedCharge> expected(String query) {
        return List.of(http.getForObject("/api/calendar/expected" + query, ExpectedCharge[].class));
    }

    RecurringOverview recurring() {
        return http.getForObject("/api/subscriptions", RecurringOverview.class);
    }

    @Test
    void theSavingsAccountShowsWhatArrivedAndWhatWasTakenBack() throws Exception {
        loadBoth();
        String only = "&accounts=" + savings;
        var s = april(only);

        assertThat(s.saved().onlySavings()).isTrue();
        assertThat(s.saved().putMinor()).isEqualTo(100_000).isEqualTo(list(only + "&direction=IN"));
        assertThat(s.saved().takenMinor()).isEqualTo(30_000).isEqualTo(-list(only + "&direction=OUT"));
        assertThat(s.saved().netMinor()).isEqualTo(70_000).isEqualTo(list(only));
        assertThat(s.incomeMinor()).as("interest").isEqualTo(1_200);
        assertThat(s.spentMinor()).as("the shop, not the transfer").isEqualTo(5_000);
        assertThat(s.saved().months()).extracting(SavedMonth::month, SavedMonth::netMinor).containsExactly(
                tuple("2026-01", 100_000L), tuple("2026-02", 100_000L), tuple("2026-03", 100_000L), tuple("2026-04", 70_000L));
    }

    @Test
    void withTheOtherAccountsATransferCountsOnceAndRoundUpToo() throws Exception {
        loadBoth();
        for (String q : List.of("", "&accounts=" + main, "&accounts=" + main + "&accounts=" + savings)) {
            var s = april(q);
            assertThat(s.saved().onlySavings()).as(q).isFalse();
            assertThat(s.saved().putMinor()).as(q).isEqualTo(100_400).isEqualTo(-list(q + "&direction=OUT"));
            assertThat(s.saved().takenMinor()).as(q).isEqualTo(30_000).isEqualTo(list(q + "&direction=IN"));
            assertThat(s.saved().netMinor()).as(q).isEqualTo(70_400);
        }
        var months = april("&months=3").saved();
        assertThat(months.putMinor()).as("three months").isEqualTo(300_400).isEqualTo(-list("&months=3&direction=OUT"));
    }

    @Test
    void nothingSavedIsZeros() throws Exception {
        load(main, HEADER + "2026-04-22,CUMPARARE POS LIDL,-96.00,RON\n");
        var s = april("").saved();
        assertThat(s.putMinor()).isZero();
        assertThat(s.months()).allSatisfy(m -> assertThat(m.netMinor()).isZero());
    }

    @Test
    void regularTransfersAreExpectedApartFromPayments() throws Exception {
        loadBoth();
        assertThat(expected("")).extracting(ExpectedCharge::name, e -> e.date().toString(), ExpectedCharge::amountMinor, ExpectedCharge::transfer)
                .containsExactly(tuple("Savings", "2026-05-10", -100_000L, true), tuple("Savings", "2026-06-10", -100_000L, true),
                        tuple("Savings", "2026-07-10", -100_000L, true));
        assertThat(expected("?accounts=" + main)).hasSize(3);
        // From the savings account's side the same money arrives, from Main.
        assertThat(expected("?accounts=" + savings)).hasSize(3)
                .allSatisfy(e -> assertThat(e).extracting(ExpectedCharge::name, ExpectedCharge::amountMinor).containsExactly("Main", 100_000L));
        assertThat(recurring().monthlyMinor()).as("no commitment").isZero();
    }

    @Test
    void oneOddAmountDoesNotHideARegularTransfer() throws Exception {
        load(main, MAIN.replace("2026-02-10,TRANSFER HOME BANK ION,-1000.00", "2026-02-10,TRANSFER HOME BANK ION,-850.00"));
        load(savings, SAVINGS.replace("2026-02-10,INCASARE ION,1000.00", "2026-02-10,INCASARE ION,850.00"));
        assertThat(expected("")).hasSize(3).allSatisfy(e ->
                assertThat(e).extracting(ExpectedCharge::amountMinor, ExpectedCharge::amountKind, ExpectedCharge::transfer)
                        .containsExactly(-100_000L, AmountKind.VARIABLE, true));
        // The same ones the Recurring page counts.
        assertThat(recurring().standingMonthlyMinor()).isEqualTo(100_000);
    }

    @Test
    void aConfirmedPaymentThatWasAMoveToSavingsIsNoCommitmentAnymore() throws Exception {
        load(main, MAIN); // before the savings statement: 1,000 a month to a person
        var person = subscriptions.list().stream().filter(s -> s.expectedAmountMinor() == 100_000).findFirst().orElseThrow();
        subscriptions.confirm(person.id(), Edits.NONE);
        assertThat(recurring().monthlyMinor()).isEqualTo(100_000);
        assertThat(expected("")).allSatisfy(e -> assertThat(e.transfer()).isFalse()).hasSize(3);

        load(savings, SAVINGS);

        assertThat(recurring().monthlyMinor()).isZero();
        assertThat(recurring().standingMonthlyMinor()).isEqualTo(100_000);
        assertThat(april("").committed().count()).isZero();
        assertThat(expected("")).as("once, as a transfer").hasSize(3).allSatisfy(e -> assertThat(e.transfer()).isTrue());
        assertThat(subscriptions.find(person.id()).orElseThrow().state().name()).as("the user's confirmation stays").isEqualTo("CONFIRMED");

        // The next one is a transfer from the start: never a missed payment.
        load(main, HEADER + "2026-05-10,TRANSFER HOME BANK ION,-1000.00,RON\n2026-06-28,CUMPARARE POS LIDL,-9.00,RON\n");
        subscriptions.refresh(LocalDate.of(2026, 7, 28));
        assertThat(http.getForObject("/api/review", Inbox.class).cards()).noneMatch(c -> c.kind() == Kind.MISSED_CHARGE);
        assertThat(subscriptions.find(person.id()).orElseThrow().state().name()).isEqualTo("CONFIRMED");
    }
}
