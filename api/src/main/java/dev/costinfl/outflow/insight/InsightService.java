package dev.costinfl.outflow.insight;

import dev.costinfl.outflow.insight.MonthSummary.CategorySpend;
import dev.costinfl.outflow.insight.MonthSummary.Committed;
import dev.costinfl.outflow.insight.MonthSummary.Insight;
import dev.costinfl.outflow.insight.MonthSummary.Rest;
import dev.costinfl.outflow.recurring.Cadence;
import dev.costinfl.outflow.recurring.RecurringOverview;
import dev.costinfl.outflow.recurring.RecurringService;
import dev.costinfl.outflow.txn.Currencies;
import dev.costinfl.outflow.txn.DateRange;
import dev.costinfl.outflow.txn.Period;
import dev.costinfl.outflow.txn.SavingsScope;
import dev.costinfl.outflow.txn.Scope;
import dev.costinfl.outflow.txn.Slice;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Currency;
import java.util.HashMap;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Home-screen numbers. Every figure is a sum over a {@link Scope} predicate, so it drills to its transactions. */
@Service
public class InsightService {

    static final int TOP = 5;
    static final int BASELINE = 3;

    private static final String FROM = " FROM transaction t LEFT JOIN category c ON c.id = t.category_id ";

    private final JdbcTemplate jdbc;

    private final RecurringService recurring;
    private final Currencies currencies;
    private final SavingsScope savings;

    public InsightService(JdbcTemplate jdbc, RecurringService recurring, Currencies currencies, SavingsScope savings) {
        this.savings = savings;
        this.recurring = recurring;
        this.currencies = currencies;
        this.jdbc = jdbc;
    }

    static final int TREND = 12;

    /** A category's month, its 12-month trend and its merchants; every figure drills to its transactions. */
    public Optional<CategoryDetail> category(long categoryId, YearMonth month, String currency) {
        return category(categoryId, month, Slice.all(currency));
    }

    public Optional<CategoryDetail> category(long categoryId, YearMonth month, Slice slice) {
        String currency = slice.currency();
        var category = jdbc.query("SELECT id, parent_id, code, name, kind FROM category WHERE id = ?",
                (rs, i) -> new dev.costinfl.outflow.category.Category(rs.getLong(1), (Long) rs.getObject(2), rs.getString(3),
                        rs.getString(4), dev.costinfl.outflow.category.Category.Kind.valueOf(rs.getString(5))),
                categoryId).stream().findFirst();
        if (category.isEmpty()) {
            return java.util.Optional.empty();
        }
        // Money in for income categories, money out for everything else.
        String amount = category.get().kind() == dev.costinfl.outflow.category.Category.Kind.INCOME
                ? Scope.MINE : "-" + Scope.MINE;
        var available = availableMonths(slice);
        var trend = new ArrayList<CategoryDetail.MonthAmount>();
        for (int i = TREND - 1; i >= 0; i--) {
            YearMonth m = month.minusMonths(i);
            long v = jdbc.queryForObject("SELECT coalesce(sum(" + amount + "), 0)" + FROM + "WHERE t.category_id = ? AND "
                    + Scope.PERIOD + " AND " + Scope.SLICE, Long.class,
                    slice.args(categoryId, m.atDay(1), m.plusMonths(1).atDay(1)));
            trend.add(new CategoryDetail.MonthAmount(m.toString(), v, available.contains(m)));
        }
        var withData = trend.stream().filter(CategoryDetail.MonthAmount::hasData).toList();
        Long average = withData.isEmpty() ? null
                : divide(withData.stream().mapToLong(CategoryDetail.MonthAmount::amountMinor).sum(), withData.size());
        Object[] args = slice.args(categoryId, month.atDay(1), month.plusMonths(1).atDay(1));
        // Recurring payments first, then variable spending by merchant: the two split the month's total.
        var recurringPayments = jdbc.query("SELECT s.id, s.name, s.cadence, s.state, sum(" + amount + ") AS v, count(*)"
                        + FROM + "JOIN subscription s ON s.id = t.subscription_id WHERE t.category_id = ? AND "
                        + Scope.PERIOD + " AND " + Scope.SLICE + " AND " + Scope.RECURRING
                        + " GROUP BY s.id, s.name, s.cadence, s.state ORDER BY v DESC, s.name, s.id",
                (rs, i) -> new CategoryDetail.RecurringAmount(rs.getLong(1), rs.getString(2),
                        Cadence.valueOf(rs.getString(3)), rs.getString(4), rs.getLong(5), rs.getInt(6)),
                args);
        var merchants = jdbc.query("SELECT m.id, m.display_name, sum(" + amount + ") AS v, count(*)" + FROM
                        + "JOIN merchant m ON m.id = t.merchant_id WHERE t.category_id = ? AND " + Scope.PERIOD
                        + " AND " + Scope.SLICE + " AND NOT " + Scope.RECURRING
                        + " GROUP BY m.id, m.display_name ORDER BY v DESC, m.display_name",
                (rs, i) -> new CategoryDetail.MerchantAmount(rs.getLong(1), rs.getString(2), rs.getLong(3), rs.getInt(4)),
                args);
        long recurringMinor = recurringPayments.stream().mapToLong(CategoryDetail.RecurringAmount::amountMinor).sum();
        return java.util.Optional.of(new CategoryDetail(category.get(), month.toString(), currency,
                trend.getLast().amountMinor(), trend, average, merchants, recurringMinor, recurringPayments));
    }

