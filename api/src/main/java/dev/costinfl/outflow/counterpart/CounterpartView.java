package dev.costinfl.outflow.counterpart;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDate;

/** An account money was sent to or came from (CP9.2). The full IBAN is never part of it. */
public record CounterpartView(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) long id,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, example = "BCR ···3625", description = "Bank and last four digits") String label,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, example = "RO71 •••• 3625") String ibanMasked,
        @Schema(description = "The name the bank prints with it") String holder,
        @Schema(description = "What the user calls it") String name,
        @Schema(description = "The user's answer: somebody else's, or their own but not uploaded; absent = not said")
        CounterpartService.Belongs belongs,
        @Schema(description = "One of the user's uploaded accounts") Long accountId,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "accountId was learned from the transfers, not said by the user")
        boolean learned,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Where ING puts the Round Up change: the user's own")
        boolean roundUp,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Under the user's own name and not answered yet: ask whose it is")
        boolean maybeMine,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int transactions,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) LocalDate lastDate) {}
