package com.avpuser.textextraction;

import org.apache.pdfbox.text.TextPosition;

import java.util.ArrayList;
import java.util.List;

/**
 * Inserts {@code ^} before geometrically raised digit runs that follow a literal base {@code 10}.
 * Does not alter flat numbers, footnotes after non-{@code 10} tokens, or other bases.
 */
final class TenPowerSuperscriptRewriter {

    /** Raised glyph font size relative to the base {@code 10}. */
    static final float MIN_FONT_RATIO = 0.45f;
    static final float MAX_FONT_RATIO = 0.80f;
    /** Minimum upward shift of the exponent baseline (PDFBox Y grows downward). */
    static final float MIN_RAISE_RATIO = 0.25f;
    /** Max |Δy| / |Δfs| between the {@code 1} and {@code 0} of the base. */
    private static final float BASE_Y_TOLERANCE_RATIO = 0.15f;
    private static final float BASE_FS_TOLERANCE_RATIO = 0.15f;

    /**
     * Written instead of {@code ^} for a power restored from raised glyphs, so the page-level footnote pass
     * ({@link #demoteFootnoteTenPowers}) can tell it from a {@code ^} typed in the source PDF ("10^5"), which
     * is never changed. {@link #finishRestoredPowers} turns it into {@code ^} before the text leaves the stripper.
     * U+FDD0 is a Unicode noncharacter, reserved for program-internal use and never real text (unlike control
     * characters, which broken ToUnicode maps do produce).
     */
    static final char RESTORED_POWER_MARK = '\uFDD0';
    static final String RESTORED_TEN_POWER = "10" + RESTORED_POWER_MARK;

    private TenPowerSuperscriptRewriter() {
    }

    /**
     * True when this chunk may contain a geometric {@code 10^N} (or a trailing base that the next
     * chunk could complete). When false, callers should keep PDFBox's original {@code text}.
     */
    static boolean mayNeedRewrite(List<TextPosition> positions) {
        if (positions == null || positions.isEmpty()) {
            return false;
        }
        for (int i = 0; i < positions.size(); i++) {
            if (hasTenPowerAt(positions, i)) {
                return true;
            }
        }
        for (int i = 1; i < positions.size(); i++) {
            if (needsFootnoteSeparation(positions.get(i - 1), positions.get(i))) {
                return true;
            }
        }
        // Trailing bare "10" may join a raised exponent in the next writeString (font-size split).
        int n = positions.size();
        return n >= 2 && isIncompleteTenBasePrefix(positions, n - 2);
    }

    /**
     * Rewrites a contiguous run of text positions. Trailing incomplete base {@code 1}/{@code 10}
     * that might still receive an exponent is returned in {@link Result#pending()}.
     */
    static Result rewrite(List<TextPosition> positions) {
        if (positions == null || positions.isEmpty()) {
            return Result.empty();
        }
        StringBuilder out = new StringBuilder(positions.size() + 4);
        int i = 0;
        while (i < positions.size()) {
            int matched = tryMatchTenPower(positions, i, out);
            if (matched > 0) {
                i += matched;
                continue;
            }
            // Hold trailing "10" that may continue with a raised exponent in the next chunk.
            int remaining = positions.size() - i;
            if (remaining == 2 && isIncompleteTenBasePrefix(positions, i)) {
                return new Result(out.toString(), new ArrayList<>(positions.subList(i, positions.size())));
            }
            appendWithFootnoteSeparation(out, positions, i);
            i++;
        }
        return new Result(out.toString(), List.of());
    }

    private static boolean hasTenPowerAt(List<TextPosition> positions, int start) {
        StringBuilder discard = new StringBuilder();
        return tryMatchTenPower(positions, start, discard) > 0;
    }