    public List<YearMonth> availableMonths(String currency) {
        return availableMonths(Slice.all(currency));
    }

    public List<YearMonth> availableMonths(Slice slice) {
        return jdbc.queryForList("SELECT DISTINCT to_char(t.booking_date, 'YYYY-MM') FROM transaction t WHERE "
                        + Scope.SLICE + " AND t.superseded_by IS NULL ORDER BY 1",
                String.class, slice.args()).stream().map(YearMonth::parse).toList();
    }

    public MonthSummary month(YearMonth month, String currency) {
        return month(month, Slice.all(currency));
    }

    public MonthSummary month(YearMonth month, Slice slice) {
        return month(month, slice, 1);
    }

    /**
     * The home screen for one month, or for the 3-month window ending with it ("last 3 months" smoothing). Every
     * figure is a total over the period (so it equals its drill-through); comparisons with "usual" use the period's
     * per-month average (over its months with data) against the 3 months before the period.
     */
    public MonthSummary month(YearMonth month, Slice slice, int months) {
        String currency = slice.currency();
        var period = new Period(month, months);
        var available = availableMonths(slice);
        int withData = (int) available.stream().filter(period::contains).count();
        int perMonthDivisor = Math.max(1, withData);

        long spent = sum(Scope.SPEND, period.range(), slice, "-" + Scope.MINE);
        long income = sum(Scope.INCOME, period.range(), slice, Scope.MINE);
        long spentPerMonth = divide(spent, perMonthDivisor);

        var baseline = new ArrayList<YearMonth>();
        for (int i = 1; i <= BASELINE; i++) {
            if (available.contains(period.first().minusMonths(i))) {
                baseline.add(period.first().minusMonths(i));
            }
        }
        Long average = baseline.isEmpty() ? null
                : divide(baseline.stream().mapToLong(m -> sum(Scope.SPEND, Period.month(m).range(), slice, "-" + Scope.MINE)).sum(),
                        baseline.size());

        var byCategory = spendByCategory(period.range(), slice);
        var usual = new HashMap<Long, Long>(); // category id (0 = uncategorized) → summed over baseline
        for (YearMonth m : baseline) {
            spendByCategory(Period.month(m).range(), slice).forEach(r -> usual.merge(key(r.categoryId()), r.spentMinor(), Long::sum));
        }
        var ranked = byCategory.stream()
                .sorted(Comparator.comparingLong(CategorySpend::spentMinor).reversed().thenComparing(CategorySpend::name))
                .map(r -> {
                    long u = baseline.isEmpty() ? 0 : divide(usual.getOrDefault(key(r.categoryId()), 0L), baseline.size());
                    return new CategorySpend(r.categoryId(), r.code(), r.name(), r.spentMinor(), pct(r.spentMinor(), spent),
                            u, u > 0 ? deltaPct(divide(r.spentMinor(), perMonthDivisor), u) : null, r.transactionCount());
                })
                .toList();
        var top = ranked.stream().limit(TOP).toList();
        var restRows = ranked.stream().skip(TOP).toList();
        long restSpent = restRows.stream().mapToLong(CategorySpend::spentMinor).sum();

        String mine = "abs(" + Scope.MINE + ")";
        var trust = jdbc.queryForMap("SELECT coalesce(sum(" + mine + "), 0) AS total, "
                        + "coalesce(sum(" + mine + " * coalesce(t.category_confidence, 0)), 0) AS weighted, "
                        + "coalesce(sum(" + mine + ") FILTER (WHERE t.category_id IS NOT NULL), 0) AS categorized, "
                        + "coalesce(sum(" + mine + ") FILTER (WHERE " + Scope.REVIEWED + "), 0) AS reviewed"
                        + FROM + "WHERE " + Scope.SPEND + " AND " + Scope.PERIOD + " AND " + Scope.SLICE,
                slice.args(period.from(), period.toExclusive()));
        BigDecimal total = new BigDecimal(trust.get("total").toString());
        var uncategorized = ranked.stream().filter(r -> r.categoryId() == null).findFirst();
        var committed = recurring.overview(Optional.of(month), slice);

        return new MonthSummary(
                month.toString(), currency, spent, baseline.size(), average,
                average == null || average == 0 ? null : deltaPct(spentPerMonth, average),
                income, income - spent,
                ratioPct(new BigDecimal(trust.get("weighted").toString()), total),
                ratioPct(new BigDecimal(trust.get("categorized").toString()), total),
                uncategorized.map(CategorySpend::spentMinor).orElse(0L),
                uncategorized.map(CategorySpend::transactionCount).orElse(0),
                top, new Rest(restSpent, pct(restSpent, spent), restRows.size(), restRows),
                new Committed(committed.monthlyMinor(), committed.countedCount(),
                        spentPerMonth == 0 ? null : pct(committed.monthlyMinor(), spentPerMonth),
                        committed.incomeMonthlyMinor(), (int) committed.groups().stream()
                                .filter(g -> g.kind() == RecurringOverview.GroupKind.INCOME)
                                .flatMap(g -> g.items().stream()).filter(RecurringOverview.Item::counted).count()),
                available.stream().map(YearMonth::toString).toList(),
                months, period.first().toString(), withData,
                insight(ranked, perMonthDivisor, currency).orElse(null),
                ratioPct(new BigDecimal(trust.get("reviewed").toString()), total),
                currencies.inUse(slice.accounts()), saved(period, slice, available));
    }

