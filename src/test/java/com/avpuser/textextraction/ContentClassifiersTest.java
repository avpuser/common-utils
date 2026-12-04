package com.avpuser.textextraction;

import com.avpuser.test.MockTest;
import org.junit.jupiter.api.Test;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Unit tests of the content-based helpers behind B1 ({@link UnmappedGlyphClassifier}) and B4 ({@link RasterTextDetector}). */
@MockTest
class ContentClassifiersTest {

    // ------------------------------------------------------------------ B1: provably decorative glyphs

    @Test
    void iconFontNamesAreRecognized() {
        assertTrue(UnmappedGlyphClassifier.isIconFontName("ABCDEF+Wingdings-Regular"));
        assertTrue(UnmappedGlyphClassifier.isIconFontName("ZapfDingbats"));
        assertTrue(UnmappedGlyphClassifier.isIconFontName("FontAwesome5Free-Solid"));
        assertTrue(UnmappedGlyphClassifier.isIconFontName("MaterialIcons-Regular"));
        assertFalse(UnmappedGlyphClassifier.isIconFontName("ABCDEF+ArialMT"));
        assertFalse(UnmappedGlyphClassifier.isIconFontName("TimesNewRomanPS-BoldMT"));
        assertFalse(UnmappedGlyphClassifier.isIconFontName("Lexicon-Regular"));
        assertFalse(UnmappedGlyphClassifier.isIconFontName(null));
    }

    // ------------------------------------------------------------------ B4: raster text-likeness

