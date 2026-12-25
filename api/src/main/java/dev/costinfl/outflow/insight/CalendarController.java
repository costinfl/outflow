package dev.costinfl.outflow.insight;

import dev.costinfl.outflow.recurring.ExpectedCharges;
import dev.costinfl.outflow.recurring.ExpectedCharges.ExpectedCharge;
import dev.costinfl.outflow.txn.Currencies;
import dev.costinfl.outflow.txn.DateRange;
import dev.costinfl.outflow.txn.Slice;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.LocalDate;
import java.util.List;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** The calendar page (CP8.2): its reach, the user's pay days, and the statistics of a run of days. */
@RestController
@RequestMapping(path = "/api/calendar", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "calendar")
public class CalendarController {

    public record PayDays(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Days of the month, 1–31; a day past a "
                    + "month's end means its last day; empty = calendar months") List<Integer> days) {}

    private final InsightService insights;
    private final PayDayService payDays;
    private final Currencies currencies;
    private final ExpectedCharges expected;

    public CalendarController(InsightService insights, PayDayService payDays, Currencies currencies,
            ExpectedCharges expected) {
        this.expected = expected;
        this.insights = insights;
        this.payDays = payDays;
        this.currencies = currencies;
    }

    @GetMapping
    public CalendarOverview calendar(
            @Parameter(description = "ISO currency; absent = the main currency of the accounts (most transactions)")
            @RequestParam(required = false) String currency,
            @Parameter(description = "Account ids to include (accounts filter); absent = all accounts")
            @RequestParam(required = false) List<Long> accounts) {
        Slice slice = slice(currency, accounts);
        var reach = insights.reach(slice);
        return new CalendarOverview(slice.currency(), currencies.inUse(slice.accounts()),
                reach.map(DateRange::from).orElse(null), reach.map(DateRange::to).orElse(null),
                payDays.days(), payDays.suggested());
    }

    /** What came in, went out and moved between the user's accounts from one day to another, both included. */
    @GetMapping("/stats")
    public PeriodStats stats(
            @Parameter(description = "First day, YYYY-MM-DD") @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @Parameter(description = "Last day (included); a range is at most 366 days")
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @Parameter(description = "ISO currency; absent = the main currency of the accounts (most transactions)")
            @RequestParam(required = false) String currency,
            @Parameter(description = "Account ids to include (accounts filter); absent = all accounts")
            @RequestParam(required = false) List<Long> accounts) {
        Slice slice = slice(currency, accounts);
        try {
            return insights.stats(DateRange.inclusive(from, to), slice);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    /**
     * Confirmed recurring payments and income due after each account's last transaction, up to 3 months ahead. They are
     * guesses about the future: no figure includes them.
     */
    @GetMapping("/expected")
    public List<ExpectedCharge> expected(
            @Parameter(description = "ISO currency; absent = the main currency of the accounts (most transactions)")
            @RequestParam(required = false) String currency,
            @Parameter(description = "Account ids to include (accounts filter); absent = all accounts")
            @RequestParam(required = false) List<Long> accounts) {
        return expected.list(slice(currency, accounts));
    }

    /** Replaces the pay days. */
    @PutMapping(path = "/pay-days", consumes = MediaType.APPLICATION_JSON_VALUE)
    public PayDays setPayDays(@RequestBody PayDays body) {
        try {
            return new PayDays(payDays.set(body.days()));
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    private Slice slice(String currency, List<Long> accounts) {
        try {
            return currencies.slice(currency, accounts);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }
}
