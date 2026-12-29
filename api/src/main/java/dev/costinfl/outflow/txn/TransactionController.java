package dev.costinfl.outflow.txn;

import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.List;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping(path = "/api/transactions", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "transactions")
public class TransactionController {

    public enum Scope { SPEND, INCOME, ALL }

    /** The transactions behind a number, and their total in the same sense as the number (spent is positive). */
    public record TransactionList(
            @Schema(example = "2026-03", description = "The period's last month; absent for a from–to range")
            String month,
            @Schema(description = "1, or 3 for the 3 months ending with `month`; absent for a from–to range")
            Integer months,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "First day covered") LocalDate from,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Last day covered") LocalDate to,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, example = "RON") String currency,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Scope scope,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED,
                    description = "SPEND: money spent (positive); INCOME: money in; ALL: net (in − out)")
            long totalMinor,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int count,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Newest first") List<TransactionView> items) {}

    private final TransactionQueries transactions;
    private final Currencies currencies;

    public TransactionController(TransactionQueries transactions, Currencies currencies) {
        this.transactions = transactions;
        this.currencies = currencies;
    }

    @GetMapping
    public TransactionList list(
            @Parameter(description = "YYYY-MM; or give `from` and `to` instead") @RequestParam(required = false) String month,
            @Parameter(description = "First day (YYYY-MM-DD) of a range used instead of `month`, with `to`")
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @Parameter(description = "Last day (included); a range is at most 366 days")
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @Parameter(description = "ISO currency; absent = the main currency of the accounts (most transactions)") @RequestParam(required = false) String currency,
            @RequestParam(defaultValue = "ALL") Scope scope,
            @RequestParam(required = false) Long category,
            @RequestParam(defaultValue = "false") boolean uncategorized,
            @RequestParam(required = false) Long merchant,
            @Parameter(description = "Merchant or bank text contains it, or the amount equals it") @RequestParam(required = false) String q,
            @Parameter(description = "1, or 3 for the 'last 3 months' view ending with the month")
            @RequestParam(defaultValue = "1") int months,
            @Parameter(description = "Account ids to include (accounts filter); absent = all accounts")
            @RequestParam(required = false) List<Long> accounts,
            @Parameter(description = "true: only charges of confirmed or ended recurring payments; false: only the rest")
            @RequestParam(required = false) Boolean recurring,
            @Parameter(description = "Only the charges of this recurring payment")
            @RequestParam(required = false) Long subscription,
            @Parameter(description = "true: only transfers between the user's own accounts")
            @RequestParam(defaultValue = "false") boolean transfers,
            @Parameter(description = "true: only money put aside or taken back (the savings figures on the home screen)")
            @RequestParam(defaultValue = "false") boolean savings,
            @Parameter(description = "Only money out, or only money in")
            @RequestParam(required = false) TransactionFilter.Direction direction,
            @Parameter(description = "Only transactions showing this mark") @RequestParam(required = false) Long mark) {
        Slice slice;
        try {
            slice = currencies.slice(currency, accounts);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
        var range = range(month, months, from, to);
        var f = TransactionFilter.in(range, slice).matching(q);
        f = switch (scope) {
            case SPEND -> f.spend();
            case INCOME -> f.income();
            case ALL -> f;
        };
        if (category != null) f = f.inCategory(category);
        if (uncategorized) f = f.uncategorizedOnly();
        if (merchant != null) f = f.atMerchant(merchant);
        if (recurring != null) f = f.recurringOnly(recurring);
        if (subscription != null) f = f.ofSubscription(subscription);
        if (transfers) f = f.ownTransfers();
        if (savings) f = f.savingsOnly();
        if (direction != null) f = f.going(direction);
        if (mark != null) f = f.marked(mark);
        var items = transactions.list(f);
        // The same as Scope.MINE: a shared expense counts with the user's share only, as in every figure.
        long sum = items.stream().mapToLong(t -> t.amountMinor() + t.sharedMinor() - t.repaidMinor()).sum();
        return new TransactionList(month, month == null ? null : months, range.from(), range.to(),
                slice.currency(), scope, scope == Scope.SPEND ? -sum : sum, items.size(), items);
    }

    /** The days asked for: either month (with months), or from and to. */
    private static DateRange range(String month, int months, LocalDate from, LocalDate to) {
        boolean byDays = from != null || to != null;
        if (byDays == (month != null) || (byDays && (from == null || to == null))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "give either month, or both from and to");
        }
        try {
            return byDays ? DateRange.inclusive(from, to) : new Period(YearMonth.parse(month), months).range();
        } catch (DateTimeParseException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "month must be YYYY-MM");
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }
}