    static String flush(List<TextPosition> pending) {
        if (pending == null || pending.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder(pending.size());
        for (TextPosition tp : pending) {
            appendUnicode(out, tp);
        }
        return out.toString();
    }

    /**
     * @return number of consumed positions, or 0 if no match at {@code start}
     */
    private static int tryMatchTenPower(List<TextPosition> positions, int start, StringBuilder out) {
        if (start + 2 >= positions.size()) {
            return 0;
        }
        TextPosition one = positions.get(start);
        TextPosition zero = positions.get(start + 1);
        if (!isAsciiDigit(one, '1') || !isAsciiDigit(zero, '0')) {
            return 0;
        }
        if (!sameBaselineBand(one, zero)) {
            return 0;
        }
        if (start > 0 && isSameBandDigit(positions.get(start - 1), one)) {
            // Part of a longer flat number (e.g. 110…); not a bare base-10 power.
            return 0;
        }
        boolean decimalValuePrefix = isDecimalValuePrefix(positions, start);
        float baseFs = averageFontSize(one, zero);
        float baseY = averageY(one, zero);
        int expStart = start + 2;
        int expEnd = expStart;
        boolean seenDigit = false;
        while (expEnd < positions.size()) {
            TextPosition tp = positions.get(expEnd);
            if (!isRaisedExponentGlyph(tp, baseY, baseFs, !seenDigit && expEnd == expStart)) {
                break;
            }
            char ch = primaryChar(tp);
            if (isExponentSign(ch)) {
                if (seenDigit || expEnd != expStart) {
                    break;
                }
            } else if (ch >= '0' && ch <= '9') {
                seenDigit = true;
            } else {
                break;
            }
            expEnd++;
        }
        if (!seenDigit || expEnd == expStart) {
            return 0;
        }
        if (decimalValuePrefix) {
            // "0,10¹" / "0.10¹" — keep source notation as a footnote marker, avoid automatic power conversion.
            out.append("10 ");
            for (int j = expStart; j < expEnd; j++) {
                out.append(primaryChar(positions.get(j)));
            }
            return expEnd - start;
        }
        out.append(RESTORED_TEN_POWER);
        for (int j = expStart; j < expEnd; j++) {
            out.append(primaryChar(positions.get(j)));
        }
        return expEnd - start;
    }

    private static boolean isIncompleteTenBasePrefix(List<TextPosition> positions, int start) {
        if (positions.size() - start != 2) {
            return false;
        }
        TextPosition one = positions.get(start);
        TextPosition zero = positions.get(start + 1);
        return isAsciiDigit(one, '1') && isAsciiDigit(zero, '0') && sameBaselineBand(one, zero)
                && (start == 0 || !isSameBandDigit(positions.get(start - 1), one));
    }

    private static boolean isRaisedExponentGlyph(TextPosition tp, float baseY, float baseFs, boolean allowSign) {
        if (tp == null || baseFs <= 0f) {
            return false;
        }
        char ch = primaryChar(tp);
        if (ch >= '0' && ch <= '9') {
            // ok
        } else if (allowSign && isExponentSign(ch)) {
            // ok
        } else {
            return false;
        }
        float fs = tp.getFontSizeInPt();
        if (fs <= 0f) {
            return false;
        }
        float ratio = fs / baseFs;
        if (ratio < MIN_FONT_RATIO || ratio > MAX_FONT_RATIO) {
            return false;
        }
        // PDFBox text Y grows downward: raised glyphs have smaller Y.
        float raise = baseY - tp.getYDirAdj();
        return raise >= MIN_RAISE_RATIO * baseFs;
    }

    /**
     * True when the candidate base "10" is part of a decimal value (e.g. "0,10" / "0.10").
     * Raised trailing digits there are usually footnotes and must not be treated as powers of ten.
     */
    private static boolean isDecimalValuePrefix(List<TextPosition> positions, int start) {
        if (start < 2) {
            return false;
        }
        char sep = primaryChar(positions.get(start - 1));
        if (sep != '.' && sep != ',') {
            return false;
        }
        return isAsciiDigit(primaryChar(positions.get(start - 2)));
    }

    private static boolean sameBaselineBand(TextPosition a, TextPosition b) {
        float fs = Math.max(a.getFontSizeInPt(), b.getFontSizeInPt());
        if (fs <= 0f) {
            return false;
        }
        if (Math.abs(a.getYDirAdj() - b.getYDirAdj()) > BASE_Y_TOLERANCE_RATIO * fs) {
            return false;
        }
        return Math.abs(a.getFontSizeInPt() - b.getFontSizeInPt()) <= BASE_FS_TOLERANCE_RATIO * fs;
    }

    private static boolean isSameBandDigit(TextPosition candidate, TextPosition base) {
        if (candidate == null) {
            return false;
        }
        char ch = primaryChar(candidate);
        if (ch < '0' || ch > '9') {
            return false;
        }
        return sameBaselineBand(candidate, base);
    }

    private static boolean isAsciiDigit(TextPosition tp, char expected) {
        return primaryChar(tp) == expected;
    }

    private static boolean isAsciiDigit(char ch) {
        return ch >= '0' && ch <= '9';
    }

    private static boolean isExponentSign(char ch) {
        return ch == '-' || ch == '+' || ch == '\u2212';
    }

    private static char primaryChar(TextPosition tp) {
        String u = tp.getUnicode();
        if (u == null || u.isEmpty()) {
            return '\0';
        }
        return u.charAt(0);
    }

    private static void appendUnicode(StringBuilder out, TextPosition tp) {
        String u = tp.getUnicode();
        if (u != null && !u.isEmpty()) {
            out.append(u);
        }
    }

    private static void appendWithFootnoteSeparation(StringBuilder out, List<TextPosition> positions, int i) {
        if (i > 0) {
            if (needsFootnoteSeparation(positions.get(i - 1), positions.get(i))) {
                out.append(' ');
            }
        }
        appendUnicode(out, positions.get(i));
    }

    static boolean needsFootnoteSeparation(TextPosition prev, TextPosition cur) {
        char prevCh = primaryChar(prev);
        char curCh = primaryChar(cur);
        if (!isAsciiDigit(prevCh) || !isAsciiDigit(curCh)) {
            return false;
        }
        // Conservative "raised marker" test independent of font-size reporting quirks.
        float h = Math.max(1f, Math.max(prev.getHeightDir(), cur.getHeightDir()));
        float prevFs = Math.max(1f, prev.getFontSizeInPt());
        float curFs = cur.getFontSizeInPt();
        boolean raisedByY = (prev.getYDirAdj() - cur.getYDirAdj()) >= 0.2f * h;
        boolean smallerByFont = curFs > 0f && curFs <= 0.8f * prevFs;
        return raisedByY || smallerByFont;
    }

    private static float averageFontSize(TextPosition a, TextPosition b) {
        return (a.getFontSizeInPt() + b.getFontSizeInPt()) / 2f;
    }

    private static float averageY(TextPosition a, TextPosition b) {
        return (a.getYDirAdj() + b.getYDirAdj()) / 2f;
    }

    // ---------- page-level disambiguation: power of ten vs. footnote marker ----------

    private static final java.util.regex.Pattern TEN_POWER =
            java.util.regex.Pattern.compile("(?<![0-9.,])10([\\^" + RESTORED_POWER_MARK + "])([+\\-−]?[0-9]+)");
    /** Characters that make a following {@code 10^N} a power: multiplication signs and comparisons. */
    private static final String POWER_PREFIX_CHARS = "×xхX*·⋅<>≤≥~";
    /** Count units that follow a power of ten (microbiology, PCR, cell counts); "/" covers "/л", "/мкл", "/мл". */
    private static final List<String> POWER_SUFFIXES = List.of(
            "/", "кое", "cfu", "коп", "copies", "гэ", "ge/", "клет", "cells", "кл/");

    /** Text after footnote disambiguation and how many raised markers were demoted. */
    record Disambiguated(String text, int demoted) {
    }

    /**
     * A raised single digit after a bare {@code 10} is ambiguous: {@code ×10⁹/л} is a power, while a result
     * {@code 10²} with footnote 2 ("метод ВЭЖХ") is the value 10. The geometric detector cannot tell them
     * apart, so the decision is taken on the line: a restored power (marked {@link #RESTORED_POWER_MARK})
     * stays a power only with power context — a single-digit exponent preceded by ×/x/*, a comparison sign
     * or "до", followed by a count unit ("/л", "КОЕ", "копий"…), or a line with another {@code 10^N}
     * (e.g. "10^6 КОЕ/мл < 10^5"). Otherwise it is written as {@code "10 N"}, the same separated form as
     * other raised footnotes. Multi-digit and signed exponents ({@code 10^12}, {@code 10^-3}) are never
     * footnotes, and a {@code ^} written in the source PDF is never touched. Restored marks are left in
     * the result; call {@link #finishRestoredPowers} afterwards.
     */
    static Disambiguated demoteFootnoteTenPowers(String text) {
        if (text == null || text.indexOf(RESTORED_POWER_MARK) < 0) {
            return new Disambiguated(text, 0);
        }
        String[] lines = text.split("\n", -1);
        int demoted = 0;
        for (int li = 0; li < lines.length; li++) {
            String line = lines[li];
            java.util.regex.Matcher m = TEN_POWER.matcher(line);
            List<int[]> matches = new ArrayList<>();
            while (m.find()) {
                matches.add(new int[]{m.start(), m.end(), m.start(2), m.start(1)});
            }
            if (matches.size() != 1) {
                continue;
            }
            int[] mt = matches.get(0);
            if (line.charAt(mt[3]) != RESTORED_POWER_MARK) {
                continue;
            }
            String exponent = line.substring(mt[2], mt[1]);
            if (exponent.length() != 1 || !Character.isDigit(exponent.charAt(0))
                    || hasPowerContext(line.substring(0, mt[0]), line.substring(mt[1]))) {
                continue;
            }
            lines[li] = line.substring(0, mt[0]) + "10 " + exponent + line.substring(mt[1]);
            demoted++;
        }
        return new Disambiguated(demoted == 0 ? text : String.join("\n", lines), demoted);
    }

    /** Final form of restored powers: {@link #RESTORED_POWER_MARK} → {@code ^}. */
    static String finishRestoredPowers(String text) {
        return text == null ? null : text.replace(RESTORED_POWER_MARK, '^');
    }

    private static boolean hasPowerContext(String before, String after) {
        String b = before.stripTrailing();
        if (!b.isEmpty()) {
            if (POWER_PREFIX_CHARS.indexOf(b.charAt(b.length() - 1)) >= 0) {
                return true;
            }
            String lower = b.toLowerCase(java.util.Locale.ROOT);
            if (lower.endsWith("до") && (lower.length() == 2 || !Character.isLetter(lower.charAt(lower.length() - 3)))) {
                return true;
            }
        }
        String a = after.stripLeading().toLowerCase(java.util.Locale.ROOT);
        for (String suffix : POWER_SUFFIXES) {
            if (a.startsWith(suffix)) {
                return true;
            }
        }
        return false;
    }

    record Result(String text, List<TextPosition> pending) {
        static Result empty() {
            return new Result("", List.of());
        }
    }
}
