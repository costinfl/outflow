package dev.costinfl.outflow.counterpart;

import static org.assertj.core.api.Assertions.assertThat;

import dev.costinfl.outflow.TestcontainersConfiguration;
import dev.costinfl.outflow.category.CategoryService;
import dev.costinfl.outflow.counterpart.CounterpartController.CounterpartAnswer;
import dev.costinfl.outflow.counterpart.CounterpartService.Belongs;
import dev.costinfl.outflow.ingest.ImportFixtures;
import dev.costinfl.outflow.ingest.UploadService;
import dev.costinfl.outflow.insight.MonthSummary;
import dev.costinfl.outflow.review.ReviewCard;
import dev.costinfl.outflow.review.ReviewCard.Inbox;
import dev.costinfl.outflow.txn.TransactionController.TransactionList;
import dev.costinfl.outflow.txn.TransactionView;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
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

/**
 * CP9.2, on ING exports as they are: no IBAN of their own, only the other side's. Made-up names and documentation-style
 * IBANs. Main sends to Savings, to the holder's BCR and Revolut accounts and to Ana; Savings has its side.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
class CounterpartTest {

    static final String HOLDER = "Popescu Ion";
    static final String MAIN = iban("INGB", 1), SAVINGS = iban("INGB", 2), BCR = iban("RNCB", 3), REVOLUT = iban("REVO", 4),
            ANA = iban("BTRL", 5), ROUND_UP = iban("INGB", 6);

    @Autowired UploadService uploads;
    @Autowired CategoryService categories;
    @Autowired TestRestTemplate http;
    @Autowired JdbcTemplate jdbc;

    long main, savings;

    /** A valid Romanian IBAN for a bank and a number. */
    static String iban(String bank, int n) {
        String rest = bank + "%016d".formatted(4_000 + n);
        var digits = new StringBuilder();
        for (char c : (rest + "RO00").toCharArray()) {
            digits.append(Character.isDigit(c) ? "" + c : "" + (c - 'A' + 10));
        }
        int check = 98 - new java.math.BigInteger(digits.toString()).mod(java.math.BigInteger.valueOf(97)).intValue();
        return "RO%02d".formatted(check) + rest;
    }

    static final Map<String, String> MONTHS = Map.of("01", "ianuarie", "02", "februarie", "03", "martie", "04", "aprilie");
    int ref;

    /** One row of an ING export; amount negative = Debit. */
    String row(String date, String type, String who, String iban, String amount) {
        String[] d = date.split("-");
        boolean out = amount.startsWith("-");
        String money = "\"" + amount.replace("-", "") + "\"";
        return d[2] + " " + MONTHS.get(d[1]) + " " + d[0] + ",,," + type + "," + "," + (out ? money + "," : "," + money) + "\n"
                + (who == null ? "" : ",,," + (out ? "Beneficiar:" : "Ordonator:") + who + ",,,\n")
                + ",,," + (out ? "In contul:" : "Din contul:") + iban + ",,,\n,,,Referinta:" + (++ref) + ",,,\n";
    }

    void load(long account, List<String> rows) throws Exception {
        String csv = "Titular cont: " + HOLDER + ",,,,,,\nData,,,Detalii tranzactie,,Debit,Credit\n" + String.join("", rows);
        var r = uploads.importOne("a" + account + "-" + csv.hashCode() + ".csv", csv.getBytes(StandardCharsets.UTF_8),
                Optional.of(account), Optional.empty());
        assertThat(r.outcome().newTransactions()).isPositive();
    }

    @BeforeEach
    void setUp() throws Exception {
        ImportFixtures.reset(jdbc);
        main = ImportFixtures.newAccount(jdbc, "Main");
        savings = ImportFixtures.newAccount(jdbc, "Savings");
        jdbc.update("UPDATE account SET kind = 'SAVINGS' WHERE id = ?", savings);
        ref = 0;
        var m = new ArrayList<String>();
        var s = new ArrayList<String>();
        for (String date : List.of("2026-01-05", "2026-01-12", "2026-02-05", "2026-02-12")) {
            String amount = date.endsWith("05") ? "1.000,00" : "750,00";
            m.add(row(date, "Transfer Home'Bank", HOLDER, SAVINGS, "-" + amount));
            s.add(row(date, "Incasare", HOLDER, MAIN, amount));
        }
        // Three equal withdrawals from savings on one day.
        for (int i = 0; i < 3; i++) {
            s.add(row("2026-03-10", "Transfer Home'Bank", HOLDER, MAIN, "-500,00"));
            m.add(row("2026-03-10", "Incasare", HOLDER, SAVINGS, "500,00"));
        }
        m.add(row("2026-03-10", "Incasare", "Ionescu Ana", ANA, "500,00")); // the same day and amount, from Ana
        m.add(row("2026-03-03", "Transfer Home'Bank", HOLDER, BCR, "-2.000,00"));
        m.add(row("2026-03-04", "Transfer Home'Bank", HOLDER, REVOLUT, "-600,00"));
        m.add(row("2026-03-05", "Transfer Home'Bank", "Ionescu Ana", ANA, "-300,00"));
        m.add(row("2026-03-06", "Tranzactie Round Up", null, ROUND_UP, "-4,50"));
        m.add(row("2026-03-07", "Incasare", HOLDER, ROUND_UP, "120,00"));
        load(main, m);
        load(savings, s);
    }

    List<CounterpartView> counterparts() {
        return List.of(http.getForObject("/api/counterparts", CounterpartView[].class));
    }

    CounterpartView of(String iban) {
        return counterparts().stream().filter(c -> c.ibanMasked().endsWith(iban.substring(iban.length() - 4))).findFirst().orElseThrow();
    }

    List<TransactionView> march(long account) {
        return http.getForObject("/api/transactions?month=2026-03&accounts=" + account, TransactionList.class).items();
    }

    TransactionView on(String date) {
        return march(main).stream().filter(t -> t.bookingDate().toString().equals(date)).findFirst().orElseThrow();
    }

    long spentInMarch() {
        return http.getForObject("/api/insights/month?month=2026-03", MonthSummary.class).spentMinor();
    }

    HttpStatusCode answer(long id, String name, Belongs belongs, Long account) {
        return http.exchange("/api/counterparts/" + id, HttpMethod.PUT,
                new HttpEntity<>(new CounterpartAnswer(name, belongs, account)), String.class).getStatusCode();
    }

    @Test
    void theOtherAccountIsShownByBankAndLastDigitsOnly() {
        assertThat(on("2026-03-03").counterpartLabel()).isEqualTo("BCR ···4003");
        assertThat(on("2026-03-04").counterpartLabel()).isEqualTo("Revolut ···4004");
        assertThat(on("2026-03-05").counterpartLabel()).isEqualTo("Banca Transilvania ···4005");
        assertThat(on("2026-03-03").accountName()).isEqualTo("Main");
        for (String path : List.of("/api/counterparts", "/api/transactions?month=2026-03", "/api/review")) {
            String body = http.getForObject(path, String.class);
            for (String iban : List.of(MAIN, SAVINGS, BCR, REVOLUT, ANA, ROUND_UP)) {
                assertThat(body).as(path).doesNotContain(iban).doesNotContain(iban.substring(8, 20));
            }
        }
        assertThat(jdbc.queryForList("SELECT iban_masked FROM counterpart", String.class)).allMatch(m -> m.contains("••••"));
    }

    @Test
    void theAccountsOfTheStatementsAreRecognisedFromTheirTransfers() {
        assertThat(of(SAVINGS).accountId()).isEqualTo(savings);
        assertThat(of(SAVINGS).learned()).isTrue();
        assertThat(of(MAIN).accountId()).isEqualTo(main);
        assertThat(of(ANA).accountId()).isNull();
        assertThat(of(BCR).accountId()).isNull();
    }

    @Test
    void equalTransfersOnOneDayPairWithoutAQuestionAndNeverWithSomebodyElses() {
        assertThat(march(savings)).hasSize(3).allSatisfy(t -> assertThat(t.transferState()).isEqualTo("PAIRED"));
        assertThat(march(main).stream().filter(t -> "PAIRED".equals(t.transferState()))).hasSize(3);
        var ana = march(main).stream().filter(t -> t.amountMinor() == 50_000 && of(ANA).id() == t.counterpartId()).findFirst().orElseThrow();
        assertThat(ana.transferState()).as("Ana's 500 is not mine").isNull();
        assertThat(http.getForObject("/api/review", Inbox.class).cards()).noneMatch(c -> c.kind() == ReviewCard.Kind.TRANSFER_TIE);
    }

    @Test
    void theHoldersAccountsAreToldApart() {
        assertThat(on("2026-03-03").merchantName()).isEqualTo("Popescu Ion · BCR ···4003");
        assertThat(on("2026-03-04").merchantName()).isEqualTo("Popescu Ion · Revolut ···4004");
        assertThat(march(savings)).allSatisfy(t -> assertThat(t.merchantName()).isEqualTo("Main"));
        assertThat(on("2026-03-05").merchantName()).as("other people stay one").isEqualTo("Ionescu Ana");
        assertThat(counterparts().stream().filter(CounterpartView::maybeMine)).extracting(CounterpartView::id)
                .containsExactlyInAnyOrder(of(BCR).id(), of(REVOLUT).id());
    }

    @Test
    void roundUpMoneyComesBackFromAnOwnAccount() {
        assertThat(of(ROUND_UP).roundUp()).isTrue();
        for (String date : List.of("2026-03-06", "2026-03-07")) {
            assertThat(on(date).transferState()).isEqualTo("PROVISIONAL");
            assertThat(on(date).categoryCode()).isEqualTo("SAVINGS");
        }
        assertThat(on("2026-03-06").merchantName()).isEqualTo("Ing Round Up");
    }

    @Test
    void sayingAnAccountIsMineTakesItOutOfSpendingAndBack() {
        long before = spentInMarch();
        long revolut = of(REVOLUT).id();
        assertThat(answer(revolut, "My Revolut", Belongs.CURRENT, null)).isEqualTo(HttpStatus.OK);

        assertThat(spentInMarch()).isEqualTo(before - 60_000);
        assertThat(on("2026-03-04").merchantName()).isEqualTo("My Revolut");
        assertThat(on("2026-03-04").transferState()).isEqualTo("PROVISIONAL");
        assertThat(on("2026-03-04").transferAccountName()).isEqualTo("My Revolut");
        assertThat(on("2026-03-04").categoryCode()).isEqualTo("TRANSFER");
        assertThat(of(REVOLUT).maybeMine()).isFalse();
        uploads.derive();
        assertThat(on("2026-03-04").merchantName()).as("recomputing keeps the answer").isEqualTo("My Revolut");

        // Only a name: the credit is still money spent.
        assertThat(answer(of(BCR).id(), "BCR credit", null, null)).isEqualTo(HttpStatus.OK);
        assertThat(on("2026-03-03").merchantName()).isEqualTo("BCR credit");
        assertThat(on("2026-03-03").transferState()).isNull();
        assertThat(answer(revolut, null, Belongs.OTHER, null)).isEqualTo(HttpStatus.OK);
        assertThat(spentInMarch()).isEqualTo(before);
        assertThat(on("2026-03-04").merchantName()).isEqualTo("Popescu Ion · Revolut ···4004");
    }

    @Test
    void anotherPersonsAccountCanBeNamedToo() {
        assertThat(answer(of(ANA).id(), "Ana", Belongs.OTHER, null)).isEqualTo(HttpStatus.OK);
        assertThat(on("2026-03-05").merchantName()).isEqualTo("Ana");
        assertThat(on("2026-03-05").transferState()).isNull();
    }

    @Test
    void whatTheUserDecidedForTheNameComesAlong() throws Exception {
        // As an older version had it: one "person" for all of the holder's accounts, with a rule by the user.
        jdbc.update("UPDATE transaction SET merchant_id = NULL, counterpart_id = NULL, counterpart_checked = true");
        jdbc.update("UPDATE counterpart SET account_id = NULL, account_source = NULL");
        jdbc.update("DELETE FROM merchant WHERE counterpart_id IS NOT NULL");
        jdbc.update("DELETE FROM counterpart");
        uploads.derive();
        assertThat(on("2026-03-03").merchantName()).isEqualTo("Popescu Ion");
        long fees = jdbc.queryForObject("SELECT id FROM category WHERE code = 'FEES'", Long.class);
        categories.setCategory(on("2026-03-03").id(), fees, true);

        jdbc.update("UPDATE transaction SET counterpart_checked = false");
        uploads.derive();

        assertThat(on("2026-03-03").merchantName()).isEqualTo("Popescu Ion · BCR ···4003");
        assertThat(on("2026-03-03").categoryCode()).isEqualTo("FEES");
        assertThat(on("2026-03-04").categoryCode()).isEqualTo("FEES");
        // From now on each has its own.
        categories.setCategory(on("2026-03-03").id(), jdbc.queryForObject("SELECT id FROM category WHERE code = 'HOUSING'", Long.class), true);
        assertThat(on("2026-03-03").categoryCode()).isEqualTo("HOUSING");
        assertThat(on("2026-03-04").categoryCode()).isEqualTo("FEES");
    }

    @Test
    void theOrderOfUploadsDoesNotMatter() {
        var before = march(main).stream().map(t -> t.id() + ":" + t.transferState() + ":" + t.merchantName()).toList();
        for (int i = 0; i < 2; i++) {
            uploads.derive();
            assertThat(march(main).stream().map(t -> t.id() + ":" + t.transferState() + ":" + t.merchantName()).toList()).isEqualTo(before);
        }
    }

    @Test
    void theUserCanSayWhichUploadedAccountItIsAndBadAnswersAreRejected() {
        long bcr = of(BCR).id();
        assertThat(answer(bcr, null, null, savings)).isEqualTo(HttpStatus.OK);
        assertThat(of(BCR).accountId()).isEqualTo(savings);
        assertThat(of(BCR).learned()).isFalse();
        assertThat(answer(bcr, null, Belongs.OTHER, savings)).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(answer(bcr, "x".repeat(61), null, null)).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(answer(bcr, null, null, 4242L)).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(answer(4242, "x", null, null)).isEqualTo(HttpStatus.NOT_FOUND);
    }
}
