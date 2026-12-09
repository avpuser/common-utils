package com.avpuser.ai.deepseek;

import java.util.Objects;

/**
 * Parsed successful response from DeepSeek OCR API ({@code POST /v1/tools/ocr}).
 */
public final class DeepSeekOcrResult {

    private final String id;
    private final int pageCount;
    private final String text;

    public DeepSeekOcrResult(String id, int pageCount, String text) {
        this.id = id;
        this.pageCount = pageCount;
        this.text = Objects.requireNonNull(text, "text must not be null");
    }

    public String getId() {
        return id;
    }

    public int getPageCount() {
        return pageCount;
    }

    public String getText() {
        return text;
    }
}
