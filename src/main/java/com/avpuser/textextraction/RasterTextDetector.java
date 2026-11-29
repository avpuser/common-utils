package com.avpuser.textextraction;

import org.apache.pdfbox.pdmodel.graphics.image.PDImage;

import java.awt.image.BufferedImage;

/**
 * Cheap, local test whether a raster drawn on a page <b>without native text</b> looks like printed
 * text (a pasted result table, a screenshot, a scanned note) rather than decoration (seal, signature,
 * logo). Used only for such pages, so the cost is paid rarely; no OCR involved.
 *
 * <p>Printed lab text is dark, achromatic ink arranged in horizontal lines of many small separate
 * marks (characters). Seals and logos are mostly colored ink; signatures are one or two connected
 * strokes. Long horizontal/vertical rules (table grid) are removed before line detection.
 * When the image cannot be decoded or is a stencil mask (typical for black-and-white scans),
 * the answer is conservative: text-like.</p>
 */
final class RasterTextDetector {

    record Result(boolean textLike, int textLines, String why) {
    }

    /** Downscale target: enough to keep 8–10 px characters of an A4-width screenshot. */
    private static final int MAX_SIDE = 1600;
    private static final int MIN_WIDTH_PX = 24;
    private static final int MIN_HEIGHT_PX = 8;
    private static final int DARK_LUMA = 128;
    private static final int ACHROMATIC_CHROMA = 70;
    private static final int COLOR_CHROMA = 70;
    private static final int COLOR_MAX_LUMA = 230;
    private static final double RULE_SHARE = 0.6;
    private static final int MIN_MARKS_SINGLE_LINE = 5;
    private static final int MIN_MARKS_PER_LINE = 3;

    private RasterTextDetector() {
    }

    static Result analyze(PDImage image) {
        try {
            if (image.isStencil()) {
                return new Result(true, -1, "stencil_mask");
            }
            int w = image.getWidth();
            int h = image.getHeight();
            if (w < MIN_WIDTH_PX || h < MIN_HEIGHT_PX) {
                return new Result(false, 0, "too_small");
            }
            int sub = Math.max(1, (int) Math.ceil(Math.max(w, h) / (double) MAX_SIDE));
            BufferedImage img = image.getImage(null, sub);
            if (img == null) {
                return new Result(true, -1, "undecodable");
            }
            return analyze(img);
        } catch (Exception | OutOfMemoryError e) {
            return new Result(true, -1, "undecodable");
        }
    }

    static Result analyze(BufferedImage img) {
        int w = img.getWidth();
        int h = img.getHeight();
        if (w < MIN_WIDTH_PX || h < MIN_HEIGHT_PX) {
            return new Result(false, 0, "too_small");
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
            return new Result(false, 0, "no_dark_ink");
        }
        if (colorCount > 2 * darkCount) {
            return new Result(false, 0, "colored_ink");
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
        boolean textLike = lines >= 2 || bestMarks >= MIN_MARKS_SINGLE_LINE;
        return new Result(textLike, lines, textLike ? "text_lines" : "no_text_lines");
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
