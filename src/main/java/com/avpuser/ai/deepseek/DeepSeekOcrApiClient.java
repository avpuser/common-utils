package com.avpuser.ai.deepseek;

import com.avpuser.ai.AIProvider;
import com.avpuser.ai.AiApiUtils;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * HTTP client for DeepSeek OCR ({@code POST /v1/tools/ocr}).
 * <p>
 * Not related to DeepSeek chat completions ({@link DeepSeekApi} / deepseek-flash).
 */
public class DeepSeekOcrApiClient {

    private static final Logger logger = LogManager.getLogger(DeepSeekOcrApiClient.class);

    private static final ObjectMapper MAPPER = new ObjectMapper();

    public static final String OCR_API_URL = "https://api.deepseek.com/v1/tools/ocr";

    public static final String PURPOSE_TEXT_RECOGNITION = "text_recognition";

    public static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);

    /** DeepSeek OCR total time budget is 180 seconds. */
    public static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(180);

    private static final String COMPLETE_FINISH_REASON = "stop";

    private final String apiKey;
    private final HttpClient httpClient;
    private final String apiUrl;

    public DeepSeekOcrApiClient(String apiKey) {
        this(apiKey, OCR_API_URL, HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build());
    }

    DeepSeekOcrApiClient(String apiKey, String apiUrl, HttpClient httpClient) {
        if (StringUtils.isBlank(apiKey)) {
            throw new IllegalArgumentException("apiKey must not be blank");
        }
        this.apiKey = apiKey;
        this.apiUrl = Objects.requireNonNull(apiUrl, "apiUrl must not be null");
        this.httpClient = Objects.requireNonNull(httpClient, "httpClient must not be null");
    }

    /**
     * Recognizes text in a document or image via DeepSeek OCR.
     *
     * @param fileBytes file content (PDF or image)
     * @param fileName  file name with extension (used in multipart)
     * @param mimeType  MIME type of the file
     * @return parsed OCR result with concatenated page text
     */
    public DeepSeekOcrResult recognize(byte[] fileBytes, String fileName, String mimeType) {
        if (fileBytes == null || fileBytes.length == 0) {
            throw new IllegalArgumentException("fileBytes must not be null or empty");
        }
        if (StringUtils.isBlank(fileName)) {
            throw new IllegalArgumentException("fileName must not be blank");
        }
        if (StringUtils.isBlank(mimeType)) {
            throw new IllegalArgumentException("mimeType must not be blank");
        }

        logger.info("DeepSeek OCR request: fileName={}, mimeType={}, fileSizeBytes={}",
                fileName, mimeType, fileBytes.length);

        String boundary = "----MedStataDeepSeekOcr" + UUID.randomUUID().toString().replace("-", "");
        byte[] body = buildMultipartBody(boundary, fileBytes, fileName, mimeType);

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(apiUrl))
                .timeout(REQUEST_TIMEOUT)
                .header("Authorization", "Bearer " + apiKey)
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                .build();

        try {
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            AiApiUtils.checkAndThrowIfError(response, AIProvider.DEEPSEEK);
            return parseResponseBody(response.body());
        } catch (IOException e) {
            throw new RuntimeException("Failed to call DeepSeek OCR API", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException("DeepSeek OCR request interrupted", e);
        }
    }

    public static byte[] buildMultipartBody(String boundary, byte[] fileBytes, String fileName, String mimeType) {
        String preamble = "--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"purpose\"\r\n\r\n"
                + PURPOSE_TEXT_RECOGNITION + "\r\n"
                + "--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"file\"; filename=\"" + fileName + "\"\r\n"
                + "Content-Type: " + mimeType + "\r\n\r\n";
        String epilogue = "\r\n--" + boundary + "--\r\n";

        byte[] preambleBytes = preamble.getBytes(StandardCharsets.UTF_8);
        byte[] epilogueBytes = epilogue.getBytes(StandardCharsets.UTF_8);
        byte[] body = new byte[preambleBytes.length + fileBytes.length + epilogueBytes.length];
        System.arraycopy(preambleBytes, 0, body, 0, preambleBytes.length);
        System.arraycopy(fileBytes, 0, body, preambleBytes.length, fileBytes.length);
        System.arraycopy(epilogueBytes, 0, body, preambleBytes.length + fileBytes.length, epilogueBytes.length);
        return body;
    }

    /**
     * Parses DeepSeek OCR JSON body. Leading newlines (keepalive) are stripped.
     */
    public static DeepSeekOcrResult parseResponseBody(String rawBody) {
        if (rawBody == null) {
            throw new IllegalStateException("DeepSeek OCR returned empty body");
        }
        String body = rawBody.stripLeading();
        if (body.isEmpty()) {
            throw new IllegalStateException("DeepSeek OCR returned empty body");
        }

        JsonNode root;
        try {
            root = MAPPER.readTree(body);
        } catch (Exception e) {
            throw new IllegalStateException("DeepSeek OCR returned a response that is not valid JSON", e);
        }
        if (root == null || !root.isObject()) {
            throw new IllegalStateException("DeepSeek OCR returned an unexpected response structure");
        }

        if (root.has("error")) {
            String message = root.path("error").path("message").asText("unknown error");
            String type = root.path("error").path("type").asText("");
            throw new IllegalStateException("DeepSeek OCR failed: type=" + type + ", message=" + message);
        }

        JsonNode pagesNode = root.get("pages");
        if (pagesNode == null || !pagesNode.isArray() || pagesNode.isEmpty()) {
            throw new IllegalStateException("DeepSeek OCR returned no pages");
        }

        if (!root.has("page_count") || !root.get("page_count").canConvertToInt()) {
            throw new IllegalStateException("DeepSeek OCR response is missing page_count");
        }
        int pageCount = root.get("page_count").asInt();
        if (pageCount != pagesNode.size()) {
            throw new IllegalStateException(
                    "DeepSeek OCR incomplete document: page_count=" + pageCount
                            + " but pages.length=" + pagesNode.size());
        }

        boolean[] seenIndex = new boolean[pageCount];
        String[] pageTextsByIndex = new String[pageCount];
        for (JsonNode page : pagesNode) {
            if (!page.has("index") || !page.get("index").canConvertToInt()) {
                throw new IllegalStateException("DeepSeek OCR page is missing index");
            }
            int index = page.get("index").asInt();
            if (index < 0 || index >= pageCount) {
                throw new IllegalStateException(
                        "DeepSeek OCR page index out of range: index=" + index + ", page_count=" + pageCount);
            }
            if (seenIndex[index]) {
                throw new IllegalStateException("DeepSeek OCR duplicate page index=" + index);
            }
            seenIndex[index] = true;

            String finishReason = page.path("finish_reason").asText(null);
            if (!COMPLETE_FINISH_REASON.equals(finishReason)) {
                throw new IllegalStateException(
                        "DeepSeek OCR page response is incomplete: index=" + index
                                + ", finish_reason=" + finishReason);
            }
            pageTextsByIndex[index] = page.path("text").asText("");
        }
        for (int i = 0; i < pageCount; i++) {
            if (!seenIndex[i]) {
                throw new IllegalStateException("DeepSeek OCR incomplete document: missing page index=" + i);
            }
        }

        List<String> pageTexts = new ArrayList<>(pageCount);
        for (String pageText : pageTextsByIndex) {
            pageTexts.add(pageText);
        }

        String combinedText = String.join("\n", pageTexts).strip();
        if (combinedText.isEmpty()) {
            throw new IllegalStateException("DeepSeek OCR returned blank text");
        }

        String id = root.path("id").asText(null);
        return new DeepSeekOcrResult(id, pageCount, combinedText);
    }
}
