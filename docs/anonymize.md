# Anonymizing a real statement for `samples/`

Real exports make the parser and merchant normalizer good. They must be anonymized **on your machine, before**
they are shared with anyone, including Claude or GitHub. `tools/Anonymize.java` does that locally, with plain Java
21 (no dependencies, no network).

## In the browser (easiest)

Open the app (or the public demo) at `#/anonymize`, pick the export, optionally add names and a seed, read the report,
and download the result. The file is read and processed in the browser: nothing is uploaded or stored, and the page
makes no network request with it (checked by an end-to-end test). The browser version writes exactly the same bytes as
the command-line tool for the same seed and names, so both can be mixed across exports.

## On the command line


1. Keep the raw export **outside** the repository, e.g. `~/Downloads/export.csv`. The tool warns if it is inside one.
2. Optional: write a names file **outside** the repository, one name per line, for people who appear in transfers
   (yourself, family, people you pay). `# comments` are allowed. "First Last" is also matched as "Last First", with or
   without diacritics. The account holder after "Titular:" / "Nume:" / "Client:" is found automatically.
3. Run, from the repository root:

   ```
   java tools/Anonymize.java --in ~/Downloads/export.csv --out samples/<bank>/<bank>-2026-01.csv \
        --names ~/names.txt --seed "a private phrase you reuse"
   ```

   Use the **same private seed** for every export of the same accounts: the same IBAN or name then maps to the same
   fake in every file, so overlapping exports still overlap. Never commit the seed or the names file.
4. **Read the report** it prints (every replacement, originals shown only partially) and the lines it asks you to
   review: transfer lines can contain names it does not know. Add those names to the names file and run again.
5. **Open the output file and read it.** Then commit only the output, and tell Claude the bank and file.

## What changes and what stays

| Replaced | With |
| --- | --- |
| IBANs (valid checksum) | fake IBAN: same country and length, bank code `ANON`, valid checksum |
| Card numbers (Luhn-valid) and the 4 digits next to masks / "card" | fake digits |
| Account holder, names from `--names`, people in Beneficiar / Ordonator / Plătitor fields, and the bank officers who sign each page (ING: the line above "Şef Serviciu …") | `PERSON_1`, `PERSON_2`, … |
| Free-text memos people type (Detalii / Details / Mesaj / Message / Explicatii), whole value; the bank's own "Suma tranzactiei: 5.95 RON" is kept | `NOTE_1`, `NOTE_2`, … (same text → same note) |
| The block or street of an owners' association in those fields ("Asociatia" + a code, or "… de proprietari …"); charities are kept | `Asociatia BLOCK_1`, … |
| Lines where such a note wraps (no `Key:` label, ING) | blanked |
| CNP (valid checksum) | 13 fake digits |
| Emails, Romanian mobile numbers | `person1@example.invalid`, `0700…` |
| Digit runs of 10+ (customer codes, references) | fake digits, same length |

Kept exactly: amounts, dates, merchant text, encoding, delimiter, quoting, preamble lines, line endings.

`SamplesGuardTest` fails the build if anything in `samples/` still holds a real-looking IBAN (anything but `ANON`
fakes and the documented example), a valid CNP, a real email or a card number.

A value of a Beneficiar / Ordonator / Plătitor field counts as a person when it has 1–5 words and no organisation marker
(SRL, SA, BANK, ASIGURARI, CLINICA, …). Words with digits after or between them ("Ana Pop B2-A9", an apartment) are
replaced with the name; "/reference" after it is not part of it. A single word is a person too ("Ana") unless it is one of
the well-known brands listed in the tool (Revolut, eMAG, Digi, …): another shop paid by transfer under a one-word name
becomes a `PERSON_n`, on purpose. A one-word name found this way is replaced everywhere except inside shop names
("Tranzactie la: FARMACIA ANA"). A file anonymized before can be run again: new people and notes are numbered after
the ones already in it. Everything kept as an organisation is listed in the
report: check that list for people and add any to the names list. The same test applies to the cells of a signature
block (the line right above an officer's title, "Şef Serviciu …").

## Limits

No tool finds every personal detail in free text. The names file, the report and your own read-through are part of
the process, not optional.
