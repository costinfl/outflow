package dev.costinfl.outflow.merchant.normalize;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * The words to look a shop up with (CP9.4): its name as the bank prints it, and the city. Nothing else may leave the
 * machine, so this works from a card purchase only (transfers name people and accounts) and drops every token that could
 * be an amount, a date, a card or a reference. Payments through PayPal or Revolut can name a person: none.
 */
public final class ShopSearch {

    private static final Pattern CARD_PURCHASE = Pattern.compile(
            "^(?:CUMPARARE (?:POS|ONLINE)|PLATA (?:LA POS|POS|CARD|ONLINE)|TRANZACTIE CARD|CARD PAYMENT|CARD PURCHASE)\\b[\\s:]*");
    private static final Pattern MAYBE_A_PERSON = Pattern.compile("\\b(?:PAYPAL|REVOLUT)");
    /** "12 RON", "49.99 EUR". */
    private static final Pattern AMOUNT = Pattern.compile("(?<!\\S)[\\d.,]*\\d\\s*(?:RON|LEI|EUR|USD|GBP|CHF|HUF)\\b");
    private static final Pattern COUNTRY_CITY = Pattern.compile("^ [A-Z]{2}(?: (.*))?$");
    private static final int MAX_WORDS = 8;

    private static final BasicCleanup BASIC = new BasicCleanup();
    private static final ChannelPrefix CHANNEL = new ChannelPrefix();

    private ShopSearch() {}

    /** Empty when this is not a purchase from a shop. {@code counterparty}: the shop, when the parser names it. */
    public static Optional<String> of(String description, String counterparty) {
        String text = BASIC.apply(description);
        var purchase = CARD_PURCHASE.matcher(text);
        if (!purchase.find() || MAYBE_A_PERSON.matcher(text).find()) {
            return Optional.empty();
        }
        String rest = text.substring(purchase.end());
        String shop = counterparty == null ? "" : BASIC.apply(counterparty);
        String city = "";
        if (!shop.isEmpty() && rest.startsWith(shop)) {
            // ING: "ALEX DECOR SRL RO BUCURESTI", the shop, its country and city.
            var place = COUNTRY_CITY.matcher(rest.substring(shop.length()));
            city = place.find() && place.group(1) != null ? place.group(1) : "";
        } else {
            shop = rest;
        }
        List<String> name = words(CHANNEL.apply(shop));
        if (city.isEmpty() && name.size() > 1 && TrailingLocation.COUNTRIES.contains(name.getLast())) {
            name.removeLast();
        }
        if (name.stream().noneMatch(w -> w.chars().filter(Character::isLetter).count() > 1)) {
            return Optional.empty();
        }
        // "MUNICIPIUL BU", as the bank cuts it.
        for (String word : words(city.startsWith("MUNICIPIUL BU") ? "BUCURESTI" : city)) {
            if (!name.contains(word)) {
                name.add(word);
            }
        }
        return Optional.of(MerchantNormalizer.displayName(String.join(" ", name.subList(0, Math.min(MAX_WORDS, name.size())))));
    }

    private static List<String> words(String text) {
        var kept = new ArrayList<String>();
        for (String word : AMOUNT.matcher(text).replaceAll(" ").split("\\s+")) {
            String w = word.replaceFirst("[*/#].*", ""); // "DE*NL10J69X4": a reference; "SHOP.RO/ORDER": a page
            if (looksLikeACode(w)) { // "AIRLINE-COMD86TRX": a booking; the parts without digits are the name
                w = java.util.Arrays.stream(w.split("-")).filter(part -> part.chars().noneMatch(Character::isDigit))
                        .collect(java.util.stream.Collectors.joining("-"));
            }
            if (w.chars().anyMatch(Character::isLetterOrDigit) && !w.equals("CARD") && !w.startsWith("HTTP")) {
                kept.add(w);
            }
        }
        return kept;
    }

    /** Three digits or more, or a digit in a long word that starts with a letter; "1MINUTE", "3M" and "C3" are names. */
    private static boolean looksLikeACode(String word) {
        long digits = word.chars().filter(Character::isDigit).count();
        return digits >= 3 || (digits > 0 && word.length() >= 6 && Character.isLetter(word.charAt(0)));
    }
}
