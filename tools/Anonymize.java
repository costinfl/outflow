/*
 * Outflow statement anonymizer. Runs locally, needs only Java 21, no dependencies, no network.
 *
 *   java tools/Anonymize.java --in ~/Downloads/export.csv --out samples/mybank/export-2026.csv \
 *        [--names ~/names.txt] [--seed "a private phrase"] [--encoding windows-1250]
 *
 * Replaces personal data and leaves every other byte of the file as it was (encoding, delimiter, quoting, preamble,
 * line endings), so the result is a faithful parser test. Amounts, dates and merchant text are kept.
 *
 *   IBANs            -> checksum-valid fakes with bank code ANON, same country and length
 *   card numbers     -> full PANs and the digits next to masks ("****4412", "card 4412") get fake digits
 *   names            -> the account holder ("Titular: ..."), every name in --names, people named in Beneficiar /
 *                       Ordonator / Platitor fields, one-word names and codes after a name too (organisations are kept and listed) and the bank officers who
 *                       sign each page (the line above "Sef Serviciu ...") become PERSON_1, PERSON_2, ...
 *   associations     -> an owners' association keeps "Asociatia"; its block or street becomes BLOCK_1, ...
 *   CNP              -> 13 fake digits
 *   emails, phones   -> person1@example.invalid, 0700xxxxxx
 *   long references  -> digit runs of 10+ (not CNPs or phone numbers) get fake digits of the same length
 *
 * With the same --seed, the same original always maps to the same fake (across files and runs), so overlapping
 * exports still overlap. Without a seed a random one is used. No mapping is ever written anywhere.
 *
 * Automatic detection cannot find every personal detail. ALWAYS read the report and the output before sharing.
 */

import java.io.IOException;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

public class Anonymize {

    static final String FAKE_BANK = "ANON";

    public static void main(String[] args) throws Exception {
        Map<String, String> opt = options(args);
        if (!opt.containsKey("in") || !opt.containsKey("out")) {
            System.err.println("usage: java tools/Anonymize.java --in <raw export> --out <anonymized file> "
                    + "[--names <file, one name per line>] [--seed <private phrase>] [--encoding <charset>]");
            System.exit(2);
        }
        Path in = Path.of(opt.get("in")).toAbsolutePath().normalize();
        Path out = Path.of(opt.get("out")).toAbsolutePath().normalize();
        if (in.equals(out)) {
            fail("--out must differ from --in; the raw export is never modified");
        }
        for (Path dir = in.getParent(); dir != null; dir = dir.getParent()) {
            if (Files.exists(dir.resolve(".git"))) {
                System.err.println("WARNING: the raw export is inside a git repository (" + dir
                        + "). Move it outside so it can never be committed.");
                break;
            }
        }

        byte[] raw = Files.readAllBytes(in);
        Charset charset = opt.containsKey("encoding") ? Charset.forName(opt.get("encoding")) : detect(raw);
        String text = decode(raw, charset);

        String seed = opt.get("seed");
        if (seed == null) {
            byte[] r = new byte[24];
            new SecureRandom().nextBytes(r);
            seed = HexFormat.of().formatHex(r);
            System.err.println("NOTE: no --seed given, using a random one: fakes will differ between runs and files."
                    + " Pass the same private --seed to keep overlapping exports consistent.");
        }
        List<String> names = new ArrayList<>();
        if (opt.containsKey("names")) {
            for (String line : Files.readAllLines(Path.of(opt.get("names")), StandardCharsets.UTF_8)) {
                if (!line.isBlank() && !line.strip().startsWith("#")) {
                    names.add(line.strip());
                }
            }
        }

        var anonymizer = new Anonymizer(seed, names);
        String result = anonymizer.run(text);

        Files.createDirectories(out.getParent());
        Files.write(out, encode(result, charset));

        System.out.println(anonymizer.report(charset, out));
    }

    /** The replacements, in order. Package-private pieces are exercised by the repository's tests. */
    static final class Anonymizer {

