package dev.costinfl.outflow.insight;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDate;
import java.util.List;

/** What the calendar page needs before any month: how far the data reaches, and the user's pay days. */
public record CalendarOverview(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, example = "RON") String currency,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Currencies of the selected accounts, most used first")
        List<String> currencies,
        @Schema(description = "Day of the first transaction; absent when there is none") LocalDate firstDay,
        @Schema(description = "Day of the last transaction; absent when there is none") LocalDate lastDay,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Days of the month pay periods start on; empty = calendar months")
        List<Integer> payDays,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED,
                description = "Days confirmed monthly income arrives on that are not pay days yet: a suggestion only")
        List<Integer> suggestedPayDays) {}
