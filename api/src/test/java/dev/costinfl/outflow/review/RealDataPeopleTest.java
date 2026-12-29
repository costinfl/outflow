package dev.costinfl.outflow.review;

import static org.assertj.core.api.Assertions.assertThat;

import dev.costinfl.outflow.TestcontainersConfiguration;
import dev.costinfl.outflow.category.CategoryRule.Direction;
import dev.costinfl.outflow.category.CategoryService;
import dev.costinfl.outflow.ingest.ImportFixtures;
import dev.costinfl.outflow.ingest.UploadService;
import dev.costinfl.outflow.recurring.SubscriptionService;
import dev.costinfl.outflow.review.ReviewCard.Kind;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * CP6.4 on the user's anonymized 21-month ING export: transfers to people are most of the uncategorized money, and the
 * biggest person is money both ways. Answering the top people, one direction at a time, fixes most of the picture.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class RealDataPeopleTest {

    static final Path FILE = Path.of("..", "samples", "ING Bank Romania", "Tranzactii_24-09-2026_11-36-40-anonymized.csv");

    @Autowired UploadService uploads;
    @Autowired ReviewService review;
    @Autowired CategoryService categories;
    @Autowired SubscriptionService subscriptions;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach
    void importRealExport() throws Exception {
        ImportFixtures.reset(jdbc);
        long account = ImportFixtures.newAccount(jdbc, "ING");
        uploads.importOne(FILE.getFileName().toString(), Files.readAllBytes(FILE), Optional.of(account), Optional.empty());
    }

    ReviewCard person(String name) {
        return review.inbox().cards().stream()
                .filter(c -> c.kind() == Kind.UNCATEGORIZED_MERCHANT && c.name().equals(name)).findFirst().orElseThrow();
    }

    /** Person_7 is the account holder (CP9.2): the cards of their accounts at other banks or not uploaded, largest first. */
    List<ReviewCard> holdersAccounts() {
        return review.inbox().cards().stream()
                .filter(c -> c.kind() == Kind.UNCATEGORIZED_MERCHANT && c.name().startsWith("Person_7 · "))
                .sorted(java.util.Comparator.comparingLong(ReviewCard::affectedMinor).reversed()).toList();
    }

    /** Share of spending (money out that is not a transfer) with a category, in percent. */
    double coverage() {
        return jdbc.queryForObject("""
                SELECT 100.0 * coalesce(sum(-t.amount_minor) FILTER (WHERE t.category_id IS NOT NULL), 0) / sum(-t.amount_minor)
                FROM transaction t LEFT JOIN category c ON c.id = t.category_id
                WHERE t.amount_minor < 0 AND coalesce(c.kind, 'SPEND') <> 'TRANSFER' AND t.transfer_state IS NULL""",
                Double.class);
    }

    /** Spending as the home screen counts it (Scope.SPEND), over the whole export. */
    long spent() {
        return jdbc.queryForObject("""
                SELECT coalesce(sum(-t.amount_minor), 0) FROM transaction t LEFT JOIN category c ON c.id = t.category_id
                WHERE (c.kind = 'SPEND' OR (t.category_id IS NULL AND t.amount_minor < 0)) AND t.superseded_by IS NULL""",
                Long.class);
    }

    @Test
    void theHoldersAccountsAreToldApartAndTheLargestIsMoneyBothWays() {
        // Under the holder's name: 90 sent (349,321.00) and 264 received (372,201.00), with five accounts.
        var all = jdbc.queryForMap("""
                SELECT count(*) FILTER (WHERE amount_minor < 0) AS sent, sum(-amount_minor) FILTER (WHERE amount_minor < 0) AS sent_minor,
                       count(*) FILTER (WHERE amount_minor > 0) AS received, sum(amount_minor) FILTER (WHERE amount_minor > 0) AS received_minor,
                       count(DISTINCT merchant_id) AS accounts
                FROM transaction WHERE counterparty_raw = 'PERSON_7'""");
        assertThat(all.toString()).isEqualTo("{sent=90, sent_minor=34932100, received=264, received_minor=37220100, accounts=5}");
        // The 73 that came back from Round Up are recognised as the holder's own; the rest are asked about, one by one.
        assertThat(jdbc.queryForObject("SELECT count(*) FROM transaction WHERE counterparty_raw = 'PERSON_7' AND transfer_state IS NOT NULL",
                Integer.class)).isEqualTo(73);
        var cards = holdersAccounts();
        assertThat(cards).hasSize(4);
        assertThat(cards.stream().mapToLong(ReviewCard::sentMinor).sum()).isEqualTo(34_932_100);
        var largest = cards.getFirst();
        assertThat(largest.sentCount()).isEqualTo(61);
        assertThat(largest.receivedCount()).isEqualTo(187);
        assertThat(largest.affectedMinor()).isEqualTo(largest.sentMinor() + largest.receivedMinor());
    }

    @Test
    void answeringTheTopPeopleByDirection() {
        double before = coverage();
        long spentBefore = spent();

        // Person_7: own money moving both ways. Person_4 and Person_3: money sent only, for something the user knows.
        for (ReviewCard c : holdersAccounts()) {
            categories.setMerchantCategory(c.merchantId(), categories.categoryId("TRANSFER"), null);
        }
        categories.setMerchantCategory(person("Person_4").merchantId(), categories.categoryId("HOUSING"), Direction.OUT);
        categories.setMerchantCategory(person("Person_3").merchantId(), categories.categoryId("OTHER"), Direction.OUT);
        subscriptions.refreshNow(); // as the review endpoint does: a transfer is no subscription

        double after = coverage();
        System.out.printf("Real ING export, top 3 people answered: spending categorized %.1f%% -> %.1f%%%n", before, after);
        assertThat(before).isLessThan(23.0);
        assertThat(after).isGreaterThanOrEqualTo(78.0);
        // Person_7's transfers leave spending; Person_4's and Person_3's stay in it, now categorized.
        assertThat(spent()).isEqualTo(spentBefore - 34_932_100);
        assertThat(review.inbox().cards()).noneMatch(c -> c.name().matches("Person_[347]( · .*)?"));
    }

    /**
     * CP6.5: the user's salary (confirmed by the user: Luxoft, paid in two parts, around the 25th of the month before and
     * the 10th). Once its money received is Income, it is two monthly income streams.
     */
    @Test
    void theSalaryIsRecurringIncomeInTwoParts() {
        var luxoft = person("Luxoft Professional Romania Srl");
        categories.setMerchantCategory(luxoft.merchantId(), categories.categoryId("INCOME"), Direction.IN);
        subscriptions.refresh(java.time.LocalDate.of(2026, 9, 24)); // the export's last day

        var income = jdbc.queryForList("""
                SELECT anchor_day FROM subscription WHERE merchant_id = ? AND direction = 'IN' AND cadence = 'MONTHLY'
                ORDER BY anchor_day""", Integer.class, luxoft.merchantId());
        assertThat(income).containsExactly(10, 25);
        // 41 of the 42 payments belong to a part: all but a one-off 560.
        long linked = jdbc.queryForObject("""
                SELECT count(*) FROM transaction t JOIN subscription s ON s.id = t.subscription_id
                WHERE s.merchant_id = ? AND s.direction = 'IN'""", Long.class, luxoft.merchantId());
        System.out.printf("Real ING export: Luxoft salary, %d of 42 payments in the two monthly parts%n", linked);
        assertThat(linked).isEqualTo(41);
    }

    /** CP6.10: the reviewed share of all spending, as the home screen counts it (Scope.SPEND, Scope.REVIEWED). */
    double reviewed() {
        return jdbc.queryForObject("""
                SELECT 100.0 * coalesce(sum(-t.amount_minor) FILTER (WHERE""" + " " + dev.costinfl.outflow.txn.Scope.REVIEWED + """
                ), 0) / sum(-t.amount_minor)
                FROM transaction t LEFT JOIN category c ON c.id = t.category_id
                WHERE""" + " " + dev.costinfl.outflow.txn.Scope.SPEND + " AND t.superseded_by IS NULL", Double.class);
    }

    @Test
    void fiveRightAnswersMakeMerchantSpendingReviewed() {
        double before = reviewed();
        var cards = review.inbox().cards().stream().filter(c -> c.kind() == Kind.CONFIRM_CATEGORY).toList();
        assertThat(cards).hasSize(5);

        for (ReviewCard c : cards) {
            categories.setMerchantCategory(c.merchantId(), c.categoryId(), Direction.OUT); // "Right"
        }

        double after = reviewed();
        System.out.printf("Real ING export: spending reviewed %.1f%% -> %.1f%% after 5 'Right' answers%n", before, after);
        assertThat(before).isZero();
        assertThat(after).isGreaterThanOrEqualTo(10.0);
    }

    @Test
    void aSpendingAnswerForMoneySentNeverTurnsMoneyReceivedIntoRefunds() {
        long spentBefore = spent();

        var account = holdersAccounts().getFirst(); // 61 sent, 187 received
        categories.setMerchantCategory(account.merchantId(), categories.categoryId("HOUSING"), Direction.OUT);

        // Before directions, "applies to all" made the money received a Housing refund.
        assertThat(spent()).isEqualTo(spentBefore);
        assertThat(person(account.name()).receivedMinor()).isEqualTo(account.receivedMinor());
        assertThat(person(account.name()).sentCount()).isZero();
    }
}
