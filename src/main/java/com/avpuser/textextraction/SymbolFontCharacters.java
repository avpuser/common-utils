package com.avpuser.textextraction;

import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.encoding.GlyphList;
import org.apache.pdfbox.pdmodel.font.encoding.SymbolEncoding;

import java.util.regex.Pattern;

/**
 * Characters of the Symbol font that reach the text as Private Use Area code points.
 *
 * <p>Word ("Insert → Symbol" with the Symbol font) and other Windows generators write the ToUnicode of
 * such glyphs as {@code U+F000 + code}: {@code µ} becomes U+F06D, {@code ≤} U+F0A3, {@code ±} U+F0B1.
 * For a font that <i>is</i> Symbol the code is its standard built-in encoding, so the original character
 * is recovered exactly through the Adobe glyph list — no guessing involved.</p>
 */
final class SymbolFontCharacters {

    /** Symbol and its common embedded names ("SymbolMT", "ABCDEF+Symbol", "Symbol,Bold"); not "Segoe UI Symbol". */
    private static final Pattern SYMBOL_FONT = Pattern.compile("(?i)^([A-Z]{6}\\+)?symbol(mt|ps)?([,\\-].*)?$");

    private SymbolFontCharacters() {
    }

    static boolean isPrivateUse(int cp) {
        return (cp >= 0xE000 && cp <= 0xF8FF) || (cp >= 0xF0000 && cp <= 0x10FFFD);
    }

    static boolean isSymbolFont(PDFont font) {
        return font != null && font.getName() != null && SYMBOL_FONT.matcher(font.getName()).matches();
    }

    /** Unicode text of a Symbol-font PUA code point (U+F020–U+F0FF), or null when the code has no glyph. */
    static String toUnicode(int cp) {
        if (cp < 0xF020 || cp > 0xF0FF) {
            return null;
        }
        String name = SymbolEncoding.INSTANCE.getName(cp - 0xF000);
        if (name == null || ".notdef".equals(name)) {
            return null;
        }
        String unicode = GlyphList.getAdobeGlyphList().toUnicode(name);
        if (unicode == null || unicode.isEmpty() || unicode.codePoints().anyMatch(SymbolFontCharacters::isPrivateUse)) {
            return null;
        }
        return unicode;
    }
}