        private static final Pattern IBAN = Pattern.compile("\\b([A-Z]{2}\\d{2}(?: ?[A-Z0-9]){11,30})\\b");
        private static final Pattern PAN = Pattern.compile("(?<![\\dA-Za-z])(\\d{4}[ -]?\\d{4}[ -]?\\d{4}[ -]?\\d{1,7})(?!\\d)");
        private static final Pattern MASK_DIGITS = Pattern.compile("(?<!\\d)((?:\\d{0,6})[*Xx•]{2,}[ *Xx•]*)(\\d{4})(?!\\d)");
        private static final Pattern CARD_DIGITS = Pattern.compile("(?i)(\\bcard\\s*(?:nr\\.?|no\\.?)?\\s*)(\\d{4})(?![ -]?\\d)");
        private static final Pattern CNP = Pattern.compile("(?<!\\d)([1-8]\\d{12})(?!\\d)");
        private static final Pattern EMAIL = Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");
        private static final Pattern PHONE = Pattern.compile("(?<![\\d+])(?:\\+40|0040|0)\\s?7\\d{2}[\\s.-]?\\d{3}[\\s.-]?\\d{3}(?!\\d)");
        private static final Pattern LONG_DIGITS = Pattern.compile("(?<![\\p{L}\\d.,])(\\d{10,})(?![\\d.,]\\d)");
        private static final Pattern MOBILE = Pattern.compile("(?:0040|40|0)?7\\d{8}");
        private static final Pattern HOLDER = Pattern.compile(
                "(?im)^([ \\t\"]*(?:titular(?: cont)?|nume(?: client)?|client|account holder|holder|name)[ \\t\"]*[:;,\\t]+[ \\t\"]*)([^;,\\t\"\\r\\n]+)");
        /** Bank fields that hold who paid or who was paid: a person's name unless it looks like an organisation. */
        private static final Pattern NAME_FIELD = Pattern.compile(
                "(?i)\\b(?:beneficiar|ordonator|pl[aAăĂ]titor|nume beneficiar|nume pl[aAăĂ]titor|nume ordonator|payee|payer)"
                        + "[ \\t]*:[ \\t]*([^,;\"\\t\\r\\n]+)");
        private static final Pattern ORGANISATION = Pattern.compile("(?i)\\b(?:SRL|SA|SCS|SNC|SCA|LTD|LIMITED|GMBH|AG|BV|NV"
                + "|INC|LLC|PLC|SAS|SPA|IFN|BANK|BANCA|ROMANIA|ASOCIATIA|FUNDATIA|PRIMARIA|DIRECTIA|MINISTERUL|UNIVERSITATEA"
                + "|SCOALA|LICEUL|GRADINITA|SPITALUL|CLINICA|CENTRUL|MEDICAL|HOSPITAL|ASIGURARI|INSURANCE|TRADING|SYSTEMS"
                + "|SERVICES|SERV|GROUP|HOLDING|COMPANY|INTERNATIONAL|TREZORERIA|ADMINISTRATIA|ANAF|CNAS)\\b");
        private static final Pattern PERSON_LIKE = Pattern.compile("[\\p{L}'-]+(?:[ .][\\p{L}'-]+){1,4}");
        /**
         * An owners' association says where the user lives: its block's code or street goes, "Asociatia" stays (housing).
         * One without a digit or "proprietari" / "locatari" is a charity or a club and is kept.
         */
        private static final Pattern ASSOCIATION = Pattern.compile(
                "(?i)(\\b(?:beneficiar|ordonator|pl[aAăĂ]titor|payee|payer)[ \\t]*:[ \\t]*(?:asocia[tTțȚţŢ]i[aAeE]|asoc\\.?)[ \\t]+)([^,;\"\\t\\r\\n]+)");
        private static final Pattern HOME = Pattern.compile("(?i).*(?:\\d|proprietari|locatari).*");
        /** "Ana": how people name those they pay often. Also a brand's shape, so the well-known ones are listed. */
        private static final Pattern ONE_WORD = Pattern.compile("\\p{L}[\\p{L}'-]{2,}");
        private static final Set<String> BRANDS = Set.of(("KAUFLAND LIDL CARREFOUR AUCHAN PROFI PENNY MEGAIMAGE SELGROS METRO CORA STARBUCKS "
                + "MCDONALDS KFC SPOTIFY NETFLIX DISNEY HBO APPLE GOOGLE MICROSOFT AMAZON EMAG "
                + "ALTEX FLANCO DEDEMAN HORNBACH IKEA JYSK DECATHLON TEMU VINTED OLX GLOVO "
                + "WOLT TAZZ BOLT UBER OMV PETROM MOL ROMPETROL LUKOIL SOCAR CATENA "
                + "SENSIBLU ENEL ENGIE EON PPC ELECTRICA HIDROELECTRICA DISTRIGAZ TERMOENERGETICA APANOVA DIGI "
                + "ORANGE VODAFONE TELEKOM UPC REVOLUT PAYPAL WISE NETOPIA PAYU ING BCR "
                + "BRD CEC RAIFFEISEN UNICREDIT TRANSILVANIA ALPHA EXIMBANK LIBRA GARANTI OTP ALLIANZ "
                + "GROUPAMA OMNIASIG GENERALI SIGNAL EUROINS SAMEDAY CARGUS DPD GLS METROREX STB "
                + "CFR TAROM RYANAIR BOOKING AIRBNB GHISEUL").split(" "));
        /** Not in the name of a shop ("Tranzactie la: FARMACIA ANA"); a one-word name is too common to replace there. */
        private static final String NOT_IN_A_SHOP = "(?<!Tranzactie la:[^\\r\\n]{1,200})";
        /** A page's signature block (ING): the officers' names are on the line above their titles, "Sef Serviciu ...". */
        private static final Pattern SIGNATURE = Pattern.compile("(?m)^([^\\r\\n]*)\\r?\\n[^\\r\\n]*(?:S|\u015E|\u0218)ef Serviciu");
        /**
         * Free-text memos typed by people (transfer details, messages): anything can be in them, first names included.
         * A quoted cell is taken up to its closing quote, so a comma inside a memo cannot leak the rest of it.
         */
        private static final Pattern MEMO = Pattern.compile(
                "(?i)(\"(?:detalii|details|mesaj|message|explicatii)[ \\t]*:[ \\t]*)([^\"\\r\\n]*)(?=\")"
                        + "|(\\b(?:detalii|details|mesaj|message|explicatii)[ \\t]*:[ \\t]*)([^,;\"\\t\\r\\n]*)");
        /**
         * A long memo wraps onto following lines without a "Key:" label (ING). Each such line after a scrubbed memo is
         * blanked; the ING parser skips detail lines with an empty text cell.
         */
        private static final Pattern MEMO_WRAP = Pattern.compile(
                "(?i)((?:detalii|details|mesaj|message|explicatii)[ \\t]*:[ \\t]*NOTE_\\d+[^\\r\\n]*\\r?\\n"
                        + "(?:,{3,}\\r?\\n)*,,,)(?:\"[^\"\\r\\n]*\"|[^,;:\"\\r\\n]+(?=[,;\\r\\n]|$))");
        /** Memos the bank writes itself, kept: ING's "Suma tranzactiei: 5.95 RON"; and an earlier run's NOTE_n. */
        private static final Pattern SYSTEM_MEMO = Pattern.compile("(?i)suma tranzactiei: [0-9.,]+ [A-Z]{3}|NOTE_\\d+");
        private static final Pattern TRANSFERISH = Pattern.compile(
                "(?i)transfer|catre|către|de la|beneficiar|ordonator|platitor|plătitor|p2p|revolut|incasare|încasare");

