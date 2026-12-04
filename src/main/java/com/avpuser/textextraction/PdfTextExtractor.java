package com.avpuser.textextraction;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.contentstream.PDFGraphicsStreamEngine;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.graphics.PDXObject;
import org.apache.pdfbox.pdmodel.graphics.form.PDFormXObject;
import org.apache.pdfbox.pdmodel.graphics.optionalcontent.PDOptionalContentProperties;
import org.apache.pdfbox.pdmodel.graphics.image.PDImage;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;
import org.apache.pdfbox.util.Matrix;
import org.apache.pdfbox.util.Vector;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.geom.Point2D;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

public class PdfTextExtractor {

    private static final Logger logger = LoggerFactory.getLogger(PdfTextExtractor.class);

    /**
     * Content stream larger than this (with fonts) strongly suggests drawn page content,
     * even when Unicode text extraction fails.
     */
    private static final int MIN_CONTENT_BYTES_WITH_FONTS = 32;

    /**
     * Content stream larger than this is treated as non-empty even without fonts/images
     * (vector drawings, complex layouts).
     */
    private static final int MIN_CONTENT_BYTES_SIGNIFICANT = 128;

    /**
     * If extracted text is only a short clean fragment but the page content stream is much larger,
     * treat as partial/broken extraction (e.g. only "KDL" / "Page 1" survived from a full lab page).
     * Truly short pages typically have ~30–50 byte content streams when drawing a single text line.
     */
    private static final int MIN_CONTENT_BYTES_SPARSE_MISMATCH = 256;

    /**
     * Minimum glyphs drawn on a page before unmapped-glyph ratio is considered reliable.
     */
    private static final int MIN_GLYPHS_FOR_UNMAPPED_CHECK = 40;

    /**
     * If this fraction of drawn glyphs has no usable ToUnicode mapping, the text layer is damaged
     * even when a readable remnant (e.g. English footer) was extracted.
     */
    private static final double MAX_UNMAPPED_GLYPH_RATIO = 0.40;

    /**
     * Image display area (from CTM) relative to page area — at/above this ⇒ full-page scan.
     */
    private static final float MIN_PAGE_IMAGE_COVER_RATIO = 0.45f;

    /**
     * Images smaller than this fraction of the page are treated as logos/stamps and
     * excluded from the multi-image union cover (avoids OCR on branded text pages).
     */
    private static final float MIN_SIGNIFICANT_IMAGE_RATIO = 0.08f;

    /**
     * When a large raster covers most of the page, short native text is usually only a
     * header/footer (e.g. ECG export with chart as image). Prefer OCR unless enough
     * native text is present to explain the page (embedded OCR text layer, etc.).
     */
    private static final int MIN_NATIVE_TEXT_WITH_FULL_PAGE_RASTER = 400;

    /*
     * Glyphs without usable Unicode are dropped from the extracted text by PDFBox (composite fonts),
     * e.g. a whole "result" column or a single value, while the page-level ratio stays low because
     * names/units/references use a healthy font. There is no count threshold: every such glyph is
     * potential content unless UnmappedGlyphClassifier proves it decorative (invisible outline,
     * icon font). Glyph-count thresholds and outline shapes are deliberately not used.
     */

    /**
     * Blank-text page: any raster (or union of significant rasters) at/above this share of the page
     * may be a pasted table/screenshot — prefer OCR over silently dropping the page.
     * Stamps/signatures/logos are typically 1–7% of an A4 page.
     */
    static final float MIN_BLANK_PAGE_IMAGE_COVER_RATIO = 0.10f;

    /**
     * Blank-text page with images: a content stream this large is drawn content (vector-outlined
     * text, charts, tables), not a decorative stamp page (those are a few hundred bytes).
     */
    static final int MIN_CONTENT_BYTES_VECTOR_PAGE_WITH_IMAGES = 4096;

    /**
     * A result painted as its own raster inside an otherwise readable row: one text line tall,
     * sitting in the gap between neighbouring columns. Logos, seals and signatures are taller,
     * colored, or a single stroke, and must not send the page to OCR by themselves.
     */
    static final float MIN_INLINE_RASTER_CELL_HEIGHT_PT = 6f;
    static final float MAX_INLINE_RASTER_CELL_HEIGHT_PT = 22f;
    static final float MIN_INLINE_RASTER_CELL_WIDTH_PT = 6f;
    static final float MAX_INLINE_RASTER_CELL_WIDTH_PT = 180f;
    /** Neighbouring text on the same row must lie within this distance of the cell. */
    static final float MAX_INLINE_RASTER_CELL_TEXT_GAP_PT = 160f;
    /** Glyphs may graze the cell edge and still count as the neighbouring column. */
    static final float MAX_INLINE_RASTER_CELL_GLYPH_OVERLAP_PT = 2.5f;
    /**
     * Extracted glyphs must cover this fraction of the printed ink width inside the cell.
     * White padding is ignored. A shorter overlay ("24" over ink "24.99") stays below this
     * and the cell still goes to OCR.
     */
    static final float MIN_INLINE_RASTER_CELL_INK_COVERAGE = 0.85f;
    /**
     * Widest hole inside the printed-ink span that still counts as covered. A missing dot,
     * minus or digit is a hole of about 1.4 pt or more; a complete overlay leaves well under 1 pt.
     * A glyph box wide enough to paint across the whole missing mark leaves no hole, and this
     * check cannot see it.
     */
    static final float MAX_UNCOVERED_INLINE_INK_GAP_PT = 1f;

    /**
     * A page whose glyphs jump back to the left on the same baseline at least this many times was drawn
     * out of reading order (e.g. DevExpress XtraReports draws table cells right-to-left). Such a page
     * is re-extracted with {@code sortByPosition=true}; all other pages keep content-stream order.
     * One isolated jump (a header label drawn after its neighbour) occurs in normal documents.
     */
    static final int MIN_BACKWARD_JUMPS_FOR_POSITION_SORT = 2;

    /** Per-page decision of the native text-layer quality gate. */
    public enum PageVerdict {
        READABLE,
        SPARSE_OK,
        EMPTY,
        UNREADABLE
    }

    /**
     * Diagnostic result of one page: verdict and, for {@link PageVerdict#UNREADABLE}, a stable
     * reason code with details (also written to logs).
     */
    public record PageReport(int pageNumber, PageVerdict verdict, String reason, int textLength,
                             int backwardJumps, boolean overlappingTextRuns, boolean sortedByPosition, String text) {
    }

    /**
     * Full result of native extraction: {@link #text()} is exactly what {@link #extractTextFromPdfBytes}
     * returns (empty ⇒ caller falls back to OCR); {@link #pages()} explains the decision.
     */
    public record ExtractionReport(Optional<String> text, List<PageReport> pages) {
        public boolean nativeTextAccepted() {
            return text.isPresent();
        }

        public List<String> rejectionReasons() {
            return pages.stream()
                    .filter(p -> p.verdict() == PageVerdict.UNREADABLE)
                    .map(PageReport::reason)
                    .toList();
        }
    }

    private static Optional<String> extractTextFromDocument(PDDocument document) {
        return analyzeDocument(document).text();
    }

