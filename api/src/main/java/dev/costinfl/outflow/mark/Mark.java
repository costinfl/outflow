package dev.costinfl.outflow.mark;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/** A name, colour and icon the user puts on transactions (CP8.3). It never changes a figure. */
public record Mark(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) long id,
        @Schema(description = "The predefined ones; absent for the user's own") Code code,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String name,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Color color,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Icon icon,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED,
                description = "Put on by the app (recurring, between own accounts): can be restyled, not assigned") boolean automatic,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "The people and shops it is on")
        List<MarkedMerchant> merchants,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Transactions it was put on one by one") int singles) {

    public enum Code { RECURRING, OWN_TRANSFER, FAMILY }

    /** Fixed names, not values: the web has a light and a dark shade of each. */
    public enum Color { BLUE, ORANGE, AQUA, YELLOW, MAGENTA, GREEN, VIOLET, RED, GRAY }

    public enum Icon { REPEAT, TRANSFER, HEART, PERSON, HOME, CAR, GIFT, STAR, PLANE, TOOL, BOOK, CART, HEALTH, PET, FLAG }

    public record MarkedMerchant(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) long merchantId,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String name) {}
}
