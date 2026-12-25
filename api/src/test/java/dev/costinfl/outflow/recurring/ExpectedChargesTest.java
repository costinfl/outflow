package dev.costinfl.outflow.recurring;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import dev.costinfl.outflow.TestcontainersConfiguration;
import dev.costinfl.outflow.ingest.ImportFixtures;
import dev.costinfl.outflow.ingest.UploadService;
import dev.costinfl.outflow.insight.MonthSummary;
import dev.costinfl.outflow.insight.PeriodStats;
import dev.costinfl.outflow.recurring.Candidate.AmountKind;
import dev.costinfl.outflow.recurring.ExpectedCharges.ExpectedCharge;
import dev.costinfl.outflow.recurring.Subscription.Edits;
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
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;

/** CP8.4: what is expected after the last statement. The seeded ledger's last row is Netflix, 15 July 2026. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import({TestcontainersConfiguration.class, ExpectedChargesTest.FixedClock.class})
class ExpectedChargesTest {

    static final LocalDate TODAY = LocalDate.of(2026, 7, 20);

    @TestConfiguration
    static class FixedClock {
        @Bean
        @Primary
        Clock fixedClock() {
            return Clock.fixed(TODAY.atStartOfDay(ZoneOffset.UTC).toInstant(), ZoneOffset.UTC);
        }
    }

    @Autowired UploadService uploads;
    @Autowired SubscriptionService subscriptions;
    @Autowired TestRestTemplate http;
    @Autowired JdbcTemplate jdbc;

    long account;

    @BeforeEach
    void setUp() throws Exception {
        ImportFixtures.reset(jdbc);
        account = ImportFixtures.newAccount(jdbc, "Main");
        load(RecurringFixtures.LEDGER);
    }

    void load(String csv) throws Exception {
        uploads.importOne("l" + csv.hashCode() + ".csv", csv.replace("\n", "\r\n").getBytes(StandardCharsets.UTF_8),
                Optional.of(account), Optional.empty());
    }

    long of(String merchantKey) {
        return jdbc.queryForObject("SELECT s.id FROM subscription s JOIN merchant m ON m.id = s.merchant_id WHERE m.key = ?",
                Long.class, merchantKey);
    }

    long confirm(String merchantKey) {
        long id = of(merchantKey);
        subscriptions.confirm(id, Edits.NONE);
        return id;
    }

    List<ExpectedCharge> expected(String query) {
        return List.of(http.getForObject("/api/calendar/expected" + query, ExpectedCharge[].class));
    }

    /** One stored payment with this schedule, the only confirmed one. */
    List<LocalDate> datesOf(Cadence cadence, Integer month, Integer day, String next) {
        jdbc.update("UPDATE subscription SET state = 'PROPOSED'");
        jdbc.update("""
                UPDATE subscription SET state = 'CONFIRMED', cadence = ?, anchor_month = ?, anchor_day = ?,
                    next_expected_date = ?::date WHERE id = ?""", cadence.name(), month, day, next, of("NETFLIX"));
        return expected("").stream().map(ExpectedCharge::date).toList();
    }

    static LocalDate[] dates(String... iso) {
        return java.util.Arrays.stream(iso).map(LocalDate::parse).toArray(LocalDate[]::new);
    }

    @Test
    void confirmedPaymentsUpToThreeMonthsAfterTheLastTransaction() {
        assertThat(expected("")).as("proposals are guesses").isEmpty();
        confirm("NETFLIX");
        confirm("ENEL");
        assertThat(expected("")).extracting(ExpectedCharge::name, e -> e.date().toString(), ExpectedCharge::amountKind).containsExactly(
                tuple("Enel", "2026-08-08", AmountKind.VARIABLE), tuple("Netflix", "2026-08-15", AmountKind.FIXED),
                tuple("Enel", "2026-09-08", AmountKind.VARIABLE), tuple("Netflix", "2026-09-15", AmountKind.FIXED),
                tuple("Enel", "2026-10-08", AmountKind.VARIABLE), tuple("Netflix", "2026-10-15", AmountKind.FIXED));
        assertThat(expected("").get(1).amountMinor()).isEqualTo(-4_999);
    }

    @Test
    void nothingIsExpectedOnDaysTheStatementsCover() {
        // Enel was due on 8 July, which the statements cover: whether it came is known, so July's is not "expected".
        confirm("ENEL");
        assertThat(expected("")).allSatisfy(e -> assertThat(e.date()).isAfter("2026-07-15"));
    }

    @Test
    void everyCadenceStepsByItsOwnAnchor() {
        assertThat(datesOf(Cadence.WEEKLY, null, 3, "2026-07-22")).hasSize(13)
                .startsWith(dates("2026-07-22", "2026-07-29")).endsWith(LocalDate.parse("2026-10-14"));
        assertThat(datesOf(Cadence.BIWEEKLY, 1, 3, new RecurrenceDetector.Anchor(Cadence.BIWEEKLY, 1, 3)
                .nextDue(LocalDate.parse("2026-07-15")).toString())).hasSizeBetween(6, 7)
                .allSatisfy(d -> assertThat(d.getDayOfWeek().getValue()).isEqualTo(3));
        assertThat(datesOf(Cadence.MONTHLY, null, 31, "2026-07-31")).as("the 31st is clamped, and comes back")
                .containsExactly(dates("2026-07-31", "2026-08-31", "2026-09-30"));
        assertThat(datesOf(Cadence.QUARTERLY, 2, 20, "2026-08-20")).containsExactly(dates("2026-08-20"));
        assertThat(datesOf(Cadence.YEARLY, 9, 1, "2026-09-01")).containsExactly(dates("2026-09-01"));
        assertThat(datesOf(Cadence.YEARLY, 12, 1, "2026-12-01")).as("beyond three months").isEmpty();
        assertThat(datesOf(Cadence.DAILY, null, null, "2026-07-16")).hasSize(92);
    }

    @Test
    void incomeIsExpectedAsMoneyIn() throws Exception {
        load("""
                Date,Description,Amount,Currency
                2026-05-25,INCASARE SALARIU ACME SRL,5000.00,RON
                2026-06-25,INCASARE SALARIU ACME SRL,5000.00,RON
                """);
        confirm("SALARIU ACME SRL");
        assertThat(expected("")).extracting(e -> e.date().toString(), ExpectedCharge::amountMinor)
                .containsExactly(tuple("2026-07-25", 500_000L), tuple("2026-08-25", 500_000L), tuple("2026-09-25", 500_000L));
    }

    @Test
    void judgedByTheStatementsNotByToday() {
        long netflix = confirm("NETFLIX");
        // Half a year without uploading: the statements never showed a missed charge.
        subscriptions.refresh(LocalDate.of(2027, 1, 20));
        assertThat(expected("")).hasSize(3);
        // Ended by today's date before CP8.5, and nothing uploaded or edited since: still expected.
        jdbc.update("UPDATE subscription SET state = 'ENDED', ended_by = 'SYSTEM' WHERE id = ?", netflix);
        assertThat(expected("")).hasSize(3);
        // What the user ended stays ended.
        jdbc.update("UPDATE subscription SET ended_by = 'USER' WHERE id = ?", netflix);
        assertThat(expected("")).isEmpty();
    }

    @Test
    void aPaymentThatStoppedWithinTheStatementsIsNotExpected() throws Exception {
        confirm("NETFLIX");
        load("Date,Description,Amount,Currency\n2026-08-30,CUMPARARE POS LIDL,-10.00,RON\n");
        assertThat(expected("")).as("one missed date may be late").isNotEmpty();
        load("Date,Description,Amount,Currency\n2026-09-30,CUMPARARE POS LIDL,-11.00,RON\n");
        assertThat(expected("")).as("two missed dates").isEmpty();
    }

    @Test
    void followsTheAccountsAndCurrencyAndChangesNoFigure() {
        String march = "/api/insights/month?month=2026-03", july = "/api/calendar/stats?from=2026-07-10&to=2026-10-24";
        confirm("NETFLIX");
        var home = http.getForObject(march, MonthSummary.class);
        var stats = http.getForObject(july, PeriodStats.class);
        assertThat(stats.spentMinor()).as("15 July's Netflix only").isEqualTo(4_999);
        assertThat(expected("?accounts=" + account)).hasSize(3);
        assertThat(expected("?accounts=" + ImportFixtures.newAccount(jdbc, "Other"))).isEmpty();
        assertThat(expected("?currency=EUR")).isEmpty();
        assertThat(http.getForEntity("/api/calendar/expected?currency=lei", String.class).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(http.getForObject(march, MonthSummary.class)).isEqualTo(home);
        assertThat(http.getForObject(july, PeriodStats.class)).isEqualTo(stats);
    }
}