    /**
     * Per-page extraction with readability gate.
     * Returns empty text when any page has damaged/suspicious text or visual content without usable text,
     * so callers can fall back to full-document OCR.
     */
    private static ExtractionReport analyzeDocument(PDDocument document) {
        List<PageReport> pageReports = new ArrayList<>();
        try {
            int pageCount = document.getNumberOfPages();
            if (pageCount <= 0) {
                logger.warn("PDF has no pages");
                return new ExtractionReport(Optional.empty(), pageReports);
            }

            TenPowerAwareTextStripper stripper = new TenPowerAwareTextStripper();
            TenPowerAwareTextStripper positionSortedStripper = null;
            List<Integer> sortedPageNumbers = new ArrayList<>();

            List<String> acceptedPageTexts = new ArrayList<>();
            List<Integer> badPageNumbers = new ArrayList<>();
            List<String> badReasons = new ArrayList<>();
            int okPages = 0;
            int emptyPages = 0;

            PDOptionalContentProperties ocProperties = document.getDocumentCatalog().getOCProperties();
            List<String> pageDiagnostics = new ArrayList<>();
            for (int pageIndex = 1; pageIndex <= pageCount; pageIndex++) {
                PDPage page = document.getPage(pageIndex - 1);
                PageContentStats stats = PageContentStats.analyze(page, ocProperties);
                String pageText = stripper.extractPage(document, pageIndex);
                stats.unresolvedPrivateUseChars = stripper.unresolvedPrivateUseChars();

                PageVerdict verdict = evaluatePage(pageText, page, stats);
                int backwardJumps = stripper.backwardJumps();
                boolean overlappingTextRuns = backwardJumps >= MIN_BACKWARD_JUMPS_FOR_POSITION_SORT
                        && stripper.hasOverlappingTextRuns();
                boolean sortedByPosition = false;
                String reason = null;
                switch (verdict) {
                    case READABLE:
                    case SPARSE_OK:
                        // Gate decided on stream-order text (same glyphs); only the order is repaired here.
                        if (backwardJumps >= MIN_BACKWARD_JUMPS_FOR_POSITION_SORT && overlappingTextRuns) {
                            // Sorting by x would interleave the characters of overlapping strings
                            // (overflowing cell text, text under a cover box) — keep stream order (+ separators).
                            logger.info("PDF page {} is drawn out of reading order (backwardJumps={}) but has "
                                    + "overlapping text runs — position sort skipped", pageIndex, backwardJumps);
                        } else if (backwardJumps >= MIN_BACKWARD_JUMPS_FOR_POSITION_SORT) {
                            if (positionSortedStripper == null) {
                                positionSortedStripper = new TenPowerAwareTextStripper();
                                positionSortedStripper.setSortByPosition(true);
                            }
                            String sortedText = positionSortedStripper.extractPage(document, pageIndex);
                            PageVerdict sortedVerdict = evaluatePage(sortedText, page, stats);
                            if (sortedVerdict == PageVerdict.READABLE || sortedVerdict == PageVerdict.SPARSE_OK) {
                                pageText = sortedText;
                                sortedByPosition = true;
                                sortedPageNumbers.add(pageIndex);
                                logger.info("PDF page {} is drawn out of reading order (backwardJumps={}) — "
                                        + "re-extracted with position sort", pageIndex, backwardJumps);
                            } else {
                                // Never pay for OCR because of a failed repair: keep the stream-order text
                                // (already accepted by the gate, cells separated by A).
                                logger.warn("PDF page {} position-sorted text failed the quality gate ({}) — "
                                                + "keeping stream-order text (backwardJumps={})",
                                        pageIndex, describeUnreadableReason(sortedText, page, stats), backwardJumps);
                            }
                        }
                        acceptedPageTexts.add(pageText);
                        okPages++;
                        break;
                    case EMPTY:
                        emptyPages++;
                        break;
                    case UNREADABLE:
                        reason = describeUnreadableReason(pageText, page, stats);
                        badPageNumbers.add(pageIndex);
                        badReasons.add(reason);
                        break;
                    default:
                        throw new IllegalStateException("Unexpected verdict: " + verdict);
                }
                pageReports.add(new PageReport(pageIndex, verdict, reason, nativeTextLength(pageText),
                        backwardJumps, overlappingTextRuns, sortedByPosition, pageText));
                String diagnostics = pageDiagnostics(pageIndex, verdict, pageText, stats, stripper);
                if (diagnostics != null) {
                    pageDiagnostics.add(diagnostics);
                }
            }

            logger.info(
                    "PDF text extraction summary: pages={}, okPages={}, emptyPages={}, badPages={}, badReasons={}, "
                            + "positionSortedPages={}",
                    pageCount, okPages, emptyPages, badPageNumbers, badReasons, sortedPageNumbers);
            if (!pageDiagnostics.isEmpty()) {
                // Frequency signals for PROD (no behaviour attached): scanner OCR layers, letterhead
                // backgrounds, column-ordered streams, hidden/repaired text. No document text is logged.
                logger.info("PDF text extraction diagnostics: {}", pageDiagnostics);
            }

            if (!badPageNumbers.isEmpty()) {
                logger.warn(
                        "PDF text quality gate failed — switching to OCR. badPages={}, reasons={}",
                        badPageNumbers, badReasons);
                return new ExtractionReport(Optional.empty(), pageReports);
            }

            if (acceptedPageTexts.isEmpty()) {
                logger.info("PDF has no usable native text on any page — switching to OCR");
                return new ExtractionReport(Optional.empty(), pageReports);
            }

            String combined = acceptedPageTexts.stream()
                    .map(String::trim)
                    .filter(s -> !s.isEmpty())
                    .collect(Collectors.joining("\n\n"));
            return new ExtractionReport(combined.isEmpty() ? Optional.empty() : Optional.of(combined), pageReports);
        } catch (IOException e) {
            logger.error("Failed to extract text from PDF document", e);
            return new ExtractionReport(Optional.empty(), pageReports);
        }
    }

    private static PageVerdict evaluatePage(String pageText, PDPage page, PageContentStats stats)
            throws IOException {
        if (pageText == null || pageText.isBlank()) {
            return evaluateBlankPage(page, stats);
        }

        // Drawn glyphs without ToUnicode — even if a readable remnant (footer) was extracted.
        if (hasSignificantUnmappedGlyphs(stats)) {
            return PageVerdict.UNREADABLE;
        }

        // One font (e.g. the result column) has no usable Unicode: its glyphs vanish from the text
        // while the rest of the page looks perfectly readable.
        if (stats.hasFontWithoutUnicodeMapping()) {
            return PageVerdict.UNREADABLE;
        }

        // Cyrillic decoded through a single-byte Latin code page (CP1251/KOI8 → Latin-1):
        // "Ãåìîãëîáèí" passes language detection restricted to RU/EN as "English".
        if (ReadableTextChecker.looksLikeLatin1Mojibake(pageText)) {
            return PageVerdict.UNREADABLE;
        }

        // Private Use Area code points from a text font (not Symbol — those are restored exactly — and not
        // an icon font): the real character (µ, ≤, a digit…) is unknown, even a few of them can change a unit.
        if (stats.unresolvedPrivateUseChars > 0) {
            return PageVerdict.UNREADABLE;
        }

        // Large raster + short native remnant (header/patient line) ⇒ OCR for chart/table content.
        // Must run before looksLikeReadableText — short clean Cyrillic headers pass that check.
        if (stats.hasFullPageRaster() && nativeTextLength(pageText) < MIN_NATIVE_TEXT_WITH_FULL_PAGE_RASTER) {
            return PageVerdict.UNREADABLE;
        }

        // A readable row whose result (or another column) is a small text raster is incomplete:
        // the name, reference and unit survive, the painted value does not.
        if (stats.inlineRasterValueCell() != null) {
            return PageVerdict.UNREADABLE;
        }

        if (ReadableTextChecker.looksLikeReadableText(pageText)) {
            return PageVerdict.READABLE;
        }

        if (ReadableTextChecker.looksLikeCleanSparseText(pageText)) {
            if (stats.effectiveContentBytes() >= MIN_CONTENT_BYTES_SPARSE_MISMATCH) {
                return PageVerdict.UNREADABLE;
            }
            return PageVerdict.SPARSE_OK;
        }

        return PageVerdict.UNREADABLE;
    }

    private static int nativeTextLength(String pageText) {
        return pageText == null ? 0 : pageText.trim().length();
    }

    /**
     * Blank extracted text: distinguish empty/stamp pages from pages that still have
     * drawn glyphs or a full-page scan (prefer OCR for those).
     * Small images alone (seals, signatures) do not force OCR and must not hide drawn glyphs
     * (e.g. broken text inside a Form XObject next to a logo).
     */
    private static PageVerdict evaluateBlankPage(PDPage page, PageContentStats stats) throws IOException {
        // Any actually painted glyphs with no extractable text ⇒ damaged / incomplete text layer.
        if (stats.glyphCount > 0) {
            return PageVerdict.UNREADABLE;
        }

        if (pageHasFonts(page) && stats.effectiveContentBytes() >= MIN_CONTENT_BYTES_WITH_FONTS) {
            return PageVerdict.UNREADABLE;
        }

        // Substantial vector content without explaining images (decorative stamp pages often
        // have a small image + short stream; keep those as EMPTY via the image exemption).
        // effectiveContentBytes includes drawn Form XObject streams (not unused resources).
        if (stats.effectiveContentBytes() >= MIN_CONTENT_BYTES_SIGNIFICANT && !pageHasImageXObject(page)) {
            return PageVerdict.UNREADABLE;
        }

        if (stats.hasFullPageRaster()) {
            return PageVerdict.UNREADABLE;
        }

        // Partial-page raster (pasted table / screenshot / half-page scan) — never drop silently.
        if (stats.blankPageImageCoverRatio() >= MIN_BLANK_PAGE_IMAGE_COVER_RATIO) {
            return PageVerdict.UNREADABLE;
        }

        // Smaller rasters: decide by content, not by size — a one-row screenshot of a result is
        // tiny, a seal is not. Seals/logos (colored ink) and signatures (few wide strokes) stay EMPTY.
        if (stats.textLikeImage() != null) {
            return PageVerdict.UNREADABLE;
        }

        // Heavy vector content next to a small logo (e.g. text exported as outlines) — the image
        // exemption above is meant for light stamp pages only.
        if (stats.effectiveContentBytes() >= MIN_CONTENT_BYTES_VECTOR_PAGE_WITH_IMAGES) {
            return PageVerdict.UNREADABLE;
        }

        return PageVerdict.EMPTY;
    }

