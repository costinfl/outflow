package dev.costinfl.outflow.counterpart;

import dev.costinfl.outflow.ingest.parse.Iban;
import java.util.Locale;
import java.util.Map;

/** Which bank an account is with: from the bank code in a Romanian IBAN, else from the name the statement gives. */
final class Banks {

    private static final Map<String, String> BY_CODE = Map.ofEntries(
            Map.entry("INGB", "ING"), Map.entry("RNCB", "BCR"), Map.entry("REVO", "Revolut"), Map.entry("BTRL", "Banca Transilvania"),
            Map.entry("BRDE", "BRD"), Map.entry("RZBR", "Raiffeisen"), Map.entry("BACX", "UniCredit"), Map.entry("CECE", "CEC"),
            Map.entry("OTPV", "OTP"), Map.entry("UGBI", "Garanti"), Map.entry("PIRB", "First Bank"), Map.entry("BREL", "Libra"),
            Map.entry("WBAN", "Intesa"), Map.entry("CRCO", "Creditcoop"), Map.entry("EXIM", "Exim"), Map.entry("TREZ", "Trezorerie"));

    /** How statements write them, in the "Banca" field. */
    private static final Map<String, String> BY_NAME = Map.ofEntries(
            Map.entry("ING", "ING"), Map.entry("BCR", "BCR"), Map.entry("BANCA COMERCIALA ROMAN", "BCR"), Map.entry("REVOLUT", "Revolut"),
            Map.entry("BANCA TRANSILVANIA", "Banca Transilvania"), Map.entry("BRD", "BRD"), Map.entry("RAIFFEISEN", "Raiffeisen"),
            Map.entry("UNICREDIT", "UniCredit"), Map.entry("CEC", "CEC"), Map.entry("OTP", "OTP"), Map.entry("GARANTI", "Garanti"),
            Map.entry("LIBRA", "Libra"), Map.entry("TREZORERIA", "Trezorerie"));

    private Banks() {}

    /** Null when neither says anything known: better no name than a wrong one. */
    static String of(Iban iban, String named) {
        String code = iban.value().startsWith("RO") ? BY_CODE.get(iban.value().substring(4, 8)) : null;
        if (code != null || named == null) {
            return code;
        }
        String upper = named.toUpperCase(Locale.ROOT).strip();
        return BY_NAME.entrySet().stream().filter(e -> upper.startsWith(e.getKey())).map(Map.Entry::getValue)
                .findFirst().orElse(null);
    }
}
