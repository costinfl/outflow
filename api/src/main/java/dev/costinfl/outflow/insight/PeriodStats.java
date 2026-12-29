package dev.costinfl.outflow.insight;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDate;
import java.util.List;

/** The money of a run of days (CP8.2). Every figure is the total of a transactions list with the same from and to. */
public record PeriodStats(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) LocalDate from,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Last day, included") LocalDate to,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, example = "RON") String currency,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) long spentMinor,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) long incomeMinor,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Income less spending; may be negative") long leftMinor,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Money in without a category: not part of the income")
        long unidentifiedInMinor,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Spent on confirmed or ended recurring payments")
        long recurringMinor,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "The rest of the spending") long variableMinor,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Sent to the user's own accounts; not spending")
        long transfersOutMinor,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Arrived from the user's own accounts; not income")
        long transfersInMinor,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "The largest spending categories, largest first")
        List<PeriodCategory> categories,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Spent in the categories not listed") long restMinor,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int restCount,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Those categories, largest first")
        List<PeriodCategory> rest,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Money with each of the user's marks, already in "
                + "the figures above where it is spending or income; own-account transfers are not here")
        List<PeriodMark> marks) {

    public record PeriodMark(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) long markId,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) long outMinor,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) long inMinor) {}

    public record PeriodCategory(
            @Schema(description = "Absent for uncategorized spending") Long categoryId,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String name,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) long spentMinor) {}
}