    private static boolean hasSignificantUnmappedGlyphs(PageContentStats stats) {
        return stats.glyphCount >= MIN_GLYPHS_FOR_UNMAPPED_CHECK
                && stats.unmappedGlyphRatio() >= MAX_UNMAPPED_GLYPH_RATIO;
    }

    private static String describeUnreadableReason(String pageText, PDPage page, PageContentStats stats) {
        if (pageText == null || pageText.isBlank()) {
            if (stats.glyphCount > 0) {
                return "blank_text_with_drawn_glyphs";
            }
            if (stats.hasFullPageRaster()) {
                return "blank_text_with_full_page_raster";
            }
            if (stats.blankPageImageCoverRatio() >= MIN_BLANK_PAGE_IMAGE_COVER_RATIO) {
                return String.format(Locale.ROOT, "blank_text_with_partial_page_image(cover=%.2f)",
                        stats.blankPageImageCoverRatio());
            }
            DrawnImage textLike = stats.textLikeImage();
            if (textLike != null) {
                return String.format(Locale.ROOT, "blank_text_with_text_like_image(cover=%.3f, lines=%d, why=%s)",
                        textLike.clippedArea / stats.pageArea, textLike.detection.textLines(), textLike.detection.why());
            }
            if (stats.effectiveContentBytes() >= MIN_CONTENT_BYTES_VECTOR_PAGE_WITH_IMAGES) {
                return "blank_text_with_heavy_vector_content(bytes=" + stats.effectiveContentBytes() + ")";
            }
            return "blank_text_with_drawn_content";
        }
        if (hasSignificantUnmappedGlyphs(stats)) {
            return String.format(Locale.ROOT, "unmapped_glyphs_ratio_high(unmapped=%d/%d)",
                    stats.unmappedGlyphCount, stats.glyphCount);
        }
        if (stats.hasFontWithoutUnicodeMapping()) {
            FontGlyphStats f = stats.worstUnmappedFont;
            return "font_without_unicode_mapping(font=" + f.fontName
                    + ", unmapped=" + f.unmapped + "/" + f.glyphs
                    + ", potentialContent=" + f.unmappedContent + ")";
        }
        if (ReadableTextChecker.looksLikeLatin1Mojibake(pageText)) {
            return String.format(Locale.ROOT, "latin1_mojibake_text(latin1LetterRatio=%.2f)",
                    ReadableTextChecker.latin1LetterRatio(pageText));
        }
        if (stats.unresolvedPrivateUseChars > 0) {
            return "private_use_characters(count=" + stats.unresolvedPrivateUseChars + ")";
        }
        if (stats.hasFullPageRaster() && nativeTextLength(pageText) < MIN_NATIVE_TEXT_WITH_FULL_PAGE_RASTER) {
            return "short_native_text_with_full_page_raster";
        }
        DrawnImage rasterCell = stats.inlineRasterValueCell();
        if (rasterCell != null) {
            return inlineRasterValueCellReason(rasterCell);
        }
        if (ReadableTextChecker.looksLikeCleanSparseText(pageText)
                && stats.effectiveContentBytes() >= MIN_CONTENT_BYTES_SPARSE_MISMATCH) {
            return "sparse_text_mismatched_to_page_content";
        }
        if (ReadableTextChecker.looksLikeGibberish(pageText)) {
            return "gibberish_or_undetectable_language";
        }
        return "low_quality_extracted_text";
    }

    private static String inlineRasterValueCellReason(DrawnImage cell) {
        RasterTextDetector.Result detection = cell.detection;
        return String.format(Locale.ROOT,
                "native_text_with_raster_value_cell(w=%.1f,h=%.1f,lines=%d,why=%s)",
                cell.x1 - cell.x0, cell.y1 - cell.y0,
                detection == null ? -1 : detection.textLines(),
                detection == null ? "unknown" : detection.why());
    }

    /** "12,4", "< 41", "-2,3": a line holding only one number (column-ordered streams produce runs of them). */
    private static final java.util.regex.Pattern NUMERIC_ONLY_LINE =
            java.util.regex.Pattern.compile("^\\s*[<>≤≥]?\\s*[-−]?\\d+(?:[.,]\\d+)?\\s*$");
    private static final int MIN_NUMERIC_ONLY_LINES_TO_LOG = 5;

    /**
     * Diagnostic line for one page, or null when nothing worth counting happened. Counters only, never text:
     * <ul>
     *     <li>B5 — scanner OCR layer: {@code fullPageRaster} with {@code invisibleGlyphs/glyphs};</li>
     *     <li>A6 — letterhead background: {@code fullPageRaster} with visible glyphs and the verdict;</li>
     *     <li>C07 — column-ordered stream: many lines holding a single number;</li>
     *     <li>repairs done by the extractor (hidden text dropped, Symbol characters restored, footnotes).</li>
     * </ul>
     */
    private static String pageDiagnostics(int pageIndex, PageVerdict verdict, String pageText, PageContentStats stats,
                                          TenPowerAwareTextStripper stripper) {
        int lines = 0;
        int numericOnly = 0;
        if (pageText != null) {
            for (String line : pageText.split("\n")) {
                if (line.isBlank()) {
                    continue;
                }
                lines++;
                if (NUMERIC_ONLY_LINE.matcher(line).matches()) {
                    numericOnly++;
                }
            }
        }
        boolean fullRaster = stats.hasFullPageRaster();
        boolean columnSuspect = numericOnly >= MIN_NUMERIC_ONLY_LINES_TO_LOG && numericOnly * 10 >= lines * 3;
        boolean repaired = stripper.droppedOutsideCropGlyphs() + stripper.droppedOptionalContentGlyphs()
                + stripper.restoredSymbolChars() + stripper.demotedTenPowers()
                + stats.unresolvedPrivateUseChars > 0;
        boolean invisibleLeftover = stats.looksLikeInvisibleLeftover();
        if (!fullRaster && !columnSuspect && !repaired && !invisibleLeftover) {
            return null;
        }
        float cover = stats.pageArea <= 0f ? 0f
                : Math.max(stats.maxImageDisplayArea, stats.unionSignificantImageArea) / stats.pageArea;
        return String.format(Locale.ROOT,
                "{page=%d, verdict=%s, glyphs=%d, invisibleGlyphs=%d, fullPageRaster=%s, rasterCover=%.2f, "
                        + "textLength=%d, numericOnlyLines=%d/%d, droppedOutsideCrop=%d, droppedOptionalContent=%d, "
                        + "invisibleLeftoverSuspect=%s, restoredSymbolChars=%d, unresolvedPrivateUse=%d, "
                        + "demotedTenPowers=%d}",
                pageIndex, verdict, stats.glyphCount, stats.invisibleGlyphCount, fullRaster, cover,
                nativeTextLength(pageText), numericOnly, lines, stripper.droppedOutsideCropGlyphs(),
                stripper.droppedOptionalContentGlyphs(), invisibleLeftover,
                stripper.restoredSymbolChars(), stats.unresolvedPrivateUseChars, stripper.demotedTenPowers());
    }

    private static int contentStreamSize(PDPage page) throws IOException {
        try (InputStream in = page.getContents()) {
            if (in == null) {
                return 0;
            }
            return in.readAllBytes().length;
        }
    }

    private static boolean pageHasFonts(PDPage page) throws IOException {
        PDResources resources = page.getResources();
        if (resources == null) {
            return false;
        }
        for (COSName ignored : resources.getFontNames()) {
            return true;
        }
        return false;
    }

    private static boolean pageHasImageXObject(PDPage page) throws IOException {
        return pageHasImageXObject(page.getResources(), 0);
    }