        private final Mac mac;
        private final List<String> names;
        private final Map<String, String> personOf = new LinkedHashMap<>();
        private final Map<String, Integer> counts = new TreeMap<>();
        private final Map<String, List<String>> examples = new TreeMap<>();
        private final Map<String, String> emailOf = new HashMap<>();
        private final Map<String, String> noteOf = new LinkedHashMap<>();
        private final List<String> keptCounterparties = new ArrayList<>();
        /** A name as written, with codes ("Ana Pop B2-A9") or a final dot: folded, to the name without them. */
        private final Map<String, String> writtenAs = new HashMap<>();
        private final Map<String, String> blockOf = new HashMap<>();
        private final Set<String> oneWord = new HashSet<>();
        /** The highest PERSON_n and NOTE_n already in the file, from an earlier run: new ones continue after them. */
        private int persons;
        private int notes;
        private int detectedNames;
        private String output = "";

        Anonymizer(String seed, List<String> names) throws Exception {
            mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(seed.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            this.names = new ArrayList<>(names);
        }

        String run(String text) {
            String s = text;
            persons = highest(s, "PERSON_");
            notes = highest(s, "NOTE_");
            // The holder's name is also looked for everywhere else (e.g. transfers to one's own accounts).
            Matcher h = HOLDER.matcher(s);
            while (h.find()) {
                String name = h.group(2).strip();
                if (!name.isEmpty() && !name.matches("PERSON_\\d+") && Iban.find(name) == null && names.stream().noneMatch(n -> n.equalsIgnoreCase(name))) {
                    names.add(0, name);
                }
            }
            int blocks = highest(s, "BLOCK_");
            s = replace(s, ASSOCIATION, "association", m -> {
                String value = m.group(2).strip();
                return value.matches("BLOCK_\\d+") || !HOME.matcher(value).matches() ? null
                        : m.group(1) + blockOf.computeIfAbsent(fold(value), k -> "BLOCK_" + (blocks + blockOf.size() + 1));
            });
            // Counterparty fields: people are replaced like listed names; organisations are kept and reported.
            Matcher f = NAME_FIELD.matcher(s);
            while (f.find()) {
                String value = f.group(1).strip();
                if (value.matches("PERSON_\\d+(?:/.*)?") || value.isEmpty()) {
                    continue;
                }
                String written = value.replaceFirst("/.*", "").strip(); // "Ana Pop/70829": a reference follows
                String person = person(written);
                if (person != null && !ORGANISATION.matcher(fold(value).replace(".", "")).find()) {
                    if (names.stream().noneMatch(n -> n.equalsIgnoreCase(person))) {
                        names.add(person);
                        detectedNames++;
                        if (!person.contains(" ")) {
                            oneWord.add(fold(person));
                        }
                    }
                    if (!written.equals(person) && writtenAs.putIfAbsent(fold(written), person) == null) {
                        names.add(written);
                    }
                } else if (!keptCounterparties.contains(value)) {
                    keptCounterparties.add(value);
                }
            }
            // Signature blocks: every name-like cell on the line above an officer's title.
            Matcher sig = SIGNATURE.matcher(s);
            while (sig.find()) {
                for (String cell : sig.group(1).split("[,;\\t]")) {
                    String value = cell.replace("\"", "").strip();
                    if (!value.isEmpty() && !value.matches("PERSON_\\d+") && PERSON_LIKE.matcher(value).matches()
                            && !ORGANISATION.matcher(fold(value).replace(".", "")).find()
                            && names.stream().noneMatch(n -> n.equalsIgnoreCase(value))) {
                        names.add(value);
                        detectedNames++;
                    }
                }
            }
            s = replace(s, MEMO, "memo", m -> {
                String prefix = m.group(1) != null ? m.group(1) : m.group(3);
                String value = (m.group(1) != null ? m.group(2) : m.group(4)).strip();
                if (value.isEmpty() || SYSTEM_MEMO.matcher(value).matches()) {
                    return null;
                }
                return prefix + noteOf.computeIfAbsent(fold(value), k -> "NOTE_" + (notes + noteOf.size() + 1));
            });
            for (String before = null; !s.equals(before); ) {
                before = s;
                s = replace(s, MEMO_WRAP, "memo", m -> m.group(1));
            }
            s = replace(s, IBAN, "IBAN", m -> {
                String original = m.group(1);
                return Iban.valid(original) ? fakeIban(original) : null;
            });
            s = replace(s, PAN, "card number", m -> {
                String digits = m.group(1).replaceAll("[ -]", "");
                return digits.length() >= 13 && digits.length() <= 19 && luhn(digits)
                        ? sameShape(m.group(1), digits("pan", digits, digits.length())) : null;
            });
            s = replace(s, MASK_DIGITS, "card digits", m -> m.group(1) + digits("card4", m.group(2), 4));
            s = replace(s, CARD_DIGITS, "card digits", m -> m.group(1) + digits("card4", m.group(2), 4));
            // Before CNPs and phones, and skipping their shapes, so no fake is ever replaced twice.
            s = replace(s, LONG_DIGITS, "long reference", m -> cnpValid(m.group(1)) || MOBILE.matcher(m.group(1)).matches()
                    ? null : digits("ref", m.group(1), m.group(1).length()));
            s = replace(s, CNP, "CNP", m -> cnpValid(m.group(1)) ? "0" + digits("cnp", m.group(1), 12) : null);
            s = replace(s, EMAIL, "email", m -> emailOf.computeIfAbsent(m.group().toLowerCase(Locale.ROOT),
                    e -> "person" + (emailOf.size() + 1) + "@example.invalid"));
            s = replace(s, PHONE, "phone", m -> "0700" + digits("phone", m.group().replaceAll("\\D", ""), 6));
            for (String name : names) {
                personOf.computeIfAbsent(fold(writtenAs.getOrDefault(fold(name), name)),
                        k -> "PERSON_" + (persons + personOf.size() + 1));
            }
            // Longest first: "Ana Pop B2-A9" before "Ana Pop" before "Ana".
            var longestFirst = new ArrayList<>(names);
            longestFirst.sort(Comparator.comparingInt((String n) -> n.strip().split("\\s+").length)
                    .thenComparingInt(String::length).reversed());
            for (String name : longestFirst) {
                String person = personOf.get(fold(writtenAs.getOrDefault(fold(name), name)));
                Pattern pattern = namePattern(name);
                s = replace(s, oneWord.contains(fold(name)) ? Pattern.compile(NOT_IN_A_SHOP + pattern.pattern()) : pattern,
                        "name", m -> person);
                String[] words = name.strip().split("\\s+");
                if (words.length == 2) {
                    s = replace(s, namePattern(words[1] + " " + words[0]), "name", m -> person);
                }
            }
            output = s;
            return s;
        }

        private static int highest(String text, String label) {
            Matcher m = Pattern.compile("\\b" + label + "(\\d{1,6})\\b").matcher(text);
            int max = 0;
            while (m.find()) {
                max = Math.max(max, Integer.parseInt(m.group(1)));
            }
            return max;
        }

        /** Who a counterparty field names, without codes ("B2-A9") and a final dot; null when it is not a person. */
        private static String person(String written) {
            var words = new ArrayList<String>();
            for (String word : written.split("\\s+")) {
                if (!word.matches(".*\\d.*")) {
                    words.add(word);
                }
            }
            String name = String.join(" ", words).replaceFirst("[ .,-]+$", "");
            boolean person = PERSON_LIKE.matcher(name).matches()
                    || ONE_WORD.matcher(name).matches() && !BRANDS.contains(fold(name));
            return person ? name : null;
        }

        private String replace(String text, Pattern p, String kind, Function<Matcher, String> replacement) {
            Matcher m = p.matcher(text);
            var out = new StringBuilder();
            while (m.find()) {
                String r = replacement.apply(m);
                if (r == null || r.equals(m.group())) {
                    m.appendReplacement(out, Matcher.quoteReplacement(m.group()));
                    continue;
                }
                counts.merge(kind, 1, Integer::sum);
                var ex = examples.computeIfAbsent(kind, k -> new ArrayList<>());
                String shown = peek(m.group()) + "  ->  " + r.strip();
                if (ex.size() < 5 && !ex.contains(shown)) {
                    ex.add(shown);
                }
                m.appendReplacement(out, Matcher.quoteReplacement(r));
            }
            return m.appendTail(out).toString();
        }

        /** Enough of the original to recognise it in the report, not enough to leak it. */
        private static String peek(String original) {
            String s = original.strip();
            return s.length() <= 6 ? s.charAt(0) + "..." : s.substring(0, 3) + "..." + s.substring(s.length() - 2);
        }

        String report(Charset charset, Path out) {
            var r = new StringBuilder();
            r.append("Anonymized ").append(out).append(" (").append(charset.name()).append(")\n\nReplaced:\n");
            if (counts.isEmpty()) {
                r.append("  nothing\n");
            }
            counts.forEach((kind, n) -> {
                r.append(String.format("  %-15s %d%n", kind, n));
                examples.getOrDefault(kind, List.of()).forEach(e -> r.append("      ").append(e).append('\n'));
            });
            if (!personOf.isEmpty()) {
                r.append("\nNames looked for: ").append(personOf.size())
                        .append(" (holder + --names; 'First Last' also matched as 'Last First')\n");
            }
            var leftovers = new ArrayList<String>();
            Matcher ib = IBAN.matcher(output);
            while (ib.find()) {
                if (!ib.group(1).replace(" ", "").substring(4, 8).equals(FAKE_BANK)) {
                    leftovers.add("IBAN-like text kept (checksum invalid?): " + peek(ib.group(1)));
                }
            }
            Matcher d = Pattern.compile("(?<![\\d.,])\\d{6,9}(?![\\d.,]\\d)").matcher(output);
            int digitRuns = 0;
            while (d.find()) {
                digitRuns++;
            }
            if (digitRuns > 0) {
                leftovers.add(digitRuns + " digit runs of 6-9 digits kept (store/terminal/invoice numbers?)");
            }
            if (detectedNames > 0) {
                r.append("\nNames found in Beneficiar/Ordonator fields and signature blocks, replaced everywhere: ").append(detectedNames).append('\n');
            }
            if (!keptCounterparties.isEmpty()) {
                r.append("\nKept as organisations (make sure none of these is a person; if one is, add it to --names):\n");
                keptCounterparties.stream().sorted().limit(200).forEach(k -> r.append("      ").append(k).append('\n'));
            }
            var transfers = output.lines().filter(l -> TRANSFERISH.matcher(l).find()).limit(40).toList();
            r.append("\nReview before sharing:\n");
            leftovers.forEach(l -> r.append("  - ").append(l).append('\n'));
            if (!transfers.isEmpty()) {
                r.append("  - these lines look like transfers; check them for names of people (add them to --names"
                        + " and run again):\n");
                transfers.forEach(l -> r.append("      ").append(l).append('\n'));
            }
            r.append("\nOpen the output file and read it before committing it. Nothing is ever uploaded by this tool.\n");
            return r.toString();
        }

        /** Deterministic fake digits for an original value (HMAC with the private seed). */
        String digits(String kind, String original, int length) {
            byte[] h = mac.doFinal((kind + "|" + original).getBytes(StandardCharsets.UTF_8));
            String d = new BigInteger(1, h).toString(10);
            while (d.length() < length) {
                d += new BigInteger(1, mac.doFinal(d.getBytes(StandardCharsets.UTF_8))).toString(10);
            }
            return d.substring(0, length);
        }

        String fakeIban(String original) {
            String compact = original.replace(" ", "").toUpperCase(Locale.ROOT);
            String country = compact.substring(0, 2);
            String bban = FAKE_BANK + digits("iban", compact, compact.length() - 8);
            int check = 98 - Iban.mod97(bban + country + "00");
            String fake = country + String.format("%02d", check) + bban;
            return original.contains(" ") ? fake.replaceAll("(.{4})(?!$)", "$1 ") : fake;
        }

        private static String sameShape(String shape, String digits) {
            var out = new StringBuilder();
            int i = 0;
            for (char c : shape.toCharArray()) {
                out.append(Character.isDigit(c) ? digits.charAt(i++) : c);
            }
            return out.toString();
        }

        /** A name matched as whole words, case- and diacritic-insensitive, any whitespace between words. */
        static Pattern namePattern(String name) {
            var p = new StringBuilder("(?<![\\p{L}\\d])");
            String[] words = name.strip().split("\\s+");
            for (int w = 0; w < words.length; w++) {
                if (w > 0) {
                    p.append("[\\s.,-]+");
                }
                for (char c : fold(words[w]).toCharArray()) {
                    p.append(switch (c) {
                        case 'A' -> "[AĂÂaăâ]";
                        case 'I' -> "[IÎiî]";
                        case 'S' -> "[SȘŞsșş]";
                        case 'T' -> "[TȚŢtțţ]";
                        default -> Character.isLetter(c)
                                ? "[" + c + Character.toLowerCase(c) + "]"
                                : Pattern.quote(String.valueOf(c));
                    });
                }
            }
            return Pattern.compile(p.append("(?![\\p{L}\\d])").toString());
        }

        static String fold(String s) {
            return Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}+", "").toUpperCase(Locale.ROOT);
        }