    /**
     * DESIGN's insight line: the category whose per-month spending moved furthest from its usual, when the move is
     * notable (more than {@value #INSIGHT_PCT}% and more than {@value #INSIGHT_UNITS} currency units a month).
     * Uncategorized spending never makes the line: it says nothing about where the money went.
     */
    static Optional<Insight> insight(List<CategorySpend> ranked, int perMonthDivisor, String currency) {
        long threshold = INSIGHT_UNITS * (long) Math.pow(10, Math.max(0, Currency.getInstance(currency).getDefaultFractionDigits()));
        return ranked.stream()
                .filter(c -> c.categoryId() != null && c.usualMinor() > 0 && c.deltaPct() != null)
                .map(c -> {
                    long perMonth = divide(c.spentMinor(), perMonthDivisor);
                    return new Insight(c.categoryId(), c.code(), c.name(), c.deltaPct(), perMonth - c.usualMinor(),
                            perMonth, c.usualMinor(), c.transactionCount());
                })
                .filter(i -> Math.abs(i.deltaPct()) > INSIGHT_PCT && Math.abs(i.differenceMinor()) > threshold)
                .max(Comparator.comparingLong((Insight i) -> Math.abs(i.differenceMinor())).thenComparing(Insight::name,
                        Comparator.reverseOrder()));
    }

    static final int INSIGHT_PCT = 25;
    static final int INSIGHT_UNITS = 100;

    static final int SAVED_MONTHS = 6;

    private MonthSummary.Saved saved(Period period, Slice slice, List<YearMonth> available) {
        boolean only = savings.onlySavings(slice);
        String of = savings.predicate(only);
        // Seen from the savings account, what is put aside comes in.
        String put = only ? Scope.MINE : "-" + Scope.MINE;
        long in = sum(of + " AND " + (only ? Scope.IN : Scope.OUT), period.range(), slice, put);
        long back = -sum(of + " AND " + (only ? Scope.OUT : Scope.IN), period.range(), slice, put);
        var months = available.stream().filter(m -> !m.isAfter(period.last()) && m.isAfter(period.last().minusMonths(SAVED_MONTHS)))
                .map(m -> new MonthSummary.SavedMonth(m.toString(), sum(of, Period.month(m).range(), slice, put))).toList();
        return new MonthSummary.Saved(in, back, in - back, only, months);
    }

    /** First to last day with a transaction; empty when there is none. */
    public Optional<DateRange> reach(Slice slice) {
        return jdbc.query("SELECT min(t.booking_date), max(t.booking_date) FROM transaction t WHERE " + Scope.SLICE
                        + " AND t.superseded_by IS NULL",
                (rs, i) -> {
                    var first = rs.getObject(1, LocalDate.class);
                    return first == null ? Optional.<DateRange>empty()
                            : Optional.of(new DateRange(first, rs.getObject(2, LocalDate.class).plusDays(1)));
                }, slice.args()).getFirst();
    }

