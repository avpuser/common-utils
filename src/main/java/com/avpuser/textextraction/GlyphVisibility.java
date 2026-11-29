package com.avpuser.textextraction;

import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSObject;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.optionalcontent.PDOptionalContentGroup;
import org.apache.pdfbox.pdmodel.graphics.optionalcontent.PDOptionalContentProperties;
import org.apache.pdfbox.pdmodel.graphics.state.RenderingMode;
import org.apache.pdfbox.util.Matrix;
import org.apache.pdfbox.util.Vector;

import java.awt.geom.Point2D;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * Cheap, rendering-free checks whether a drawn glyph can be seen at all. Shared by the text stripper
 * (hidden glyphs are not written to {@code fileContent}) and the page probe (hidden glyphs do not count
 * as page content). Only provable cases are handled: optional content switched off, glyphs entirely
 * outside the crop box and the invisible text render mode. White text and text under cover boxes are
 * deliberately not judged (needs rendering; white text on colored cells is normal).
 */
final class GlyphVisibility {

    private GlyphVisibility() {
    }

    /** Render modes 3 and 7: the glyph is neither filled nor stroked (OCR layers, hidden template text). */
    static boolean isInvisibleRenderingMode(RenderingMode mode) {
        return mode != null && !mode.isFill() && !mode.isStroke();
    }

    /**
     * True when the glyph box (advance width × [-0.25 em, 1 em], in user space) does not intersect the
     * box at all — the glyph cannot be visible in any viewer. Partially visible glyphs are kept.
     */
    static boolean isEntirelyOutside(Matrix textRenderingMatrix, Vector displacement, PDRectangle box) {
        if (textRenderingMatrix == null || box == null) {
            return false;
        }
        float advance = displacement == null ? 0f : Math.max(0f, displacement.getX());
        float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
        float[][] corners = {{0f, -0.25f}, {advance, -0.25f}, {0f, 1f}, {advance, 1f}};
        for (float[] c : corners) {
            Point2D.Float p = textRenderingMatrix.transformPoint(c[0], c[1]);
            minX = Math.min(minX, p.x);
            maxX = Math.max(maxX, p.x);
            minY = Math.min(minY, p.y);
            maxY = Math.max(maxY, p.y);
        }
        float tolerance = 0.5f;
        return maxX < box.getLowerLeftX() - tolerance || minX > box.getUpperRightX() + tolerance
                || maxY < box.getLowerLeftY() - tolerance || minY > box.getUpperRightY() + tolerance;
    }

    /**
     * Tracks {@code /OC} marked-content sequences (BDC … EMC) and answers whether the current content is
     * hidden because its optional content group (or membership dictionary) is switched off in the
     * document's default configuration — i.e. invisible in every viewer.
     */
    static final class OptionalContentTracker {
        private final PDOptionalContentProperties properties;
        private final Deque<Boolean> stack = new ArrayDeque<>();
        private int hiddenDepth;

        OptionalContentTracker(PDOptionalContentProperties properties) {
            this.properties = properties;
        }

        void begin(COSName tag, COSDictionary markedContentProperties) {
            boolean hidden = properties != null && COSName.OC.equals(tag) && isOff(markedContentProperties);
            stack.push(hidden);
            if (hidden) {
                hiddenDepth++;
            }
        }

        void end() {
            if (!stack.isEmpty() && stack.pop()) {
                hiddenDepth--;
            }
        }

        boolean isHidden() {
            return hiddenDepth > 0;
        }

        private boolean isOff(COSDictionary dict) {
            if (dict == null) {
                return false;
            }
            if (COSName.OCMD.equals(dict.getCOSName(COSName.TYPE))) {
                return isMembershipOff(dict);
            }
            return !isGroupOn(dict);
        }

        private boolean isGroupOn(COSDictionary group) {
            try {
                return properties.isGroupEnabled(new PDOptionalContentGroup(group));
            } catch (RuntimeException e) {
                return true; // unknown structure — never hide content on a guess
            }
        }

        /** Visibility policy /P of an OCMD (default AnyOn); the /VE expression form is not evaluated. */
        private boolean isMembershipOff(COSDictionary ocmd) {
            List<COSDictionary> groups = new ArrayList<>();
            COSBase ocgs = ocmd.getDictionaryObject(COSName.OCGS);
            if (ocgs instanceof COSDictionary single) {
                groups.add(single);
            } else if (ocgs instanceof COSArray array) {
                for (int i = 0; i < array.size(); i++) {
                    COSBase item = array.getObject(i);
                    if (item instanceof COSObject o) {
                        item = o.getObject();
                    }
                    if (item instanceof COSDictionary d) {
                        groups.add(d);
                    }
                }
            }
            if (groups.isEmpty()) {
                return false;
            }
            long on = groups.stream().filter(this::isGroupOn).count();
            COSName policy = ocmd.getCOSName(COSName.P, COSName.getPDFName("AnyOn"));
            return switch (policy.getName()) {
                case "AllOn" -> on < groups.size();
                case "AnyOff" -> on == groups.size();
                case "AllOff" -> on > 0;
                default -> on == 0; // AnyOn
            };
        }
    }
}
