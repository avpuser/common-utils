package com.avpuser.textextraction;

import org.apache.pdfbox.pdmodel.graphics.image.PDImage;

import java.awt.image.BufferedImage;

/**
 * Cheap, local test whether a raster looks like printed text (a pasted result table, a screenshot,
 * a scanned note, a single result cell) rather than decoration (seal, signature, logo). No OCR.
 *
 * <p>Printed lab text is dark, achromatic ink arranged in horizontal lines of small separate marks
 * (characters). Seals and logos are mostly colored ink; signatures are one or two connected strokes.
 * Long horizontal/vertical rules (table grid) are removed before line detection.
 * When the image cannot be decoded or is a stencil mask (typical for black-and-white scans),
 * the answer is conservative: text-like.</p>
 *
 * <p>{@link #analyze(PDImage)} is the strict test used on pages that have no native text (a pasted
 * table must show several characters). {@link #analyzeInlineValue(PDImage)} is the same ink test
 * with a lower mark count, for a result cell that may be only one digit.</p>
 */
final class RasterTextDetector {

    /**
     * {@code inkX0}/{@code inkY0}/{@code inkX1}/{@code inkY1} are the printed-ink box as fractions of
     * the bitmap. Bitmap y grows downward, so y0 is the top of the ink. All {@code -1} when unknown.
     * White padding is outside this box; the full image width is not the value.
     */
    record Result(boolean textLike, int textLines, String why,
                  float inkX0, float inkY0, float inkX1, float inkY1) {
        static Result withoutInk(boolean textLike, int textLines, String why) {
            return new Result(textLike, textLines, why, -1f, -1f, -1f, -1f);
        }

        boolean hasInkBounds() {
            return inkX1 > inkX0 && inkY1 > inkY0;
        }
    }

    /** Downscale target: enough to keep 8–10 px characters of an A4-width screenshot. */
    private static final int MAX_SIDE = 1600;
    private static final int MIN_WIDTH_PX = 24;
    private static final int MIN_HEIGHT_PX = 8;
    /**
     * A single result digit cropped to its ink is narrower than {@link #MIN_WIDTH_PX}.
     * That floor still applies to pasted tables on blank pages. Inline cells use this one.
     */
    private static final int MIN_INLINE_WIDTH_PX = 8;
    private static final int MIN_INLINE_HEIGHT_PX = 8;
    private static final int DARK_LUMA = 128;
    private static final int ACHROMATIC_CHROMA = 70;
    private static final int COLOR_CHROMA = 70;
    private static final int COLOR_MAX_LUMA = 230;
    private static final double RULE_SHARE = 0.6;
    private static final int MIN_MARKS_SINGLE_LINE = 5;
    /** A result cell may be a single digit ("5") or a short token ("18,4"). */
    private static final int MIN_MARKS_INLINE_VALUE = 1;
    private static final int MIN_MARKS_PER_LINE = 3;

    private RasterTextDetector() {
    }

    static Result analyze(PDImage image) {
        return analyze(image, MIN_MARKS_SINGLE_LINE);
    }

    /** Ink test for one result cell embedded in an otherwise readable text row. */
    static Result analyzeInlineValue(PDImage image) {
        return analyze(image, MIN_MARKS_INLINE_VALUE, MIN_INLINE_WIDTH_PX, MIN_INLINE_HEIGHT_PX);
    }

    static Result analyzeInlineValue(BufferedImage img) {
        return analyze(img, MIN_MARKS_INLINE_VALUE, MIN_INLINE_WIDTH_PX, MIN_INLINE_HEIGHT_PX);
    }

    private static Result analyze(PDImage image, int minMarksSingleLine) {
        return analyze(image, minMarksSingleLine, MIN_WIDTH_PX, MIN_HEIGHT_PX);
    }

    private static Result analyze(PDImage image, int minMarksSingleLine, int minWidthPx, int minHeightPx) {
        try {
            if (image.isStencil()) {
                return Result.withoutInk(true, -1, "stencil_mask");
            }
            int w = image.getWidth();
            int h = image.getHeight();
            if (w < minWidthPx || h < minHeightPx) {
                return Result.withoutInk(false, 0, "too_small");
            }
            int sub = Math.max(1, (int) Math.ceil(Math.max(w, h) / (double) MAX_SIDE));
            BufferedImage img = image.getImage(null, sub);
            if (img == null) {
                return Result.withoutInk(true, -1, "undecodable");
            }
            return analyze(img, minMarksSingleLine, minWidthPx, minHeightPx);
        } catch (Exception | OutOfMemoryError e) {
            return Result.withoutInk(true, -1, "undecodable");
        }
    }

    static Result analyze(BufferedImage img) {
        return analyze(img, MIN_MARKS_SINGLE_LINE);
    }

    private static Result analyze(BufferedImage img, int minMarksSingleLine) {
        return analyze(img, minMarksSingleLine, MIN_WIDTH_PX, MIN_HEIGHT_PX);
    }

