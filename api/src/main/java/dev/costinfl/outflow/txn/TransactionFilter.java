package dev.costinfl.outflow.txn;

import java.time.YearMonth;
import java.util.List;
import java.util.Optional;

/**
 * What a number on the home screen drills to, plus the transactions screen's own filters.
 *
 * @param range         the days: a month, the 3-month window ending with it, or any from–to
 * @param kind          SPEND or INCOME scope; empty = every transaction of the range
 * @param category      only this category
 * @param uncategorized only transactions without a category
 * @param merchant      only this merchant
 * @param search        merchant name / bank text contains it, or the amount equals it ("18.50", "18,50")
 * @param slice         currency and accounts (the home accounts filter)
 * @param recurring     only charges of confirmed or ended recurring payments (true), or only the rest (false)
 * @param subscription  only the charges of this recurring payment
 * @param transfers     only transfers between the user's own accounts
 * @param direction     only money out, or only money in
 * @param mark          only transactions showing this mark
 * @param savings       only money put aside or taken back ({@link SavingsScope})
 */
public record TransactionFilter(
        DateRange range,
        Slice slice,
        Optional<Kind> kind,
        Optional<Long> category,
        boolean uncategorized,
        Optional<Long> merchant,
        Optional<String> search,
        Optional<Boolean> recurring,
        Optional<Long> subscription,
        boolean transfers,
        Optional<Direction> direction,
        Optional<Long> mark,
        boolean savings) {

    public enum Kind { SPEND, INCOME }

    public enum Direction { OUT, IN }

    public static TransactionFilter month(YearMonth month, String currency) {
        return month(month, Slice.all(currency));
    }

    public static TransactionFilter month(YearMonth month, Slice slice) {
        return in(Period.month(month).range(), slice);
    }

    public static TransactionFilter in(DateRange range, Slice slice) {
        return new TransactionFilter(range, slice, Optional.empty(), Optional.empty(), false,
                Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(), false, Optional.empty(), Optional.empty(), false);
    }

    public String currency() {
        return slice.currency();
    }

    public TransactionFilter spend() {
        return new TransactionFilter(range, slice, Optional.of(Kind.SPEND), category, uncategorized, merchant, search,
                recurring, subscription, transfers, direction, mark, savings);
    }

    public TransactionFilter income() {
        return new TransactionFilter(range, slice, Optional.of(Kind.INCOME), category, uncategorized, merchant, search,
                recurring, subscription, transfers, direction, mark, savings);
    }

    public TransactionFilter inCategory(long categoryId) {
        return new TransactionFilter(range, slice, kind, Optional.of(categoryId), false, merchant, search, recurring,
                subscription, transfers, direction, mark, savings);
    }

    public TransactionFilter uncategorizedOnly() {
        return new TransactionFilter(range, slice, kind, Optional.empty(), true, merchant, search, recurring,
                subscription, transfers, direction, mark, savings);
    }

    public TransactionFilter atMerchant(long merchantId) {
        return new TransactionFilter(range, slice, kind, category, uncategorized, Optional.of(merchantId), search,
                recurring, subscription, transfers, direction, mark, savings);
    }

    public TransactionFilter inAccounts(List<Long> accounts) {
        return new TransactionFilter(range, new Slice(slice.currency(), accounts), kind, category, uncategorized,
                merchant, search, recurring, subscription, transfers, direction, mark, savings);
    }

    public TransactionFilter matching(String text) {
        return new TransactionFilter(range, slice, kind, category, uncategorized, merchant,
                Optional.ofNullable(text).map(String::strip).filter(s -> !s.isEmpty()), recurring, subscription, transfers, direction, mark, savings);
    }

    public TransactionFilter recurringOnly(boolean recurring) {
        return new TransactionFilter(range, slice, kind, category, uncategorized, merchant, search,
                Optional.of(recurring), subscription, transfers, direction, mark, savings);
    }

    public TransactionFilter ofSubscription(long subscriptionId) {
        return new TransactionFilter(range, slice, kind, category, uncategorized, merchant, search, recurring,
                Optional.of(subscriptionId), transfers, direction, mark, savings);
    }

    public TransactionFilter ownTransfers() {
        return new TransactionFilter(range, slice, kind, category, uncategorized, merchant, search, recurring,
                subscription, true, direction, mark, savings);
    }

    public TransactionFilter going(Direction direction) {
        return new TransactionFilter(range, slice, kind, category, uncategorized, merchant, search, recurring,
                subscription, transfers, Optional.of(direction), mark, savings);
    }

    public TransactionFilter marked(long markId) {
        return new TransactionFilter(range, slice, kind, category, uncategorized, merchant, search, recurring,
                subscription, transfers, direction, Optional.of(markId), savings);
    }

    public TransactionFilter savingsOnly() {
        return new TransactionFilter(range, slice, kind, category, uncategorized, merchant, search, recurring,
                subscription, transfers, direction, mark, true);
    }
}
