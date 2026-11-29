package com.avpuser.textextraction;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Line-level decision "power of ten vs. footnote marker" for {@code 10^N} produced by the geometric detector.
 * In {@link #decidesByLineContext} every {@code ^} of the input stands for a power restored from raised glyphs;
 * a {@code ^} typed in the source PDF is never changed ({@link #explicitCaretInSourceIsNeverChanged}).
 */
class TenPowerFootnoteDisambiguationTest {

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', value = {
            // power context — kept
            "Эритроциты 4,72 ×10^12/л 3,80 - 5,50 | Эритроциты 4,72 ×10^12/л 3,80 - 5,50",
            "Лейкоциты 5,56 ×10^9/л 4,00 - 9,00 | Лейкоциты 5,56 ×10^9/л 4,00 - 9,00",
            "Тромбоциты (PLT) 203 10^9/л 161 - 387 | Тромбоциты (PLT) 203 10^9/л 161 - 387",
            "1,95, 10^9/л 1,24 - 3,05 | 1,95, 10^9/л 1,24 - 3,05",
            "№1 Candida albicans 10^5 КОЕ/мл | №1 Candida albicans 10^5 КОЕ/мл",
            "Escherichia coli 10^6 КОЕ/мл < 10^5 | Escherichia coli 10^6 КОЕ/мл < 10^5",
            "Норма: < 10^4 | Норма: < 10^4",
            "Норма: до 10^3 | Норма: до 10^3",
            "ДНК ВПЧ 10^5 копий/мл | ДНК ВПЧ 10^5 копий/мл",
            "WBC count 2.5x10^3 per microliter | WBC count 2.5x10^3 per microliter",
            "Candida albicans 10^5 CFU/ml | Candida albicans 10^5 CFU/ml",
            "Аэробы 10^7 клеток | Аэробы 10^7 клеток",
            // multi-digit / signed exponents are never footnotes
            "10^12 and 10^-3 | 10^12 and 10^-3",
            "Множитель 10^12 | Множитель 10^12",
            "Константа 10^-3 | Константа 10^-3",
            // footnote markers after a bare result 10 — separated
            "Гомоцистеин 10^2 мкмоль/л 5 - 15 | Гомоцистеин 10 2 мкмоль/л 5 - 15",
            "ЛПНП 10^1 ммоль/л < 3,0 | ЛПНП 10 1 ммоль/л < 3,0",
            "Гомоцистеин 10^1 мкмоль/л   5 - 15 | Гомоцистеин 10 1 мкмоль/л   5 - 15",
            "Page1 10^5 | Page1 10 5",
            // "до" only as a separate word
            "Кдо 10^3 мг | Кдо 10 3 мг",
    })
    void decidesByLineContext(String in, String expected) {
        String restored = in.replace('^', TenPowerSuperscriptRewriter.RESTORED_POWER_MARK);
        assertEquals(expected, TenPowerSuperscriptRewriter.finishRestoredPowers(
                TenPowerSuperscriptRewriter.demoteFootnoteTenPowers(restored).text()));
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', value = {
            "Норма 10^3",
            "Результат 10^5",
            "10^3",
            "Гомоцистеин 10^2 мкмоль/л 5 - 15",
            "Page1 10^5",
    })
    void explicitCaretInSourceIsNeverChanged(String in) {
        TenPowerSuperscriptRewriter.Disambiguated d = TenPowerSuperscriptRewriter.demoteFootnoteTenPowers(in);
        assertEquals(in, TenPowerSuperscriptRewriter.finishRestoredPowers(d.text()));
        assertEquals(0, d.demoted());
    }

    @org.junit.jupiter.api.Test
    void explicitCaretOnLineCountsAsPowerContextForRestoredOne() {
        // "10^5" typed in the PDF + a restored 10⁶ on the same line: two powers, nothing demoted.
        String in = "E. coli 10" + TenPowerSuperscriptRewriter.RESTORED_POWER_MARK + "6 норма < 10^5";
        assertEquals("E. coli 10^6 норма < 10^5", TenPowerSuperscriptRewriter.finishRestoredPowers(
                TenPowerSuperscriptRewriter.demoteFootnoteTenPowers(in).text()));
    }
}
