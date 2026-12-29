package dev.costinfl.outflow.txn;

import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.LocalDate;

/** A transaction as the UI shows it: merchant display name first, raw bank text (IBANs masked) on expand. */
public record TransactionView(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) long id,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) long accountId,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) LocalDate bookingDate,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Signed minor units; negative = money out")
        long amountMinor,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, example = "RON") String currency,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED,
                description = "What other people owe of a shared expense (positive minor units, 0 when not split); "
                        + "your share, which figures count, is amountMinor + sharedMinor - repaidMinor") long sharedMinor,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED,
                description = "The part of money in that pays back shared expenses (positive minor units, 0 when none); "
                        + "it counts nowhere") long repaidMinor,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) long merchantId,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String merchantName,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String merchantKey,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Bank text with IBANs masked")
        String description,
        Long categoryId,
        String categoryCode,
        @Schema(description = "USER, RULE, LEARNED, MCC, KEYWORD, SYSTEM; absent when uncategorized") String categorySource,
        BigDecimal categoryConfidence,
        @Schema(description = "PAIRED: a transfer between own accounts, both sides seen; PROVISIONAL: only this side, "
                + "recognised by the other account's IBAN; absent: not an own-account transfer") String transferState,
        @Schema(description = "The other own account of a transfer") String transferAccountName,
        @Schema(description = "A paired transfer's other side, signed minor units in its own currency (another "
                + "currency for a transfer between currencies)") Long transferAmountMinor,
        @Schema(description = "The currency of the other side") String transferCurrency,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED,
                description = "PENDING: not posted yet (e.g. a card reservation); may still change") String status,
        @Schema(description = "The recurring payment (or proposal) this is a charge of") Long subscriptionId,
        String subscriptionName,
        @Schema(description = "PROPOSED, CONFIRMED or ENDED") String subscriptionState,
        @Schema(description = "The mark it shows (GET /api/marks); absent when none") Long markId,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "The user's account it is in") String accountName,
        @Schema(description = "The account on the other side, when the statement names one (GET /api/counterparts)") Long counterpartId,
        @Schema(description = "That account's bank and last four digits", example = "BCR ···3625") String counterpartLabel,
        @Schema(description = "What the user calls it") String counterpartName) {}