    private static BufferedImage white(int w, int h) {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, w, h);
        g.dispose();
        return img;
    }

    private static BufferedImage textImage(int w, int h, Color ink, String... lines) {
        BufferedImage img = white(w, h);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setColor(ink);
        g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 22));
        int y = 30;
        for (String l : lines) {
            g.drawString(l, 10, y);
            y += 34;
        }
        g.dispose();
        return img;
    }

    @Test
    void blackPrintedTableIsTextLike() {
        BufferedImage img = textImage(900, 160, new Color(15, 15, 15),
                "Ferritin        8       ng/mL     30 - 400",
                "Iron            5.2     umol/L    11.6 - 31.3",
                "Vitamin D       14      ng/mL     30 - 100");
        RasterTextDetector.Result r = RasterTextDetector.analyze(img);
        assertTrue(r.textLike(), r.toString());
        assertTrue(r.textLines() >= 3, r.toString());
    }

    @Test
    void singlePrintedRowIsTextLike() {
        assertTrue(RasterTextDetector.analyze(textImage(900, 45, Color.BLACK, "Ferritin   8   ng/mL   30 - 400")).textLike());
    }

    @Test
    void gridLinesDoNotHidePrintedText() {
        BufferedImage img = textImage(900, 160, Color.BLACK,
                "Glucose   5.1   mmol/L   3.9 - 6.1", "Urea   5.4   mmol/L   2.8 - 7.2", "Sodium   140   mmol/L   136 - 145");
        Graphics2D g = img.createGraphics();
        g.setColor(Color.BLACK);
        for (int x : new int[]{2, 300, 500, 700, 897}) g.drawLine(x, 0, x, 159);
        for (int y : new int[]{1, 40, 74, 108, 158}) g.drawLine(0, y, 899, y);
        g.dispose();
        assertTrue(RasterTextDetector.analyze(img).textLike());
    }

    @Test
    void coloredSealIsNotTextLike() {
        BufferedImage img = white(300, 300);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setColor(new Color(40, 70, 170));
        g.setStroke(new BasicStroke(6));
        g.drawOval(10, 10, 280, 280);
        g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 26));
        g.drawString("FOR DOCUMENTS", 40, 155);
        g.dispose();
        RasterTextDetector.Result r = RasterTextDetector.analyze(img);
        assertFalse(r.textLike(), r.toString());
        assertTrue(r.why().equals("colored_ink") || r.why().equals("no_dark_ink"), r.toString());
    }

    @Test
    void blackSignatureStrokeIsNotTextLike() {
        BufferedImage img = white(420, 140);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setColor(new Color(25, 25, 25));
        g.setStroke(new BasicStroke(4, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        Path2D.Float p = new Path2D.Float();
        p.moveTo(20, 100);
        p.curveTo(60, 10, 100, 130, 150, 60);
        p.curveTo(190, 0, 230, 120, 260, 70);
        p.curveTo(300, 30, 340, 110, 400, 50);
        g.draw(p);
        g.dispose();
        assertFalse(RasterTextDetector.analyze(img).textLike());
    }

    @Test
    void inlineValueInkBoxExcludesWhiteMargin() {
        BufferedImage img = white(400, 48);
        Graphics2D g = img.createGraphics();
        g.setColor(Color.BLACK);
        g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 22));
        g.drawString("24.99", 8, 32);
        g.dispose();
        RasterTextDetector.Result r = RasterTextDetector.analyzeInlineValue(img);
        assertTrue(r.textLike(), r.toString());
        assertTrue(r.hasInkBounds(), r.toString());
        assertTrue(r.inkX1() < 0.5f, () -> "printed ink must not span the white padding, inkX1=" + r.inkX1());
        assertTrue(r.inkX1() - r.inkX0() < 0.45f, r.toString());
    }

    @Test
    void singleDigitIsAnInlineValueButNotAPastedTable() {
        BufferedImage img = textImage(140, 40, Color.BLACK, "8");
        RasterTextDetector.Result strict = RasterTextDetector.analyze(img);
        RasterTextDetector.Result inline = RasterTextDetector.analyzeInlineValue(img);
        assertFalse(strict.textLike(), strict.toString());
        assertTrue(inline.textLike(), inline.toString());
    }

    @Test
    void signatureStrokeIsNotAnInlineValue() {
        BufferedImage img = white(320, 80);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setColor(new Color(25, 25, 25));
        g.setStroke(new BasicStroke(3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        Path2D.Float p = new Path2D.Float();
        p.moveTo(16, 56);
        p.curveTo(48, 8, 80, 72, 112, 36);
        p.curveTo(144, 4, 176, 70, 210, 40);
        p.curveTo(240, 16, 270, 64, 304, 28);
        g.draw(p);
        g.dispose();
        assertFalse(RasterTextDetector.analyzeInlineValue(img).textLike());
    }

    @Test
    void blankAndTinyImagesAreNotTextLike() {
        assertFalse(RasterTextDetector.analyze(white(800, 300)).textLike());
        assertEquals("too_small", RasterTextDetector.analyze(white(20, 6)).why());
    }

    @Test
    void tightSingleDigitIsAnInlineValueButTooSmallForABlankPage() {
        BufferedImage img = tightDigit("5");
        assertTrue(img.getWidth() < 24, "width=" + img.getWidth());
        assertTrue(img.getWidth() >= 8, "width=" + img.getWidth());
        assertEquals("too_small", RasterTextDetector.analyze(img).why(), "blank-page detector keeps its 24 px floor");
        RasterTextDetector.Result inline = RasterTextDetector.analyzeInlineValue(img);
        assertTrue(inline.textLike(), inline.toString());
        assertEquals("too_small", RasterTextDetector.analyzeInlineValue(white(7, 16)).why());
    }

    /** One digit, almost no side padding. Vertical padding keeps the ink band inside the line test. */
    private static BufferedImage tightDigit(String value) {
        Font font = new Font(Font.SANS_SERIF, Font.BOLD, 17);
        BufferedImage probe = new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB);
        Graphics2D pg = probe.createGraphics();
        pg.setFont(font);
        FontMetrics fm = pg.getFontMetrics();
        int w = fm.stringWidth(value) + 2;
        int h = fm.getHeight() + 6;
        pg.dispose();
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, w, h);
        g.setColor(Color.BLACK);
        g.setFont(font);
        g.drawString(value, 1, 3 + fm.getAscent());
        g.dispose();
        return img;
    }
}
