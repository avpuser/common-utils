package com.avpuser.textextraction;

import com.avpuser.test.MockTest;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Synthetic PDF fixtures for geometric {@code 10^N} reconstruction during native text extraction.
 */
@MockTest
class PdfTextExtractorTenPowerTest {

    private static final float BASE_SIZE = 10f;
    private static final float EXP_SIZE = 6f;
    private static final float RAISE = 5f;

    @Test
    void geometricTenPower_singleDigit_insertsCaret() throws Exception {
        byte[] pdf = createPdf(page -> {
            drawText(page, 50, 700, BASE_SIZE, "Candida albicans ");
            drawTenPower(page, 160, 700, "5");
            drawText(page, 175, 700, BASE_SIZE, " CFU/ml");
        });
        String text = extractRequired(pdf);
        assertTrue(text.contains("10^5"), text);
        assertFalse(text.contains("105"), text);
    }

    @Test
    void geometricTenPower_multiDigitAndNegative_insertsCaret() throws Exception {
        byte[] pdf = createPdf(page -> {
            drawTenPower(page, 50, 720, "12");
            drawText(page, 90, 720, BASE_SIZE, " and ");
            drawTenPower(page, 120, 720, "-3");
        });
        String text = extractRequired(pdf);
        assertTrue(text.contains("10^12"), text);
        assertTrue(text.contains("10^-3"), text);
    }

    @Test
    void flatNumber105_unchanged() throws Exception {
        byte[] pdf = createPdf(page -> drawText(page, 50, 700, BASE_SIZE, "result 105 CFU/ml"));
        String text = extractRequired(pdf);
        assertTrue(text.contains("105"), text);
        assertFalse(text.contains("10^5"), text);
    }

    @Test
    void documentNumber_unchanged() throws Exception {
        byte[] pdf = createPdf(page -> drawText(page, 50, 700, BASE_SIZE,
                "Lab order number 1050000001 must stay a flat identifier."));
        String text = extractRequired(pdf);
        assertTrue(text.contains("1050000001"), text);
        assertFalse(text.contains("^"), text);
    }

    @Test
    void footnoteAfterWord_unchanged() throws Exception {
        byte[] pdf = createPdf(page -> {
            drawText(page, 50, 700, BASE_SIZE, "albicans");
            drawRaised(page, 95, 700, "1");
        });
        String text = extractRequired(pdf);
        assertTrue(text.contains("albicans"), text);
        assertTrue(text.contains("1"), text);
        assertFalse(text.contains("^"), text);
    }

    @Test
    void multiPage_preservesPowersAndFlatNumbers() throws Exception {
        byte[] pdf;
        try (PDDocument document = new PDDocument()) {
            PDPage page1 = new PDPage(PDRectangle.A4);
            document.addPage(page1);
            try (PDPageContentStream content = new PDPageContentStream(document, page1)) {
                PageDraw page = new PageDraw(content);
                drawText(page, 50, 700, BASE_SIZE, "Page1 ");
                drawTenPower(page, 90, 700, "5");
                // A bare single-digit 10^N needs power context (count unit), otherwise it is a footnote.
                drawText(page, 105, 700, BASE_SIZE, " CFU/ml");
            }
            PDPage page2 = new PDPage(PDRectangle.A4);
            document.addPage(page2);
            try (PDPageContentStream content = new PDPageContentStream(document, page2)) {
                PageDraw page = new PageDraw(content);
                drawText(page, 50, 700, BASE_SIZE, "Page2 flat 105 and order 1050000001");
            }
            pdf = toBytes(document);
        }
        String text = extractRequired(pdf);
        assertTrue(text.contains("10^5"), text);
        assertTrue(text.contains("105"), text);
        assertTrue(text.contains("1050000001"), text);
        // Flat 105 on page 2 must not become 10^5; the only caret form is from page 1.
        assertTrue(text.indexOf("10^5") == text.lastIndexOf("10^5"), text);
    }