        static boolean luhn(String digits) {
            int sum = 0;
            for (int i = 0; i < digits.length(); i++) {
                int d = digits.charAt(digits.length() - 1 - i) - '0';
                if (i % 2 == 1) {
                    d = d * 2 > 9 ? d * 2 - 9 : d * 2;
                }
                sum += d;
            }
            return sum % 10 == 0;
        }

        static boolean cnpValid(String cnp) {
            if (cnp.length() != 13) {
                return false; // a CNP has exactly 13 digits (long references of 10+ digits are checked too)
            }
            String weights = "279146358279";
            int sum = 0;
            for (int i = 0; i < 12; i++) {
                sum += (cnp.charAt(i) - '0') * (weights.charAt(i) - '0');
            }
            int control = sum % 11 == 10 ? 1 : sum % 11;
            return control == cnp.charAt(12) - '0';
        }
    }

    /** Just enough IBAN logic for this standalone tool (the app has its own in ingest.parse.Iban). */
    static final class Iban {

        static boolean valid(String text) {
            String c = text.replace(" ", "").toUpperCase(Locale.ROOT);
            return c.matches("[A-Z]{2}\\d{2}[A-Z0-9]{11,30}") && mod97(c.substring(4) + c.substring(0, 4)) == 1;
        }

        static int mod97(String s) {
            var digits = new StringBuilder();
            for (char ch : s.toCharArray()) {
                digits.append(Character.isDigit(ch) ? String.valueOf(ch) : String.valueOf(ch - 'A' + 10));
            }
            return new BigInteger(digits.toString()).mod(BigInteger.valueOf(97)).intValue();
        }

