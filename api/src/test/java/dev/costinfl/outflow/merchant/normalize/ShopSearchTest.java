package dev.costinfl.outflow.merchant.normalize;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** CP9.4: only a shop's name and city may be searched for on the web. */
class ShopSearchTest {

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "Cumparare POS: ALEX DECOR SRL RO BUCURESTI | ALEX DECOR SRL | Alex Decor Srl Bucuresti",
            "Cumparare POS: 5 TO GO RO BUCURESTI | 5 TO GO | 5 To Go Bucuresti",
            "Cumparare POS: ADY ACTIV COM RO MUNICIPIUL BU | ADY ACTIV COM | Ady Activ Com Bucuresti",
            "Cumparare POS: NTP*magazin.ro RO CLUJ-NAPOCA | NTP*magazin.ro | Magazin.ro Cluj-napoca",
            "Cumparare POS: AMZN Mktp DE*NL10J69X4 LU AMAZON.DE | AMZN Mktp DE*NL10J69X4 | Amzn Mktp De Amazon.de",
            "Cumparare POS: STUDIO US 4029357733 | STUDIO | Studio",
            "Cumparare POS: BRUTARIA BUCURESTI RO BUCURESTI | BRUTARIA BUCURESTI | Brutaria Bucuresti",
            "Cumparare POS: AIRLINE-COMX12ABC IE DUBLIN | AIRLINE-COMX12ABC | Airline Dublin",
            "Cumparare POS: PUBLIC RECO QABCDKK75 RO BUCURESTI | PUBLIC RECO QABCDKK75 | Public Reco Bucuresti",
            "Cumparare POS: www.shop.ro/order RO HTTP://WWW.S | www.shop.ro/order | Www.shop.ro",
            "Cumparare POS: 1MINUTE HERMES C3 RO BUCURESTI | 1MINUTE HERMES C3 | 1minute Hermes C3 Bucuresti",
            "CUMPARARE POS LIDL 123 BUCURESTI RO | '' | Lidl Bucuresti"})
    void aCardPurchaseGivesTheShopAndItsCity(String description, String counterparty, String search) {
        assertThat(ShopSearch.of(description, counterparty.isEmpty() ? null : counterparty)).contains(search);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "Transfer Home'Bank Beneficiar: ION POPESCU",
            "Incasare: ION POPESCU",
            "TRANSFER CATRE ION POPESCU",
            "Tranzactie Round Up",
            "Retragere numerar: ATM ING RO BUCURESTI",
            "CUMPARARE POS PAYPAL *IONPOPESCU",
            "Cumparare POS: Revolut**1234* IE Dublin",
            "Plata debit direct ENEL",
            "CUMPARARE POS 12.03.2026 49.99 RON"})
    void nothingForPeopleAccountsOrNoName(String description) {
        assertThat(ShopSearch.of(description, null)).isEmpty();
    }

    @Test
    void amountsDatesCardsAndReferencesStayHome() {
        assertThat(ShopSearch.of("PLATA CARD BRUTARIA 49.99 RON 12.03.2026 10:45 CARD ****4412 RO49AAAA1B31007593840000 REF12345 12 LEI", null))
                .contains("Brutaria");
    }
}