    private static Result analyze(BufferedImage img, int minMarksSingleLine, int minWidthPx, int minHeightPx) {
        int w = img.getWidth();
        int h = img.getHeight();
        if (w < minWidthPx || h < minHeightPx) {
            return Result.withoutInk(false, 0, "too_small");
        }
        boolean[] dark = new boolean[w * h];
        long darkCount = 0;
        long colorCount = 0;
        int[] row = new int[w];
        for (int y = 0; y < h; y++) {
            img.getRGB(0, y, w, 1, row, 0, w);
            for (int x = 0; x < w; x++) {
                int argb = row[x];
                int a = (argb >>> 24) & 0xFF;
                if (a < 128 && img.getColorModel().hasAlpha()) {
                    continue; // transparent background
                }
                int r = (argb >> 16) & 0xFF, g = (argb >> 8) & 0xFF, b = argb & 0xFF;
                int max = Math.max(r, Math.max(g, b)), min = Math.min(r, Math.min(g, b));
                int chroma = max - min;
                int luma = (299 * r + 587 * g + 114 * b) / 1000;
                if (luma < DARK_LUMA && chroma < ACHROMATIC_CHROMA) {
                    dark[y * w + x] = true;
                    darkCount++;
                } else if (chroma >= COLOR_CHROMA && luma < COLOR_MAX_LUMA) {
                    colorCount++;
                }
            }
        }
        if (darkCount < 30 || darkCount < 0.0005 * w * h) {
            return Result.withoutInk(false, 0, "no_dark_ink");
        }
        if (colorCount > 2 * darkCount) {
            return Result.withoutInk(false, 0, "colored_ink");
        }

        // Remove long rules (table grid / underlines) so they do not merge or fake text lines.
        int[] colInk = new int[w];
        int[] rowInk = new int[h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                if (dark[y * w + x]) {
                    colInk[x]++;
                    rowInk[y]++;
                }
            }
        }
        boolean[] ruleCol = new boolean[w];
        boolean[] ruleRow = new boolean[h];
        for (int x = 0; x < w; x++) ruleCol[x] = colInk[x] >= RULE_SHARE * h;
        for (int y = 0; y < h; y++) ruleRow[y] = rowInk[y] >= RULE_SHARE * w;

        int[] textRowInk = new int[h];
        for (int y = 0; y < h; y++) {
            if (ruleRow[y]) continue;
            for (int x = 0; x < w; x++) {
                if (!ruleCol[x] && dark[y * w + x]) textRowInk[y]++;
            }
        }

        int rowThreshold = Math.max(2, (int) (0.003 * w));
        int lines = 0;
        int bestMarks = 0;
        int y = 0;
        while (y < h) {
            if (textRowInk[y] < rowThreshold) {
                y++;
                continue;
            }
            int top = y;
            while (y < h && textRowInk[y] >= rowThreshold) y++;
            int bandH = y - top;
            if (bandH < 3 || bandH > 0.85 * h) {
                continue;
            }
            int marks = countMarks(dark, ruleCol, w, top, y, bandH);
            bestMarks = Math.max(bestMarks, marks);
            if (marks >= MIN_MARKS_PER_LINE) {
                lines++;
            }
        }
        boolean textLike = lines >= 2 || bestMarks >= minMarksSingleLine;
        int minX = w, minY = h, maxX = -1, maxY = -1;
        for (int yy = 0; yy < h; yy++) {
            if (ruleRow[yy]) {
                continue;
            }
            for (int xx = 0; xx < w; xx++) {
                if (ruleCol[xx] || !dark[yy * w + xx]) {
                    continue;
                }
                if (xx < minX) minX = xx;
                if (xx > maxX) maxX = xx;
                if (yy < minY) minY = yy;
                if (yy > maxY) maxY = yy;
            }
        }
        if (maxX < minX || maxY < minY) {
            return Result.withoutInk(textLike, lines, textLike ? "text_lines" : "no_text_lines");
        }
        return new Result(textLike, lines, textLike ? "text_lines" : "no_text_lines",
                minX / (float) w, minY / (float) h, (maxX + 1) / (float) w, (maxY + 1) / (float) h);
    }

    /** Number of separate ink marks (character/word blobs) along a horizontal band. */
    private static int countMarks(boolean[] dark, boolean[] ruleCol, int w, int top, int bottom, int bandH) {
        boolean inMark = false;
        int markStart = 0;
        int narrowMarks = 0;
        for (int x = 0; x <= w; x++) {
            boolean ink = false;
            if (x < w && !ruleCol[x]) {
                for (int yy = top; yy < bottom && !ink; yy++) ink = dark[yy * w + x];
            }
            if (ink && !inMark) {
                inMark = true;
                markStart = x;
            } else if (!ink && inMark) {
                inMark = false;
                if (x - markStart <= 4 * bandH) narrowMarks++;
            }
        }
        // A signature stroke is one or two wide blobs; text is many narrow marks.
        return narrowMarks;
    }
}