    @Test
    void mantissaTimesGeometricTenPower_insertsCaret() throws Exception {
        byte[] pdf = createPdf(page -> {
            drawText(page, 50, 700, BASE_SIZE, "WBC count 2.5x");
            float prefix = page.font.getStringWidth("WBC count 2.5x") / 1000f * BASE_SIZE;
            drawTenPower(page, 50 + prefix, 700, "3");
            drawText(page, 50 + prefix + 40, 700, BASE_SIZE, " per microliter");
        });
        String text = extractRequired(pdf);
        assertTrue(text.contains("10^3"), text);
        assertTrue(text.contains("2.5x10^3") || text.contains("2.5x 10^3") || text.matches("(?s).*2\\.5x\\s*10\\^3.*"), text);
    }

    @Test
    void ordinaryTextWithoutTenPower_matchesStockPdfBox() throws Exception {
        byte[] pdf = createPdf(page -> {
            drawText(page, 50, 720, BASE_SIZE,
                    "Patient glucose is 5.2 mmol/L and cholesterol is 4.8 mmol/L.");
            drawText(page, 50, 700, BASE_SIZE,
                    "Order 1050000001 remains a flat document number.");
            drawText(page, 50, 680, BASE_SIZE,
                    "Reference note albicans1 should not gain a caret.");
        });
        assertMatchesStockPdfBox(pdf);
    }

    @Test
    void trailingPlainTenWithoutSuperscript_matchesStockPdfBox() throws Exception {
        // Fragment ends with bare "10" and no raised exponent follows — PDFBox text must be kept.
        byte[] pdf = createPdf(page -> {
            drawText(page, 50, 720, BASE_SIZE, "Dilution factor is exactly 10");
            drawText(page, 50, 700, BASE_SIZE, "Next line has no raised digits after the ten.");
        });
        assertMatchesStockPdfBox(pdf);
        String actual = extractRequired(pdf);
        assertTrue(actual.contains("exactly 10"), actual);
        assertFalse(actual.contains("10^"), actual);
    }

    @Test
    void explicitCaretPowersInSource_withoutUnitsOnLine_areKeptVerbatim() throws Exception {
        // "^" typed in the PDF is the author's notation, not a restored superscript: never demoted.
        byte[] pdf = createPdf(page -> {
            drawText(page, 50, 720, BASE_SIZE, "Result 10^5");
            drawText(page, 50, 700, BASE_SIZE, "Norma 10^3");
            drawText(page, 50, 680, BASE_SIZE, "10^3");
        });
        String text = extractRequired(pdf);
        assertTrue(text.contains("Result 10^5"), text);
        assertTrue(text.contains("Norma 10^3"), text);
        assertFalse(text.contains("10 5") || text.contains("10 3"), text);
        assertFalse(text.contains("\uFDD0"), text);
        try (PDDocument document = Loader.loadPDF(pdf)) {
            assertEquals(normalizeNewlines(new PDFTextStripper().getText(document)).trim(),
                    normalizeNewlines(text).trim());
        }
    }

    @Test
    void raisedFootnoteAfterIntegerTen_withoutPowerContext_isSeparatedNotPower() throws Exception {
        // "Гомоцистеин 10²" with footnote 2 — the value is 10, not 100.
        byte[] pdf = createPdf(page -> {
            drawText(page, 50, 700, BASE_SIZE, "Homocysteine ");
            drawTenPower(page, 130, 700, "2");
            drawText(page, 160, 700, BASE_SIZE, " umol/L 5 - 15");
        });
        String text = extractRequired(pdf);
        assertFalse(text.contains("10^2"), text);
        assertFalse(text.contains("102"), text);
        assertTrue(text.contains("10 2"), text);
    }