    /** The calendar's panel for any run of days: the home screen's figures, plus money moved between own accounts. */
    public PeriodStats stats(DateRange range, Slice slice) {
        long spent = sum(Scope.SPEND, range, slice, "-" + Scope.MINE);
        long income = sum(Scope.INCOME, range, slice, Scope.MINE);
        long recurringSpent = sum(Scope.SPEND + " AND " + Scope.RECURRING, range, slice, "-" + Scope.MINE);
        var ranked = spendByCategory(range, slice).stream()
                .sorted(Comparator.comparingLong(CategorySpend::spentMinor).reversed().thenComparing(CategorySpend::name))
                .map(c -> new PeriodStats.PeriodCategory(c.categoryId(), c.name(), c.spentMinor())).toList();
        var rest = ranked.stream().skip(TOP).toList();
        return new PeriodStats(range.from(), range.to(), slice.currency(), spent, income, income - spent,
                sum(Scope.UNIDENTIFIED_IN, range, slice, Scope.MINE), recurringSpent, spent - recurringSpent,
                sum(Scope.OWN_TRANSFER + " AND " + Scope.OUT, range, slice, "-" + Scope.MINE),
                sum(Scope.OWN_TRANSFER + " AND " + Scope.IN, range, slice, Scope.MINE),
                ranked.stream().limit(TOP).toList(),
                rest.stream().mapToLong(PeriodStats.PeriodCategory::spentMinor).sum(), rest.size(), rest,
                marks(range, slice));
    }

    /** Money out and in per mark; "between my accounts" has its own figures. */
    private List<PeriodStats.PeriodMark> marks(DateRange range, Slice slice) {
        return jdbc.query("SELECT k.id, coalesce(sum(-" + Scope.MINE + ") FILTER (WHERE " + Scope.OUT + "), 0), "
                        + "coalesce(sum(" + Scope.MINE + ") FILTER (WHERE " + Scope.IN + "), 0) FROM transaction t JOIN mark k ON k.id = "
                        + Scope.MARK + " WHERE k.code IS DISTINCT FROM 'OWN_TRANSFER' AND " + Scope.PERIOD + " AND " + Scope.SLICE
                        + " GROUP BY k.id ORDER BY k.code IS NULL, k.id",
                (rs, i) -> new PeriodStats.PeriodMark(rs.getLong(1), rs.getLong(2), rs.getLong(3)),
                slice.args(range.from(), range.toExclusive()));
    }

    private long sum(String scope, DateRange range, Slice slice, String expression) {
        return jdbc.queryForObject("SELECT coalesce(sum(" + expression + "), 0)" + FROM + "WHERE " + scope + " AND "
                + Scope.PERIOD + " AND " + Scope.SLICE, Long.class, slice.args(range.from(), range.toExclusive()));
    }

    private List<CategorySpend> spendByCategory(DateRange range, Slice slice) {
        return jdbc.query("SELECT t.category_id, c.code, c.name, sum(-" + Scope.MINE + ") AS spent, count(*) AS n" + FROM
                        + "WHERE " + Scope.SPEND + " AND " + Scope.PERIOD + " AND " + Scope.SLICE + " "
                        + "GROUP BY t.category_id, c.code, c.name",
                (rs, i) -> new CategorySpend((Long) rs.getObject(1), rs.getString(2),
                        Objects.requireNonNullElse(rs.getString(3), "Uncategorized"), rs.getLong(4), 0, 0, null,
                        rs.getInt(5)),
                slice.args(range.from(), range.toExclusive()));
    }

    private static long key(Long categoryId) {
        return categoryId == null ? 0 : categoryId;
    }

    /** Integer division of minor units, rounded half up (never through floating point). */
    static long divide(long total, int n) {
        return BigDecimal.valueOf(total).divide(BigDecimal.valueOf(n), 0, RoundingMode.HALF_UP).longValueExact();
    }

    /** (value − base) / base as a whole percentage, rounded half up. */
    static int deltaPct(long value, long base) {
        return BigDecimal.valueOf(value - base).multiply(BigDecimal.valueOf(100))
                .divide(BigDecimal.valueOf(base).abs(), 0, RoundingMode.HALF_UP).intValueExact();
    }

    /** part / whole as a whole percentage; 0 when there is no whole. */
    static int pct(long part, long whole) {
        return whole == 0 ? 0 : ratioPct(BigDecimal.valueOf(part), BigDecimal.valueOf(whole));
    }

    static int ratioPct(BigDecimal part, BigDecimal whole) {
        return whole.signum() == 0 ? 0
                : part.multiply(BigDecimal.valueOf(100)).divide(whole, 0, RoundingMode.HALF_UP).intValueExact();
    }
}