        static String find(String text) {
            Matcher m = Pattern.compile("[A-Z]{2}\\d{2}[A-Z0-9 ]{11,}").matcher(text.toUpperCase(Locale.ROOT));
            return m.find() && valid(m.group()) ? m.group() : null;
        }
    }

    static Charset detect(byte[] raw) {
        try {
            StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(raw));
            return StandardCharsets.UTF_8;
        } catch (CharacterCodingException e) {
            return Charset.forName("windows-1250"); // older Romanian bank exports
        }
    }

    static String decode(byte[] raw, Charset charset) throws CharacterCodingException {
        return charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(raw)).toString();
    }

    static byte[] encode(String text, Charset charset) throws CharacterCodingException {
        ByteBuffer b = charset.newEncoder().onUnmappableCharacter(CodingErrorAction.REPORT).encode(java.nio.CharBuffer.wrap(text));
        byte[] out = new byte[b.remaining()];
        b.get(out);
        return out;
    }

    static Map<String, String> options(String[] args) {
        var opt = new HashMap<String, String>();
        for (int i = 0; i + 1 < args.length; i += 2) {
            if (!args[i].startsWith("--")) {
                fail("unexpected argument " + args[i]);
            }
            opt.put(args[i].substring(2), args[i + 1]);
        }
        return opt;
    }

    static void fail(String message) {
        System.err.println(message);
        System.exit(2);
    }
}