    @Test
    void raisedFootnoteAfterDecimalComma_isNotInterpretedAsTenPower_andNotGlued() throws Exception {
        byte[] pdf = createPdf(page -> {
            drawText(page, 50, 700, BASE_SIZE, "Lipoprotein(a) 0,");
            float prefix = page.font.getStringWidth("Lipoprotein(a) 0,") / 1000f * BASE_SIZE;
            drawTenPower(page, 50 + prefix, 700, "1");
            drawText(page, 50 + prefix + 24, 700, BASE_SIZE, " g/L");
        });

        String text = extractRequired(pdf);
        assertFalse(text.contains("0,10^1"), text);
        assertFalse(text.contains("0,101"), text);
        assertTrue(text.contains("0,10 1") || text.contains("0,10\n1"), text);
    }

    @Test
    void raisedFootnoteAfterDecimalDot_isNotInterpretedAsTenPower_andNotGlued() throws Exception {
        byte[] pdf = createPdf(page -> {
            drawText(page, 50, 700, BASE_SIZE, "Lipoprotein(a) 0.");
            float prefix = page.font.getStringWidth("Lipoprotein(a) 0.") / 1000f * BASE_SIZE;
            drawTenPower(page, 50 + prefix, 700, "3");
            drawText(page, 50 + prefix + 24, 700, BASE_SIZE, " g/L");
        });

        String text = extractRequired(pdf);
        assertFalse(text.contains("0.10^3"), text);
        assertFalse(text.contains("0.103"), text);
        assertTrue(text.contains("0.10 3") || text.contains("0.10\n3"), text);
    }

    private static String extractRequired(byte[] pdf) {
        Optional<String> text = PdfTextExtractor.extractTextFromPdfBytes(pdf);
        assertTrue(text.isPresent(), "expected native text extraction to succeed");
        return text.get();
    }

    private static void assertMatchesStockPdfBox(byte[] pdf) throws IOException {
        String stock;
        try (PDDocument document = Loader.loadPDF(pdf)) {
            stock = new PDFTextStripper().getText(document);
        }
        String actual = extractRequired(pdf);
        assertEquals(normalizeNewlines(stock).trim(), normalizeNewlines(actual).trim());
        assertFalse(actual.contains("^"), actual);
    }

    private static String normalizeNewlines(String s) {
        return s.replace("\r\n", "\n").replace('\r', '\n');
    }

    @FunctionalInterface
    private interface PageConsumer {
        void accept(PageDraw page) throws IOException;
    }

    private static final class PageDraw {
        final PDPageContentStream content;
        final PDType1Font font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);

        PageDraw(PDPageContentStream content) {
            this.content = content;
        }
    }

    private static byte[] createPdf(PageConsumer consumer) throws IOException {
        try (PDDocument document = new PDDocument()) {
            PDPage page = new PDPage(PDRectangle.A4);
            document.addPage(page);
            try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                consumer.accept(new PageDraw(content));
            }
            return toBytes(document);
        }
    }

    private static byte[] toBytes(PDDocument document) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        document.save(out);
        return out.toByteArray();
    }

    private static void drawText(PageDraw page, float x, float y, float size, String text) throws IOException {
        page.content.beginText();
        page.content.setFont(page.font, size);
        page.content.newLineAtOffset(x, y);
        page.content.showText(text);
        page.content.endText();
    }

    private static void drawTenPower(PageDraw page, float x, float y, String exponent) throws IOException {
        drawText(page, x, y, BASE_SIZE, "10");
        float width10 = page.font.getStringWidth("10") / 1000f * BASE_SIZE;
        drawRaisedAt(page, x + width10, y, exponent);
    }

    private static void drawRaised(PageDraw page, float x, float y, String text) throws IOException {
        drawRaisedAt(page, x, y, text);
    }

    private static void drawRaisedAt(PageDraw page, float x, float y, String text) throws IOException {
        // Content-stream Y grows upward: raise by increasing Y.
        drawText(page, x, y + RAISE, EXP_SIZE, text);
    }

}
