package com.avpuser.textextraction;

import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDVectorFont;

import java.awt.geom.GeneralPath;
import java.awt.geom.Rectangle2D;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Decides whether a drawn glyph that has <b>no usable Unicode</b> (PDFBox drops it from composite-font
 * text) can be proven decorative. Everything else is potential content — a digit of a result, the
 * "мк" of "мкмоль/л", a decimal point, a minus, an abnormality arrow — because a silently lost glyph
 * is worse than an OCR call.
 *
 * <p>Only two kinds of evidence are reliable without OCR:</p>
 * <ol>
 *     <li>invisible glyph — empty outline (unmapped spaces of broken subsets);</li>
 *     <li>a dedicated icon/dingbat font by name (ZapfDingbats, Wingdings, FontAwesome…).</li>
 * </ol>
 * <p>Deliberately <i>not</i> used: glyph count/ratio thresholds (one lost digit is a lost value) and
 * outline shape (a bullet "•" and a decimal point "." or a minus "−" are indistinguishable blobs).
 * The embedded font's own cmap is not consulted either: when it exists PDFBox already derives Unicode
 * from it, so such glyphs never reach this class; subset fonts usually drop it.</p>
 */
final class UnmappedGlyphClassifier {

    private static final Pattern ICON_FONT = Pattern.compile(
            "(zapfdingbats|dingbat|wingdings|webdings|marlett|fontawesome|font ?awesome|materialicons|material ?symbols"
                    + "|material-?icons|segoe ?mdl2|segoe ?fluent|icomoon|glyphicons|bootstrap-?icons|ionicons)");

    private UnmappedGlyphClassifier() {
    }

    /** True only when the glyph is provably decorative; false means "potential content". */
    static boolean isProvablyDecorative(PDFont font, int code) {
        if (font == null) {
            return false;
        }
        return isInvisible(font, code) || isIconFontName(font.getName());
    }

    static boolean isIconFontName(String name) {
        if (name == null) {
            return false;
        }
        String base = name.replaceFirst("^[A-Z]{6}\\+", "").toLowerCase(Locale.ROOT);
        return ICON_FONT.matcher(base).find();
    }

    private static boolean isInvisible(PDFont font, int code) {
        if (!(font instanceof PDVectorFont vector)) {
            return false;
        }
        try {
            GeneralPath path = vector.getPath(code);
            if (path == null) {
                return false; // unknown — do not assume invisible
            }
            Rectangle2D b = path.getBounds2D();
            return b.isEmpty() || b.getWidth() <= 0 || b.getHeight() <= 0;
        } catch (Exception e) {
            return false;
        }
    }
}
