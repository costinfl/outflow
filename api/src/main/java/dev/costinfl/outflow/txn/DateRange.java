package dev.costinfl.outflow.txn;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

/**
 * The days a figure or list covers: calendar months ({@link Period#range()}) or any run of days, such as a pay period
 * from the 25th to the 9th (CP8.1). Its SQL is {@link Scope#PERIOD}.
 *
 * @param from        first day
 * @param toExclusive the day after the last
 */
public record DateRange(LocalDate from, LocalDate toExclusive) {

    /** The longest range asked for at once: a leap year. */
    public static final int MAX_DAYS = 366;

    public DateRange {
        if (!from.isBefore(toExclusive)) {
            throw new IllegalArgumentException("from must not be after to");
        }
    }

    /** Both days included, at most {@value #MAX_DAYS} of them. */
    public static DateRange inclusive(LocalDate from, LocalDate to) {
        // Bounded first, so an extreme date can overflow neither the arithmetic nor the database's date type.
        if (from.getYear() < 1900 || to.getYear() > 2999) {
            throw new IllegalArgumentException("dates must be between 1900 and 2999");
        }
        var range = new DateRange(from, to.plusDays(1));
        if (ChronoUnit.DAYS.between(range.from(), range.toExclusive()) > MAX_DAYS) {
            throw new IllegalArgumentException("a range is at most " + MAX_DAYS + " days");
        }
        return range;
    }

    /** The last day. */
    public LocalDate to() {
        return toExclusive.minusDays(1);
    }
}