    private static boolean pageHasImageXObject(PDResources resources, int depth) throws IOException {
        if (resources == null || depth > 5) {
            return false;
        }
        for (COSName name : resources.getXObjectNames()) {
            PDXObject xObject = resources.getXObject(name);
            if (xObject instanceof PDImageXObject) {
                return true;
            }
            if (xObject instanceof PDFormXObject form) {
                if (pageHasImageXObject(form.getResources(), depth + 1)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * One pass over the page content stream: counts glyphs with/without ToUnicode,
     * measures image display coverage (max + union of significant images), and
     * accumulates content-stream bytes of actually drawn Form XObjects.
     */
    static final class PageContentStats {
        final int glyphCount;
        final int unmappedGlyphCount;
        final float maxImageDisplayArea;
        /** Union area of images each covering ≥ {@link #MIN_SIGNIFICANT_IMAGE_RATIO} of the page. */
        final float unionSignificantImageArea;
        final float pageArea;
        /** Page content stream size only (not Form streams). */
        final int contentStreamBytes;
        /** Sum of content-stream sizes of Form XObjects that were actually painted (per paint). */
        final long drawnFormContentBytes;
        /** Largest single image area after clipping to the page box. */
        final float maxClippedImageArea;
        /**
         * Font with the most unmapped glyphs among fonts that are (almost) entirely unmapped and draw
         * enough glyphs to be trusted; null when every font has usable Unicode.
         */
        final FontGlyphStats worstUnmappedFont;
        /** Images actually painted on the page (classified lazily). */
        final List<DrawnImage> drawnImages;
        /** Glyphs drawn in an invisible render mode (included in {@link #glyphCount}). */
        final int invisibleGlyphCount;
        /**
         * Glyph boxes that reach the extracted text, in page space: {x0, x1, y0, y1}.
         * Invisible render mode is included: the stripper keeps it, so a cell covered by it is not missing.
         * Whitespace is omitted.
         */
        final List<float[]> extractedGlyphBoxes;
        /** Private Use Area characters in the extracted text that could not be restored (set after extraction). */
        int unresolvedPrivateUseChars;
        private boolean textLikeImageResolved;
        private DrawnImage textLikeImage;
        private boolean inlineRasterValueCellResolved;
        private DrawnImage inlineRasterValueCell;

        private PageContentStats(int glyphCount, int unmappedGlyphCount,
                                 float maxImageDisplayArea, float unionSignificantImageArea,
                                 float pageArea, int contentStreamBytes, long drawnFormContentBytes,
                                 float maxClippedImageArea, FontGlyphStats worstUnmappedFont,
                                 List<DrawnImage> drawnImages, int invisibleGlyphCount,
                                 List<float[]> extractedGlyphBoxes) {
            this.glyphCount = glyphCount;
            this.unmappedGlyphCount = unmappedGlyphCount;
            this.maxImageDisplayArea = maxImageDisplayArea;
            this.unionSignificantImageArea = unionSignificantImageArea;
            this.pageArea = pageArea;
            this.contentStreamBytes = contentStreamBytes;
            this.drawnFormContentBytes = drawnFormContentBytes;
            this.maxClippedImageArea = maxClippedImageArea;
            this.worstUnmappedFont = worstUnmappedFont;
            this.drawnImages = drawnImages;
            this.invisibleGlyphCount = invisibleGlyphCount;
            this.extractedGlyphBoxes = extractedGlyphBoxes;
        }

        /**
         * Diagnostic only (B6): invisible text (render mode 3/7) on a page without images, as a minority of the
         * glyphs — looks like a hidden leftover (old template values), but is indistinguishable from a search
         * layer duplicating values drawn as outlines. Invisible text is therefore always kept; this flag only
         * goes to the diagnostics log to measure how often it happens.
         */
        boolean looksLikeInvisibleLeftover() {
            return invisibleGlyphCount > 0 && drawnImages.isEmpty() && invisibleGlyphCount * 2 <= glyphCount;
        }

        static PageContentStats analyze(PDPage page) throws IOException {
            return analyze(page, null);
        }

        static PageContentStats analyze(PDPage page, PDOptionalContentProperties ocProperties) throws IOException {
            PDRectangle box = page.getCropBox() != null ? page.getCropBox() : page.getMediaBox();
            float pageArea = box == null ? 0f : Math.max(1f, box.getWidth() * box.getHeight());
            int contentStreamBytes = contentStreamSize(page);
            ContentProbe probe = new ContentProbe(page, box, pageArea, ocProperties);
            probe.processPage(page);
            return new PageContentStats(
                    probe.glyphCount,
                    probe.unmappedGlyphCount,
                    probe.maxImageDisplayArea,
                    axisAlignedRectUnionArea(probe.significantImageRects),
                    pageArea,
                    contentStreamBytes,
                    probe.drawnFormContentBytes,
                    probe.maxClippedImageArea,
                    worstUnmappedFont(probe.fontStats.values()),
                    probe.drawnImages,
                    probe.invisibleGlyphCount,
                    probe.extractedGlyphBoxes);
        }

        private static FontGlyphStats worstUnmappedFont(Iterable<FontGlyphStats> fonts) {
            FontGlyphStats worst = null;
            for (FontGlyphStats f : fonts) {
                if (f.unmappedContent == 0) {
                    continue;
                }
                if (worst == null || f.unmappedContent > worst.unmappedContent) {
                    worst = f;
                }
            }
            return worst;
        }

        /**
         * First painted image that looks like printed text (largest first), or null. Decodes images
         * only when called — i.e. only for pages without native text.
         */
        DrawnImage textLikeImage() {
            if (!textLikeImageResolved) {
                textLikeImageResolved = true;
                List<DrawnImage> bySize = new ArrayList<>(drawnImages);
                bySize.sort((a, b) -> Float.compare(b.clippedArea, a.clippedArea));
                java.util.Set<Object> seen = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
                for (DrawnImage d : bySize) {
                    if (d.clippedArea < MIN_TEXT_LIKE_IMAGE_AREA_PT2 || !seen.add(d.identity)) {
                        continue;
                    }
                    d.detection = RasterTextDetector.analyze(d.image);
                    if (d.detection.textLike()) {
                        textLikeImage = d;
                        break;
                    }
                }
            }
            return textLikeImage;
        }

        /**
         * A line-sized text raster sitting in a gap of a readable row (the result cell is a picture,
         * the neighbouring columns are text). Each paint is judged by its own position. Pixel analysis
         * is cached per image object, so an earlier draw of the same XObject does not hide a later cell.
         * Null when every paint is a logo, seal, signature, or its printed ink is already covered
         * by extracted text.
         */
        DrawnImage inlineRasterValueCell() {
            if (!inlineRasterValueCellResolved) {
                inlineRasterValueCellResolved = true;
                inlineRasterValueCell = findInlineRasterValueCell();
            }
            return inlineRasterValueCell;
        }

        private DrawnImage findInlineRasterValueCell() {
            Map<Object, RasterTextDetector.Result> inkByImage = new IdentityHashMap<>();
            for (DrawnImage d : drawnImages) {
                float w = d.x1 - d.x0;
                float h = d.y1 - d.y0;
                if (h < MIN_INLINE_RASTER_CELL_HEIGHT_PT || h > MAX_INLINE_RASTER_CELL_HEIGHT_PT
                        || w < MIN_INLINE_RASTER_CELL_WIDTH_PT || w > MAX_INLINE_RASTER_CELL_WIDTH_PT) {
                    continue;
                }
                if (!hasTextOnBothSides(d, h)) {
                    continue;
                }
                RasterTextDetector.Result detection = inkByImage.get(d.identity);
                if (detection == null) {
                    detection = RasterTextDetector.analyzeInlineValue(d.image);
                    inkByImage.put(d.identity, detection);
                }
                d.detection = detection;
                if (detection.textLike() && !printedInkCoveredByExtractedText(d, detection)) {
                    return d;
                }
            }
            return null;
        }

        /** Neighbouring columns on this baseline, within {@link #MAX_INLINE_RASTER_CELL_TEXT_GAP_PT}. */
        private boolean hasTextOnBothSides(DrawnImage image, float height) {
            float bestLeft = Float.MAX_VALUE;
            float bestRight = Float.MAX_VALUE;
            for (float[] g : extractedGlyphBoxes) {
                float overlapY = Math.min(image.y1, g[3]) - Math.max(image.y0, g[2]);
                if (overlapY < 0.45f * height) {
                    continue;
                }
                float leftGap = image.x0 - g[1];
                if (leftGap >= -MAX_INLINE_RASTER_CELL_GLYPH_OVERLAP_PT && leftGap < bestLeft) {
                    bestLeft = leftGap;
                }
                float rightGap = g[0] - image.x1;
                if (rightGap >= -MAX_INLINE_RASTER_CELL_GLYPH_OVERLAP_PT && rightGap < bestRight) {
                    bestRight = rightGap;
                }
            }
            return bestLeft <= MAX_INLINE_RASTER_CELL_TEXT_GAP_PT
                    && bestRight <= MAX_INLINE_RASTER_CELL_TEXT_GAP_PT;
        }

        /**
         * True when extracted glyphs cover the printed ink. White padding is not ink, so a full
         * value can be narrower than the JPEG and still count. Bitmap y grows downward; for an
         * upright paint, y1 is the top of the image. Coverage must reach
         * {@link #MIN_INLINE_RASTER_CELL_INK_COVERAGE}, and the widest uncovered slice of the ink
         * span must be at most {@link #MAX_UNCOVERED_INLINE_INK_GAP_PT}.
         */
        private boolean printedInkCoveredByExtractedText(DrawnImage image, RasterTextDetector.Result detection) {
            if (detection == null || !detection.hasInkBounds()) {
                return false;
            }
            float width = image.x1 - image.x0;
            float height = image.y1 - image.y0;
            float inkX0 = image.x0 + detection.inkX0() * width;
            float inkX1 = image.x0 + detection.inkX1() * width;
            float inkTop = image.y1 - detection.inkY0() * height;
            float inkBottom = image.y1 - detection.inkY1() * height;
            float inkW = inkX1 - inkX0;
            float inkH = inkTop - inkBottom;
            if (inkW < 0.5f || inkH < 0.5f) {
                return false;
            }
            List<float[]> spans = new ArrayList<>();
            for (float[] g : extractedGlyphBoxes) {
                float overlapY = Math.min(g[3], inkTop) - Math.max(g[2], inkBottom);
                if (overlapY < 0.45f * inkH) {
                    continue;
                }
                float start = Math.max(g[0], inkX0);
                float end = Math.min(g[1], inkX1);
                if (end - start > 0.05f) {
                    spans.add(new float[]{start, end});
                }
            }
            if (spans.isEmpty()) {
                return false;
            }
            spans.sort((a, b) -> Float.compare(a[0], b[0]));
            float covered = 0f;
            float maxGap = Math.max(0f, spans.get(0)[0] - inkX0);
            float cur0 = spans.get(0)[0];
            float cur1 = spans.get(0)[1];
            for (int i = 1; i < spans.size(); i++) {
                float[] span = spans.get(i);
                if (span[0] <= cur1) {
                    cur1 = Math.max(cur1, span[1]);
                } else {
                    covered += cur1 - cur0;
                    maxGap = Math.max(maxGap, span[0] - cur1);
                    cur0 = span[0];
                    cur1 = span[1];
                }
            }
            covered += cur1 - cur0;
            maxGap = Math.max(maxGap, inkX1 - cur1);
            return covered / inkW >= MIN_INLINE_RASTER_CELL_INK_COVERAGE
                    && maxGap <= MAX_UNCOVERED_INLINE_INK_GAP_PT;
        }

        boolean hasFontWithoutUnicodeMapping() {
            return worstUnmappedFont != null;
        }

        /** Image coverage used for blank-text pages: max(single clipped image, union of significant images). */
        float blankPageImageCoverRatio() {
            if (pageArea <= 0f) {
                return 0f;
            }
            return Math.max(maxClippedImageArea, unionSignificantImageArea) / pageArea;
        }

        double unmappedGlyphRatio() {
            return glyphCount == 0 ? 0.0 : (double) unmappedGlyphCount / glyphCount;
        }

        long effectiveContentBytes() {
            return (long) contentStreamBytes + drawnFormContentBytes;
        }

        boolean hasFullPageRaster() {
            if (pageArea <= 0f) {
                return false;
            }
            if ((maxImageDisplayArea / pageArea) >= MIN_PAGE_IMAGE_COVER_RATIO) {
                return true;
            }
            return (unionSignificantImageArea / pageArea) >= MIN_PAGE_IMAGE_COVER_RATIO;
        }
    }

    /**
     * Below this painted area (pt², ≈ 2.5 × 0.7 cm) an image cannot hold a legible result row
     * (icons, QR finder marks, separators) and is not decoded.
     */
    static final float MIN_TEXT_LIKE_IMAGE_AREA_PT2 = 400f;

    /** One image paint on a page. */
    static final class DrawnImage {
        final PDImage image;
        final Object identity;
        final float clippedArea;
        /** Axis-aligned box of the paint, clipped to the page, in page space. */
        final float x0;
        final float y0;
        final float x1;
        final float y1;
        RasterTextDetector.Result detection;

        DrawnImage(PDImage image, float clippedArea, float x0, float y0, float x1, float y1) {
            this.image = image;
            this.identity = image instanceof PDImageXObject x ? x.getCOSObject() : image;
            this.clippedArea = clippedArea;
            this.x0 = x0;
            this.y0 = y0;
            this.x1 = x1;
            this.y1 = y1;
        }
    }

    /** Glyph counters of one font on one page. */
    static final class FontGlyphStats {
        final String fontName;
        int glyphs;
        int unmapped;
        /** Unmapped glyphs not proven decorative (potential digits/letters/symbols of results). */
        int unmappedContent;

        FontGlyphStats(String fontName) {
            this.fontName = fontName;
        }
    }

    /**
     * Axis-aligned rectangle union area via vertical sweep (no double-counting of overlaps).
     * Each rect is {x0, y0, x1, y1} with x0 ≤ x1, y0 ≤ y1.
     */
    private static float axisAlignedRectUnionArea(List<float[]> rects) {
        if (rects == null || rects.isEmpty()) {
            return 0f;
        }
        List<Float> xs = new ArrayList<>(rects.size() * 2);
        for (float[] r : rects) {
            xs.add(r[0]);
            xs.add(r[2]);
        }
        Collections.sort(xs);
        float area = 0f;
        for (int i = 0; i < xs.size() - 1; i++) {
            float x0 = xs.get(i);
            float x1 = xs.get(i + 1);
            if (x1 <= x0) {
                continue;
            }
            List<float[]> yIntervals = new ArrayList<>();
            for (float[] r : rects) {
                if (r[0] < x1 && r[2] > x0) {
                    yIntervals.add(new float[]{r[1], r[3]});
                }
            }
            area += (x1 - x0) * unionIntervalLength(yIntervals);
        }
        return area;
    }

    private static float unionIntervalLength(List<float[]> intervals) {
        if (intervals.isEmpty()) {
            return 0f;
        }
        intervals.sort((a, b) -> Float.compare(a[0], b[0]));
        float total = 0f;
        float cur0 = intervals.get(0)[0];
        float cur1 = intervals.get(0)[1];
        for (int i = 1; i < intervals.size(); i++) {
            float[] iv = intervals.get(i);
            if (iv[0] <= cur1) {
                cur1 = Math.max(cur1, iv[1]);
            } else {
                total += cur1 - cur0;
                cur0 = iv[0];
                cur1 = iv[1];
            }
        }
        total += cur1 - cur0;
        return Math.max(0f, total);
    }

    private static long formContentStreamSize(PDFormXObject form) throws IOException {
        try (InputStream in = form.getContents()) {
            if (in == null) {
                return 0L;
            }
            return in.readAllBytes().length;
        }
    }

    /**
     * Lightweight content-stream probe. Does not render; only observes glyphs, image CTMs,
     * and content-stream sizes of painted Form XObjects (via {@link #showForm}).
     */
    private static final class ContentProbe extends PDFGraphicsStreamEngine {
        private final PDRectangle pageBox;
        private final float pageArea;
        private int glyphCount;
        private int unmappedGlyphCount;
        private float maxImageDisplayArea;
        private float maxClippedImageArea;
        private long drawnFormContentBytes;
        private final List<float[]> significantImageRects = new ArrayList<>();
        /** Keyed by font dictionary identity (same font object ⇒ same stats). */
        private final Map<Object, FontGlyphStats> fontStats = new IdentityHashMap<>();
        /** Cached "provably decorative" decision for unmapped glyph codes, per font. */
        private final Map<Object, Map<Integer, Boolean>> decorativeGlyphs = new IdentityHashMap<>();
        private final List<DrawnImage> drawnImages = new ArrayList<>();
        /** Mapped non-blank glyph boxes that reach the extracted text: {x0, x1, y0, y1}. */
        private final List<float[]> extractedGlyphBoxes = new ArrayList<>();
        private final GlyphVisibility.OptionalContentTracker optionalContent;
        private int invisibleGlyphCount;

        private ContentProbe(PDPage page, PDRectangle pageBox, float pageArea, PDOptionalContentProperties ocProperties) {
            super(page);
            this.pageBox = pageBox;
            this.pageArea = pageArea;
            this.optionalContent = new GlyphVisibility.OptionalContentTracker(ocProperties);
        }

        @Override
        public void beginMarkedContentSequence(COSName tag, COSDictionary properties) {
            super.beginMarkedContentSequence(tag, properties);
            optionalContent.begin(tag, properties);
        }

        @Override
        public void endMarkedContentSequence() {
            super.endMarkedContentSequence();
            optionalContent.end();
        }

        @Override
        protected void showGlyph(Matrix textRenderingMatrix, PDFont font, int code, Vector displacement)
                throws IOException {
            // Never visible (switched-off layer, outside the crop box) ⇒ not page content; the stripper drops them too.
            if (optionalContent.isHidden() || GlyphVisibility.isEntirelyOutside(textRenderingMatrix, displacement, pageBox)) {
                return;
            }
            glyphCount++;
            if (GlyphVisibility.isInvisibleRenderingMode(getGraphicsState().getTextState().getRenderingMode())) {
                invisibleGlyphCount++;
            }
            boolean mapped = hasUsableUnicode(font, code);
            if (!mapped) {
                unmappedGlyphCount++;
            } else {
                // Invisible render mode is kept by the stripper, so those glyphs are already in the text.
                recordExtractedGlyphBox(font, code, textRenderingMatrix, displacement);
            }
            Object key = font == null ? ContentProbe.class : font.getCOSObject();
            FontGlyphStats f = fontStats.computeIfAbsent(key,
                    k -> new FontGlyphStats(font == null ? "<null>" : String.valueOf(font.getName())));
            f.glyphs++;
            if (!mapped) {
                f.unmapped++;
                boolean decorative = decorativeGlyphs
                        .computeIfAbsent(key, k -> new java.util.HashMap<>())
                        .computeIfAbsent(code, c -> UnmappedGlyphClassifier.isProvablyDecorative(font, c));
                if (!decorative) {
                    f.unmappedContent++;
                }
            }
        }

        private static boolean hasUsableUnicode(PDFont font, int code) {
            if (font == null) {
                return false;
            }
            try {
                String unicode = font.toUnicode(code);
                if (unicode == null || unicode.isEmpty()) {
                    return false;
                }
                if (unicode.codePoints().allMatch(cp -> cp == 0xFFFD)) {
                    return false;
                }
                // A painted glyph whose Unicode is only a space / NUL / control character: the ink (a digit of
                // a result) silently disappears from the text. Real space glyphs have no outline and stay mapped.
                return !(isBlankUnicode(unicode) && UnmappedGlyphClassifier.hasInk(font, code));
            } catch (Exception e) {
                return false;
            }
        }

        private void recordExtractedGlyphBox(PDFont font, int code, Matrix textRenderingMatrix, Vector displacement) {
            if (font == null || textRenderingMatrix == null) {
                return;
            }
            try {
                String unicode = font.toUnicode(code);
                if (unicode == null || isBlankUnicode(unicode)) {
                    return;
                }
            } catch (Exception e) {
                return;
            }
            float advance = displacement == null ? 0f : Math.max(0f, displacement.getX());
            if (advance < 0.01f) {
                return;
            }
            float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
            float[][] corners = {{0f, -0.25f}, {advance, -0.25f}, {0f, 1f}, {advance, 1f}};
            for (float[] c : corners) {
                Point2D.Float p = textRenderingMatrix.transformPoint(c[0], c[1]);
                minX = Math.min(minX, p.x);
                maxX = Math.max(maxX, p.x);
                minY = Math.min(minY, p.y);
                maxY = Math.max(maxY, p.y);
            }
            if (maxX - minX < 0.2f || maxY - minY < 0.2f) {
                return;
            }
            extractedGlyphBoxes.add(new float[]{minX, maxX, minY, maxY});
        }

        private static boolean isBlankUnicode(String unicode) {
            return unicode.codePoints().allMatch(cp -> Character.isWhitespace(cp) || Character.isISOControl(cp)
                    || Character.getType(cp) == Character.FORMAT || cp == 0x00A0 || cp == 0x2007 || cp == 0x202F);
        }

        @Override
        public void showForm(PDFormXObject form) throws IOException {
            // Count only Forms that are actually painted (including nested Forms via recursion).
            drawnFormContentBytes += formContentStreamSize(form);
            super.showForm(form);
        }

        @Override
        public void drawImage(PDImage image) {
            // Image is painted into the unit square transformed by CTM → display size in page space.
            Matrix ctm = getGraphicsState().getCurrentTransformationMatrix();
            float width = Math.abs(ctm.getScalingFactorX());
            float height = Math.abs(ctm.getScalingFactorY());
            maxImageDisplayArea = Math.max(maxImageDisplayArea, width * height);

            float[] clipped = clippedImageAabb(ctm, pageBox);
            if (clipped == null || pageArea <= 0f) {
                return;
            }
            float clippedArea = (clipped[2] - clipped[0]) * (clipped[3] - clipped[1]);
            maxClippedImageArea = Math.max(maxClippedImageArea, clippedArea);
            drawnImages.add(new DrawnImage(image, clippedArea, clipped[0], clipped[1], clipped[2], clipped[3]));
            if (clippedArea / pageArea >= MIN_SIGNIFICANT_IMAGE_RATIO) {
                significantImageRects.add(clipped);
            }
        }

        /**
         * Axis-aligned bounding box of the CTM-mapped unit square, clipped to the page crop box.
         * Returns null if the intersection is empty.
         */
        private static float[] clippedImageAabb(Matrix ctm, PDRectangle pageBox) {
            if (pageBox == null || ctm == null) {
                return null;
            }
            Point2D.Float p0 = ctm.transformPoint(0, 0);
            Point2D.Float p1 = ctm.transformPoint(1, 0);
            Point2D.Float p2 = ctm.transformPoint(1, 1);
            Point2D.Float p3 = ctm.transformPoint(0, 1);
            float minX = Math.min(Math.min(p0.x, p1.x), Math.min(p2.x, p3.x));
            float maxX = Math.max(Math.max(p0.x, p1.x), Math.max(p2.x, p3.x));
            float minY = Math.min(Math.min(p0.y, p1.y), Math.min(p2.y, p3.y));
            float maxY = Math.max(Math.max(p0.y, p1.y), Math.max(p2.y, p3.y));

            float clipMinX = Math.max(minX, pageBox.getLowerLeftX());
            float clipMaxX = Math.min(maxX, pageBox.getUpperRightX());
            float clipMinY = Math.max(minY, pageBox.getLowerLeftY());
            float clipMaxY = Math.min(maxY, pageBox.getUpperRightY());
            if (clipMaxX <= clipMinX || clipMaxY <= clipMinY) {
                return null;
            }
            return new float[]{clipMinX, clipMinY, clipMaxX, clipMaxY};
        }

        @Override
        public void appendRectangle(Point2D p0, Point2D p1, Point2D p2, Point2D p3) {
        }

        @Override
        public void clip(int windingRule) {
        }

        @Override
        public void moveTo(float x, float y) {
        }

        @Override
        public void lineTo(float x, float y) {
        }

        @Override
        public void curveTo(float x1, float y1, float x2, float y2, float x3, float y3) {
        }

        @Override
        public Point2D getCurrentPoint() {
            return new Point2D.Float();
        }

        @Override
        public void closePath() {
        }

        @Override
        public void endPath() {
        }

        @Override
        public void strokePath() {
        }

        @Override
        public void fillPath(int windingRule) {
        }

        @Override
        public void fillAndStrokePath(int windingRule) {
        }

        @Override
        public void shadingFill(COSName shadingName) {
        }
    }

    /**
     * True when {@code next} (in content-stream order) starts on the same baseline as {@code previous}
     * but to the left of its start by more than a glyph width — not kerning, overprint or a superscript.
     * Whitespace glyphs are ignored.
     */
    static boolean isBackwardJump(TextPosition previous, TextPosition next) {
        String pu = previous.getUnicode();
        String nu = next.getUnicode();
        if (pu == null || nu == null || pu.isBlank() || nu.isBlank()) {
            return false;
        }
        float height = Math.max(1f, Math.max(previous.getHeightDir(), next.getHeightDir()));
        if (Math.abs(next.getYDirAdj() - previous.getYDirAdj()) > 0.5f * height) {
            return false;
        }
        return next.getXDirAdj() < previous.getXDirAdj() - Math.max(2f, previous.getWidthDirAdj());
    }

    /**
     * PDFTextStripper that rewrites geometrically raised digits after a literal base {@code 10}
     * into {@code 10^…} (multi-digit and signed exponents). Flat numbers and non-base-10
     * raised markers are left unchanged.
     */
    static final class TenPowerAwareTextStripper extends PDFTextStripper {
        private List<TextPosition> pending = List.of();
        /** PDFBox-normalized text for {@link #pending} when a trailing {@code 10} is held. */
        private String pendingOriginalText = "";

        /** Same-baseline jumps to the left in content-stream order on the current page (see {@link #isBackwardJump}). */
        private int backwardJumps;
        private TextPosition previousPosition;
        /** Kept (non-suppressed, non-blank) glyph boxes of the page: {x0, x1, y, height, runId}. */
        private final List<float[]> glyphBoxes = new ArrayList<>();
        private TextPosition previousKept;
        private int runId;
        /** Last emitted text position to avoid gluing raised footnotes across writeString chunks. */
        private TextPosition lastWrittenPosition;
        /** Last two emitted non-whitespace characters (for cross-chunk decimal-footnote context). */
        private char previousWrittenChar;
        private char lastWrittenChar;

        private GlyphVisibility.OptionalContentTracker optionalContent = new GlyphVisibility.OptionalContentTracker(null);
        private int droppedOutsideCropGlyphs;
        private int droppedOptionalContentGlyphs;
        /** PUA code points seen on the page from Symbol fonts (restorable) and from other text fonts. */
        private final java.util.Set<Integer> symbolPrivateUse = new java.util.HashSet<>();
        private final java.util.Set<Integer> otherPrivateUse = new java.util.HashSet<>();
        private int restoredSymbolChars;
        private int unresolvedPrivateUseChars;
        private int demotedTenPowers;

        TenPowerAwareTextStripper() throws IOException {
            super();
        }

        int backwardJumps() {
            return backwardJumps;
        }

        int droppedOutsideCropGlyphs() {
            return droppedOutsideCropGlyphs;
        }

        int droppedOptionalContentGlyphs() {
            return droppedOptionalContentGlyphs;
        }

        int restoredSymbolChars() {
            return restoredSymbolChars;
        }

        int unresolvedPrivateUseChars() {
            return unresolvedPrivateUseChars;
        }

        int demotedTenPowers() {
            return demotedTenPowers;
        }

        /**
         * Text of one page as stored in {@code fileContent}: PDFBox extraction of visible glyphs, then
         * Symbol-font PUA characters restored and footnote markers after a bare "10" separated.
         */
        String extractPage(PDDocument document, int pageIndex) throws IOException {
            setStartPage(pageIndex);
            setEndPage(pageIndex);
            String text = getText(document);
            text = restoreSymbolCharacters(text);
            TenPowerSuperscriptRewriter.Disambiguated d = TenPowerSuperscriptRewriter.demoteFootnoteTenPowers(text);
            demotedTenPowers = d.demoted();
            return TenPowerSuperscriptRewriter.finishRestoredPowers(d.text());
        }

        private String restoreSymbolCharacters(String text) {
            restoredSymbolChars = 0;
            unresolvedPrivateUseChars = 0;
            if (symbolPrivateUse.isEmpty() && otherPrivateUse.isEmpty()) {
                return text;
            }
            StringBuilder out = new StringBuilder(text.length());
            text.codePoints().forEach(cp -> {
                if (!SymbolFontCharacters.isPrivateUse(cp)) {
                    out.appendCodePoint(cp);
                    return;
                }
                // Exact only when this code point came from Symbol fonts alone on the page.
                String restored = symbolPrivateUse.contains(cp) && !otherPrivateUse.contains(cp)
                        ? SymbolFontCharacters.toUnicode(cp) : null;
                if (restored != null) {
                    out.append(restored);
                    restoredSymbolChars++;
                } else {
                    out.appendCodePoint(cp);
                    if (otherPrivateUse.contains(cp) || symbolPrivateUse.contains(cp)) {
                        unresolvedPrivateUseChars++;
                    }
                }
            });
            return out.toString();
        }

        @Override
        protected void showGlyph(Matrix textRenderingMatrix, PDFont font, int code, Vector displacement)
                throws IOException {
            if (optionalContent.isHidden()) {
                droppedOptionalContentGlyphs++;
                return;
            }
            PDPage page = getCurrentPage();
            if (page != null && GlyphVisibility.isEntirelyOutside(textRenderingMatrix, displacement, page.getCropBox())) {
                droppedOutsideCropGlyphs++;
                return;
            }
            super.showGlyph(textRenderingMatrix, font, code, displacement);
        }

        @Override
        public void beginMarkedContentSequence(COSName tag, COSDictionary properties) {
            super.beginMarkedContentSequence(tag, properties);
            optionalContent.begin(tag, properties);
        }

        @Override
        public void endMarkedContentSequence() {
            super.endMarkedContentSequence();
            optionalContent.end();
        }

        @Override
        protected void startPage(PDPage page) throws IOException {
            optionalContent = new GlyphVisibility.OptionalContentTracker(
                    document == null ? null : document.getDocumentCatalog().getOCProperties());
            droppedOutsideCropGlyphs = 0;
            droppedOptionalContentGlyphs = 0;
            symbolPrivateUse.clear();
            otherPrivateUse.clear();
            backwardJumps = 0;
            previousPosition = null;
            glyphBoxes.clear();
            previousKept = null;
            runId = 0;
            lastWrittenPosition = null;
            previousWrittenChar = '\0';
            lastWrittenChar = '\0';
            super.startPage(page);
        }

        /** Records which fonts produced Private Use Area code points (icon fonts are decorative and ignored). */
        private void recordPrivateUse(TextPosition text) {
            String u = text.getUnicode();
            if (u == null || u.isEmpty()) {
                return;
            }
            PDFont font = text.getFont();
            u.codePoints().filter(SymbolFontCharacters::isPrivateUse).forEach(cp -> {
                if (SymbolFontCharacters.isSymbolFont(font)) {
                    symbolPrivateUse.add(cp);
                } else if (font == null || !UnmappedGlyphClassifier.isIconFontName(font.getName())) {
                    otherPrivateUse.add(cp);
                }
            });
        }

        @Override
        protected void processTextPosition(TextPosition text) {
            recordPrivateUse(text);
            int keptBefore = keptCount();
            super.processTextPosition(text);
            // Called in content-stream order regardless of sortByPosition.
            if (previousPosition != null && isBackwardJump(previousPosition, text)) {
                backwardJumps++;
            }
            previousPosition = text;
            if (keptCount() > keptBefore) {
                recordGlyphBox(text);
            }
        }

        private int keptCount() {
            int n = 0;
            for (List<TextPosition> article : charactersByArticle) {
                n += article.size();
            }
            return n;
        }

        /** A run is a left-to-right sequence on one baseline in stream order; any other move starts a new run. */
        private void recordGlyphBox(TextPosition t) {
            String u = t.getUnicode();
            if (u == null || u.isBlank()) {
                return;
            }
            if (previousKept != null) {
                float h = Math.max(1f, Math.max(previousKept.getHeightDir(), t.getHeightDir()));
                boolean sameLine = Math.abs(t.getYDirAdj() - previousKept.getYDirAdj()) <= 0.5f * h;
                if (!sameLine || t.getXDirAdj() < previousKept.getXDirAdj() + 0.5f * previousKept.getWidthDirAdj()) {
                    runId++;
                }
            }
            glyphBoxes.add(new float[]{t.getXDirAdj(), t.getXDirAdj() + t.getWidthDirAdj(), t.getYDirAdj(),
                    Math.max(1f, t.getHeightDir()), runId});
            previousKept = t;
        }

        /**
         * True when glyphs of two different runs share a baseline and overlap horizontally (more than 30%
         * of the narrower glyph): sorting such a page by position would interleave their characters.
         */
        boolean hasOverlappingTextRuns() {
            List<float[]> boxes = new ArrayList<>(glyphBoxes);
            boxes.sort((a, b) -> a[2] != b[2] ? Float.compare(a[2], b[2]) : Float.compare(a[0], b[0]));
            for (int i = 0; i < boxes.size(); i++) {
                float[] a = boxes.get(i);
                for (int j = i + 1; j < boxes.size(); j++) {
                    float[] b = boxes.get(j);
                    if (b[2] - a[2] > 0.5f * Math.max(a[3], b[3])) {
                        break;
                    }
                    if (a[4] == b[4]) {
                        continue;
                    }
                    float overlap = Math.min(a[1], b[1]) - Math.max(a[0], b[0]);
                    if (overlap > 0.3f * Math.min(a[1] - a[0], b[1] - b[0])) {
                        return true;
                    }
                }
            }
            return false;
        }

        /**
         * PDFBox (unsorted) never separates glyphs when the next one starts to the LEFT on the same line,
         * so cells drawn out of order glue ("124" + "06.24" → "12406.24"). Split such a chunk and emit a
         * word separator between the parts; the order of the parts is left unchanged.
         */
        @Override
        protected void writeString(String text, List<TextPosition> textPositions) throws IOException {
            int start = 0;
            for (int i = 1; i < textPositions.size(); i++) {
                if (isBackwardJump(textPositions.get(i - 1), textPositions.get(i))) {
                    writeChunk(chunkText(text, textPositions, start, i), textPositions.subList(start, i));
                    writeWordSeparator();
                    start = i;
                }
            }
            if (start == 0) {
                writeChunk(text, textPositions);
            } else {
                writeChunk(chunkText(text, textPositions, start, textPositions.size()),
                        textPositions.subList(start, textPositions.size()));
            }
        }

        /** Text of positions [from, to): PDFBox's own string when it maps 1:1 to positions, else the glyphs' Unicode. */
        private static String chunkText(String text, List<TextPosition> positions, int from, int to) {
            if (text.length() == positions.size()) {
                return text.substring(from, to);
            }
            StringBuilder sb = new StringBuilder();
            for (int k = from; k < to; k++) {
                String u = positions.get(k).getUnicode();
                if (u != null) {
                    sb.append(u);
                }
            }
            return sb.toString();
        }

        private void writeChunk(String text, List<TextPosition> textPositions) throws IOException {
            if (pending.isEmpty() && !TenPowerSuperscriptRewriter.mayNeedRewrite(textPositions)) {
                // Keep PDFBox's own string (spacing/normalization) when no 10^N fix applies.
                prependSeparatorForRaisedFootnote(textPositions);
                super.writeString(text, textPositions);
                updateWrittenCharHistory(text);
                updateLastWrittenPosition(textPositions);
                return;
            }
            List<TextPosition> combined = new ArrayList<>(pending.size() + textPositions.size());
            combined.addAll(pending);
            combined.addAll(textPositions);
            String originalCombined = pendingOriginalText + text;
            TenPowerSuperscriptRewriter.Result result = TenPowerSuperscriptRewriter.rewrite(combined);
            if (!result.pending().isEmpty()) {
                if (!result.text().isEmpty()) {
                    super.writeString(result.text(), textPositions);
                }
                pending = result.pending();
                // Hold PDFBox's original trailing "10" (not a glyph rebuild) until exponent or flush.
                pendingOriginalText = text.endsWith("10") ? text.substring(text.length() - 2) : text;
                return;
            }
            pending = List.of();
            pendingOriginalText = "";
            if (result.text().isEmpty()) {
                return;
            }
            String outText = result.text();
            if (outText.startsWith(TenPowerSuperscriptRewriter.RESTORED_TEN_POWER) && isDecimalNumberTailBeforeChunk()) {
                // Cross-chunk case: previous chunk ended with "...0," or "...0.".
                outText = "10 " + outText.substring(3);
            }
            // Keep PDFBox normalization only when rewriter produced the same designation.
            // If rewriter changed notation (e.g. footnote/power disambiguation), preserve that change.
            prependSeparatorForRaisedFootnote(textPositions);
            String emitted = outText.equals(originalCombined) ? originalCombined : outText;
            super.writeString(emitted, textPositions);
            updateWrittenCharHistory(emitted);
            updateLastWrittenPosition(textPositions);
        }

        private void prependSeparatorForRaisedFootnote(List<TextPosition> textPositions) throws IOException {
            if (textPositions == null || textPositions.isEmpty() || lastWrittenPosition == null) {
                return;
            }
            TextPosition first = textPositions.get(0);
            if (TenPowerSuperscriptRewriter.needsFootnoteSeparation(lastWrittenPosition, first)) {
                super.writeString(" ", List.of());
            }
        }

        private void updateLastWrittenPosition(List<TextPosition> textPositions) {
            if (textPositions == null || textPositions.isEmpty()) {
                return;
            }
            for (int i = textPositions.size() - 1; i >= 0; i--) {
                TextPosition tp = textPositions.get(i);
                String u = tp.getUnicode();
                if (u != null && !u.isBlank()) {
                    lastWrittenPosition = tp;
                    return;
                }
            }
        }

        private boolean isDecimalNumberTailBeforeChunk() {
            return (lastWrittenChar == '.' || lastWrittenChar == ',')
                    && previousWrittenChar >= '0' && previousWrittenChar <= '9';
        }

        private void updateWrittenCharHistory(String emitted) {
            if (emitted == null || emitted.isEmpty()) {
                return;
            }
            for (int i = 0; i < emitted.length(); i++) {
                char ch = emitted.charAt(i);
                if (Character.isWhitespace(ch)) {
                    continue;
                }
                previousWrittenChar = lastWrittenChar;
                lastWrittenChar = ch;
            }
        }

        @Override
        protected void writeWordSeparator() throws IOException {
            flushPending();
            lastWrittenPosition = null;
            previousWrittenChar = '\0';
            lastWrittenChar = '\0';
            super.writeWordSeparator();
        }

        @Override
        protected void writeLineSeparator() throws IOException {
            flushPending();
            lastWrittenPosition = null;
            previousWrittenChar = '\0';
            lastWrittenChar = '\0';
            super.writeLineSeparator();
        }

        @Override
        protected void writeParagraphEnd() throws IOException {
            flushPending();
            lastWrittenPosition = null;
            previousWrittenChar = '\0';
            lastWrittenChar = '\0';
            super.writeParagraphEnd();
        }

        @Override
        protected void writePageEnd() throws IOException {
            flushPending();
            lastWrittenPosition = null;
            previousWrittenChar = '\0';
            lastWrittenChar = '\0';
            super.writePageEnd();
        }

        private void flushPending() throws IOException {
            if (pending.isEmpty()) {
                return;
            }
            String flushed = !pendingOriginalText.isEmpty()
                    ? pendingOriginalText
                    : TenPowerSuperscriptRewriter.flush(pending);
            pending = List.of();
            pendingOriginalText = "";
            if (!flushed.isEmpty()) {
                super.writeString(flushed, List.of());
                updateWrittenCharHistory(flushed);
            }
        }
    }

    /**
     * Извлечение текста из файла на диске
     */
    public static Optional<String> extractTextFromPdf(String filePath) {
        File file = new File(filePath);
        try (PDDocument document = Loader.loadPDF(file)) {
            return extractTextFromDocument(document);
        } catch (IOException e) {
            logger.error("Failed to load PDF from file", e);
            return Optional.empty();
        }
    }

    /**
     * Извлечение текста из PDF по URL
     */
    public static Optional<String> extractTextFromPdfUrl(String fileUrl) {
        try (InputStream in = new URL(fileUrl).openStream()) {
            byte[] pdfBytes = in.readAllBytes();
            try (PDDocument document = Loader.loadPDF(pdfBytes)) {
                return extractTextFromDocument(document);
            }
        } catch (IOException e) {
            logger.error("Failed to load PDF from URL", e);
            return Optional.empty();
        }
    }

    /**
     * Извлечение текста из PDF-документа по байтам (например, из MultipartFile)
     */
    public static Optional<String> extractTextFromPdfBytes(byte[] pdfBytes) {
        return analyzePdfBytes(pdfBytes).text();
    }

    /**
     * Same extraction and quality gate as {@link #extractTextFromPdfBytes}, plus the per-page
     * verdicts and rejection reasons (for diagnostics and regression tests).
     */
    public static ExtractionReport analyzePdfBytes(byte[] pdfBytes) {
        try (PDDocument document = Loader.loadPDF(pdfBytes)) {
            return analyzeDocument(document);
        } catch (IOException e) {
            logger.error("Failed to load PDF from byte array", e);
            return new ExtractionReport(Optional.empty(), List.of());
        }
    }

    /**
     * Returns true only when the PDF cannot be opened without a user password.
     * Encrypted PDFs that open with an empty password (owner-password only) are not considered protected.
     * Other load failures (corrupted/unparseable PDF) return false so callers keep their existing behaviour.
     */
    public static boolean requiresPassword(byte[] pdfBytes) {
        try (PDDocument ignored = Loader.loadPDF(pdfBytes)) {
            return false;
        } catch (InvalidPasswordException e) {
            return true;
        } catch (IOException e) {
            logger.debug("PDF could not be loaded during password check: {}", e.getClass().getSimpleName());
            return false;
        }
    }

    public static int countPages(byte[] pdfBytes) {
        try (PDDocument document = Loader.loadPDF(pdfBytes)) {
            return document.getNumberOfPages();
        } catch (Exception e) {
            logger.error("Failed to count PDF pages, fallback to 1 page");
            return 1;
        }
    }

    public static int countPages(String filePath) {
        File file = new File(filePath);
        try (PDDocument document = Loader.loadPDF(file)) {
            return document.getNumberOfPages();
        } catch (Exception e) {
            logger.error("Failed to count PDF pages, fallback to 1 page");
            return 1;
        }
    }
}
